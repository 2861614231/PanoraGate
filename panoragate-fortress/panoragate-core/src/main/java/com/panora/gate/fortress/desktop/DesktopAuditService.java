package com.panora.gate.fortress.desktop;

import com.panora.gate.fortress.desktop.DesktopModels.*;
import com.panora.gate.fortress.mapper.DesktopMapper;
import com.panora.gate.fortress.service.FortressAuditEvent;
import com.panora.gate.fortress.service.FortressAuditService;
import com.panora.gate.fortress.service.FortressAuditService.Phase;
import com.panora.gate.fortress.service.FortressAuditService.Source;
import com.panora.gate.fortress.service.FortressException;
import com.panora.gate.fortress.spi.AuditPersistenceException;
import jakarta.annotation.PostConstruct;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** Independent MySQL transactions: no target operation starts before its attempt is committed. */
@Service
public class DesktopAuditService {
    private final DesktopMapper mapper;
    private final FortressAuditService audit;
    public DesktopAuditService(DesktopMapper mapper,FortressAuditService audit){this.mapper=mapper;this.audit=audit;}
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
        return audit.persist(Source.DESKTOP,null,id,protocol,command,reply,0L,attempt,phase,outcome,"WEB_DESKTOP","TEXT",truncated).eventId();
    }
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void recording(String id,String state,long bytes){if(mapper.recording(id,state,bytes)!=1)throw failure();}
    public void event(String id,String protocol,String type){persist(id,protocol,type,"",null,Phase.LIFECYCLE,null,false);}
    public List<Session> sessions(Long userId){return mapper.sessions(userId);}
    public Session requireSession(String id,Long userId,boolean all) {
        var s=mapper.session(id);if(s==null)throw FortressException.missing();
        if(!all && !s.getUserId().equals(userId))throw FortressException.denied();return s;
    }
    public List<FortressAuditEvent> events(String id,Long userId,boolean all,long afterId){requireSession(id,userId,all);return audit.events(Source.DESKTOP,id,afterId);}
    private static AuditPersistenceException failure(){return new AuditPersistenceException("Desktop audit unavailable");}
}
