package com.panora.gate.fortress.ssh;

import com.panora.gate.fortress.mapper.SshMapper;
import com.panora.gate.fortress.service.FortressAuditEvent;
import com.panora.gate.fortress.service.FortressAuditService;
import com.panora.gate.fortress.service.FortressAuditService.Phase;
import com.panora.gate.fortress.service.FortressAuditService.Source;
import com.panora.gate.fortress.service.FortressException;
import com.panora.gate.fortress.spi.*;
import com.panora.gate.fortress.ssh.SshModels.*;
import jakarta.annotation.PostConstruct;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;

/** Synchronous, committed SQL receipts. Each protocol sink is bound to one server-owned session. */
@Service
public class SshAuditService {
    private final SshMapper mapper;
    private final LocalSessionRecorder recorder;
    private final FortressAuditService audit;
    public SshAuditService(SshMapper mapper,LocalSessionRecorder recorder,FortressAuditService audit) {
        this.mapper=mapper; this.recorder=recorder; this.audit=audit;
    }
    @PostConstruct public void recover() { mapper.recoverSessions(); }
    public void create(String id,Grant grant,String clientIp) {
        create(id,grant,clientIp,"WEB");
    }
    public void create(String id,Grant grant,String clientIp,String entryType) {
        if(!List.of("WEB","NATIVE","WEB_SFTP").contains(entryType))throw new IllegalArgumentException("Unknown SSH entry");
        var t=grant.target(); var s=new Session(); s.setId(id); s.setUserId(grant.userId()); s.setAccountId(grant.accountId());
        s.setEntryType(entryType);
        s.setEndpointId(t.getFortressEndpointId()); s.setAssetIpId(t.getFortressAssetIpId()); s.setAssetName(t.getAssetName());
        s.setHostAddress(t.getIpAddress()); s.setPort(t.getPort()); s.setAccountName(grant.accountName()); s.setFingerprint(grant.fingerprint()); s.setClientIp(clientIp);
        mapper.insertSession(s);
    }
    public void activate(String id) { if(mapper.activateSession(id)!=1) throw failure(); }
    public void finish(String id,boolean failed,String reason,boolean recordingReady) {
        mapper.closeSession(id,failed?"FAILED":"CLOSED",reason,recordingReady?"READY":"FAILED");
    }
    public List<Session> sessions(Long userId) { return mapper.sessions(userId); }
    public Session requireSession(String id,Long userId,boolean mayViewAll) {
        var s=mapper.session(id); if(s==null) throw FortressException.missing();
        if(!mayViewAll && !s.getUserId().equals(userId)) throw FortressException.denied(); return s;
    }
    public List<FortressAuditEvent> events(String id,Long userId,boolean mayViewAll,long afterId) {
        requireSession(id,userId,mayViewAll); return audit.events(Source.SSH,id,afterId);
    }
    public FortressAuditService.CommandPage commands(String id,Long userId,boolean mayViewAll,long afterId) {
        requireSession(id,userId,mayViewAll); return audit.commands(Source.SSH,id,afterId);
    }
    public java.nio.file.Path recording(String id,Long userId,boolean mayViewAll) {
        requireRecording(id,userId,mayViewAll);
        return recorder.recordingFile(id);
    }
    public java.io.InputStream openRecording(String id,Long userId,boolean mayViewAll) {
        requireRecording(id,userId,mayViewAll);
        return recorder.openRecording(id);
    }
    private void requireRecording(String id,Long userId,boolean mayViewAll) {
        var s=requireSession(id,userId,mayViewAll);
        if(List.of("EXPIRED","EXPIRE_PENDING").contains(s.getRecordingState()))throw new FortressException(410,"录像已到保留期限，命令审计仍可查询");
        if(!List.of("READY","INTERRUPTED").contains(s.getRecordingState()))throw new FortressException(409,"录像未完成或写入失败");
    }
    public ProtocolAuditSink sink(String id,Long userId) {
        var session=mapper.session(id); if(session==null || !session.getUserId().equals(userId)) throw failure();
        return new BoundSink(id,userId);
    }
    private final class BoundSink implements ProtocolAuditSink {
        private final String id;
        private final Long owner;
        BoundSink(String id,Long owner) { this.id=id; this.owner=owner; }
        private AuditReceipt persist(Long user,String session,String protocol,String command,String reply,Long offset,Long attempt,Phase phase,AuditEventOutcome outcome) {
            return persist(user,session,protocol,command,reply,offset,attempt,phase,outcome,null);
        }
        private AuditReceipt persist(Long user,String session,String protocol,String command,String reply,Long offset,Long attempt,Phase phase,AuditEventOutcome outcome,AuditMetadata metadata) {
            if(!Objects.equals(owner,user) || !Objects.equals(id,session)) throw failure();
            return audit.persist(Source.SSH,owner,id,protocol,command,reply,offset,attempt,phase,outcome==null?null:outcome.name(),
                    metadata==null?null:metadata.commandSource().name(),metadata==null?null:metadata.contentType().name(),
                    metadata!=null && metadata.contentTruncated());
        }
        @Override public AuditReceipt auditCommand(Long u,String s,String p,String c,String r) { return auditCommandWithOffset(u,s,p,c,r,0L,null); }
        @Override public AuditReceipt auditCommand(Long u,String s,String p,String c,String r,Long commandId) { return auditCommandWithOffset(u,s,p,c,r,0L,commandId); }
        @Override public AuditReceipt auditCommandWithOffset(Long u,String s,String p,String c,String r,Long time) { return auditCommandWithOffset(u,s,p,c,r,time,null); }
        @Override public AuditReceipt auditCommandWithOffset(Long u,String s,String p,String c,String r,Long time,Long commandId) {
            return persist(u,s,p,c,r,time,commandId,p.endsWith("BLOCKED")?Phase.BLOCKED:Phase.RECORDED,null);
        }
        @Override public AuditReceipt auditAttempt(Long u,String s,String p,String c) { return auditAttemptWithOffset(u,s,p,c,0L); }
        @Override public AuditReceipt auditAttemptWithOffset(Long u,String s,String p,String c,Long time) { return persist(u,s,p,c,"",time,null,Phase.ATTEMPT,null); }
        @Override public AuditReceipt auditResult(long e,Long u,String s,String p,String c,AuditEventOutcome outcome,String r) { return auditResultWithOffset(e,u,s,p,c,outcome,r,0L); }
        @Override public AuditReceipt auditResultWithOffset(long e,Long u,String s,String p,String c,AuditEventOutcome outcome,String r,Long time) { return persist(u,s,p,c,r,time,e,Phase.RESULT,outcome); }
        @Override public AuditReceipt auditAttemptWithOffset(Long u,String s,String p,String c,Long time,AuditMetadata metadata) {return persist(u,s,p,c,"",time,null,Phase.ATTEMPT,null,metadata);}
        @Override public AuditReceipt auditCommandWithOffset(Long u,String s,String p,String c,String r,Long time,Long attempt,AuditMetadata metadata) {return persist(u,s,p,c,r,time,attempt,Phase.RECORDED,null,metadata);}
        @Override public AuditReceipt auditResultWithOffset(long e,Long u,String s,String p,String c,AuditEventOutcome outcome,String r,Long time,AuditMetadata metadata) {return persist(u,s,p,c,r,time,e,Phase.RESULT,outcome,metadata);}
        @Override public void auditOutput(String session,String output) { if(!id.equals(session)) throw failure(); recorder.recordOutput(id,output); }
    }
    private static AuditPersistenceException failure() { return new AuditPersistenceException("SSH audit persistence unavailable"); }
}
