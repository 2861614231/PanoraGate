package com.panora.gate.fortress.database;

import com.panora.gate.fortress.database.DatabaseModels.*;
import com.panora.gate.fortress.mapper.DatabaseMapper;
import com.panora.gate.fortress.service.FortressAuditEvent;
import com.panora.gate.fortress.service.FortressAuditService;
import com.panora.gate.fortress.service.FortressAuditService.Phase;
import com.panora.gate.fortress.service.FortressAuditService.Source;
import com.panora.gate.fortress.service.FortressException;
import com.panora.gate.fortress.spi.AuditPersistenceException;
import jakarta.annotation.PostConstruct;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** Independent MySQL transactions: no target operation starts before its attempt is committed. */
@Service
public class DatabaseAuditService {
    private static final int REPLAY_BATCH_SIZE=32;
    private static final int REPLAY_EVENT_LIMIT=1000;
    private static final int REPLAY_TEXT_LIMIT=1024*1024;

    public record ReplayEvent(String id,String attemptId,String phase,long offsetMillis,
                              String commandText,String replyText,String outcome,boolean contentTruncated) { }
    public record Replay(String protocol,String state,List<ReplayEvent> events,boolean limited) { }

    private final DatabaseMapper mapper;
    private final FortressAuditService audit;
    public DatabaseAuditService(DatabaseMapper mapper,FortressAuditService audit){this.mapper=mapper;this.audit=audit;}
    @PostConstruct public void recover(){mapper.recoverSessions();}
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void create(String id,Grant grant,String clientIp) {
        var t=grant.target();var s=new Session();s.setId(id);s.setUserId(grant.userId());s.setAccountId(grant.accountId());
        s.setEndpointId(t.getFortressEndpointId());s.setAssetIpId(t.getFortressAssetIpId());s.setAssetName(t.getAssetName());
        s.setHostAddress(t.getIpAddress());s.setPort(t.getPort());s.setAccountName(grant.accountName());s.setProtocol(t.getProtocol());s.setClientIp(clientIp);
        mapper.insertSession(s);
    }
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void activate(String id){if(mapper.activateSession(id)!=1)throw failure();}
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void finish(String id,boolean failed,String reason){mapper.closeSession(id,failed?"FAILED":"CLOSED",reason);}
    public long attempt(String id,String protocol,String command){return persist(id,protocol,command,"",null,Phase.ATTEMPT,null,false);}
    public void result(String id,String protocol,String command,long attempt,String outcome,String reply,boolean truncated){
        persist(id,protocol,command,reply,attempt,Phase.RESULT,outcome,truncated);
    }
    public void blocked(String id,String protocol,String command,String reason){persist(id,protocol,command,reason,null,Phase.BLOCKED,"DENIED",false);}
    private long persist(String id,String protocol,String command,String reply,Long attempt,Phase phase,String outcome,boolean truncated) {
        return audit.persist(Source.DATABASE,null,id,protocol,command,reply,0L,attempt,phase,outcome,"WEB_DATABASE","TEXT",truncated).eventId();
    }
    public List<Session> sessions(Long userId){return mapper.sessions(userId);}
    public Session requireSession(String id,Long userId,boolean all) {
        var s=mapper.session(id);if(s==null)throw FortressException.missing();
        if(!all && !s.getUserId().equals(userId))throw FortressException.denied();return s;
    }
    public List<FortressAuditEvent> events(String id,Long userId,boolean all,long afterId){requireSession(id,userId,all);return audit.events(Source.DATABASE,id,afterId);}
    public FortressAuditService.CommandPage commands(String id,Long userId,boolean all,long afterId){requireSession(id,userId,all);return audit.commands(Source.DATABASE,id,afterId);}
    /** A bounded snapshot of committed audit data; never opens or executes a target session. */
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Replay replay(String id,Long userId,boolean all) {
        var session=requireSession(id,userId,all);
        if(!"CLOSED".equals(session.getState()) && !"FAILED".equals(session.getState()))
            throw new FortressException(409,"会话尚未结束，暂不可回放");
        var frames=new ArrayList<ReplayEvent>();
        long afterId=0,offset=0;
        int textLength=0;
        LocalDateTime origin=null;
        boolean limited=false;
        load: while(true) {
            var batch=mapper.replayEvents(id,afterId,REPLAY_BATCH_SIZE);
            for(var event:batch) {
                int length=size(event.getCommandText())+size(event.getReplyText());
                if(frames.size()>=REPLAY_EVENT_LIMIT || length>REPLAY_TEXT_LIMIT-textLength) {
                    limited=true;
                    break load;
                }
                if(origin==null) origin=event.getCreatedAt();
                if(origin!=null && event.getCreatedAt()!=null)
                    offset=Math.max(offset,Duration.between(origin,event.getCreatedAt()).toMillis());
                afterId=event.getId();
                textLength+=length;
                frames.add(new ReplayEvent(Long.toString(afterId),event.getAttemptId()==null?null:event.getAttemptId().toString(),
                        event.getPhase(),offset,event.getCommandText(),event.getReplyText(),event.getOutcome(),event.isContentTruncated()));
            }
            if(batch.size()<REPLAY_BATCH_SIZE)break;
        }
        if(frames.isEmpty())throw new FortressException(404,"此数据库会话没有可回放的命令记录");
        return new Replay(session.getProtocol(),session.getState(),frames,limited);
    }
    private static int size(String text){return text==null?0:text.length();}
    private static AuditPersistenceException failure(){return new AuditPersistenceException("Database audit unavailable");}
}
