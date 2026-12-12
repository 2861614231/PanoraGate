package com.panora.gate.web.fortress.database;

import com.panora.gate.fortress.account.ManualLogin;

import com.panora.gate.fortress.account.ManagedCredentialService;
import com.panora.gate.fortress.database.*;
import com.panora.gate.fortress.database.DatabaseModels.*;
import com.panora.gate.fortress.database.protocol.*;
import com.panora.gate.fortress.database.protocol.DatabaseConnection.Reply;
import com.panora.gate.fortress.service.FortressException;
import com.panora.gate.fortress.rules.CommandApprovalService;
import com.panora.gate.fortress.rules.RuleModels.PendingCommandApproval;
import com.panora.gate.web.fortress.ssh.SshLoginSessions;
import com.panora.gate.common.core.domain.model.LoginUser;
import jakarta.annotation.PreDestroy;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class DatabaseSessions {
    public record Opened(String id,String protocol,int idleSeconds,int maxSeconds) { }
    private static final class Active {
        final String id=UUID.randomUUID().toString(),loginKey;
        final Grant grant;
        final AtomicBoolean closed=new AtomicBoolean(),busy=new AtomicBoolean();
        final long started=System.nanoTime();
        volatile long lastUsed=started;
        volatile DatabaseConnection connection;
        volatile boolean auditCreated,failed;
        volatile String reason;
        Active(Grant grant,String loginKey){this.grant=grant;this.loginKey=loginKey;}
    }
    private final ConcurrentMap<String,Active> active=new ConcurrentHashMap<>();
    private final ExecutorService workers=Executors.newVirtualThreadPerTaskExecutor();
    private final DatabaseAccessService access;
    private final ManagedCredentialService credentials;
    private final DatabaseConnector connector;
    private final DatabaseAuditService audit;
    private final SshLoginSessions logins;
    private final CommandApprovalService commandApprovals;
    private final JsonMapper json=JsonMapper.builder().build();
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(DatabaseSessions.class);
    @org.springframework.beans.factory.annotation.Autowired
    public DatabaseSessions(DatabaseAccessService access,ManagedCredentialService credentials,DatabaseConnector connector,DatabaseAuditService audit,SshLoginSessions logins,CommandApprovalService commandApprovals){
        this.access=access;this.credentials=credentials;this.connector=connector;this.audit=audit;this.logins=logins;this.commandApprovals=commandApprovals;
    }
    public DatabaseSessions(DatabaseAccessService access,ManagedCredentialService credentials,DatabaseConnector connector,DatabaseAuditService audit,SshLoginSessions logins){this(access,credentials,connector,audit,logins,null);}
    public Opened open(LoginUser login,ConnectRequest request,String clientIp) {
        logins.require(login.getToken(),login.getUserId());
        var manual=request.manualLogin();
        ManualLogin.validateRequest(manual,request.accountId(),request.accountPassword());
        var grant=request.approvalId()!=null?access.authorizeForConnection(login.getUserId(),request.endpointId(),request.ipId(),request.accountId(),manual==null?null:manual.username(),request.approvalId())
                :manual==null?access.authorize(login.getUserId(),request.endpointId(),request.ipId(),request.accountId())
                :access.authorizeLogin(login.getUserId(),request.endpointId(),request.ipId(),null,manual.username());
        var suppliedCredential=manual==null?null:manual.databaseCredential(connector.requiresDatabaseName(grant.target().getProtocol()));
        var session=new Active(grant,login.getToken());
        synchronized(active) {
            if(active.size()>=100 || active.values().stream().filter(s->s.grant.userId().equals(login.getUserId())).count()>=5)
                throw new FortressException(429,"数据库会话数量已达上限（每用户 5 个，全局 100 个）");
            active.put(session.id,session);
        }
        try {
            audit.create(session.id,grant,clientIp);session.auditCreated=true;
            access.checkApproval(grant,request.approvalId(),false);validate(session);
            var credential=manual!=null?suppliedCredential:credentials.resolve(credentials.issue(grant.userId(),request.endpointId(),request.ipId(),request.accountId(),grant.target().getProtocol()),request.accountPassword());
            validate(session);
            var target=grant.target();
            var connection=connector.open(target.getProtocol(),target.getIpAddress(),target.getPort(),credential.username(),credential.password(),credential.params());
            session.connection=connection;
            if(session.closed.get()){connection.close();throw FortressException.denied();}
            validate(session);access.checkApproval(grant,request.approvalId(),true);audit.activate(session.id);
            return new Opened(session.id,target.getProtocol(),600,3600);
        } catch(FortressException ex){close(session,true,"ACCESS_DENIED");throw ex;}
        catch(IllegalArgumentException ex){close(session,true,"UNSUPPORTED_CONFIGURATION");throw FortressException.invalid(ex.getMessage());}
        catch(Exception ex){close(session,true,"CONNECT_FAILED");throw new FortressException(502,"数据库连接失败，请检查目标连通性、登录凭据与 TLS 配置");}
    }
    public Object execute(LoginUser login,String id,String command) { return execute(login,id,command,null); }
    public Object execute(LoginUser login,String id,String command,String approvalId) {
        var s=require(id,login.getUserId(),false);
        if(!Objects.equals(s.loginKey,login.getToken()))throw FortressException.denied();
        if(s.connection==null)throw new FortressException(409,"数据库连接尚未就绪");
        if(!s.busy.compareAndSet(false,true))throw new FortressException(409,"此会话已有命令正在执行");
        try {
            validate(s);s.lastUsed=System.nanoTime();
            var decision=access.checkCommand(s.grant,command);
            if(decision.isApprovalRequired()){
                if(commandApprovals==null){audit.blocked(id,s.grant.target().getProtocol(),command,"COMMAND_APPROVAL_UNAVAILABLE");throw FortressException.denied();}
                PendingCommandApproval pending=commandApprovals.database(s.grant.userId(),login.getUsername(),id,s.grant,command,decision,approvalId);
                if(pending!=null){audit.blocked(id,s.grant.target().getProtocol(),command,"COMMAND_APPROVAL_"+pending.status());return pending;}
            }else if(approvalId!=null){audit.blocked(id,s.grant.target().getProtocol(),command,"STALE_COMMAND_APPROVAL");throw FortressException.denied();}
            else if(!decision.isAllowed()){audit.blocked(id,s.grant.target().getProtocol(),command,decision.getMessage());throw FortressException.denied();}
            try {connector.validateCommand(s.grant.target().getProtocol(),command);}
            catch(IllegalArgumentException ex){audit.blocked(id,s.grant.target().getProtocol(),command,ex.getMessage());throw FortressException.invalid(ex.getMessage());}
            long attempt=audit.attempt(id,s.grant.target().getProtocol(),command);
            Reply result;
            var task=workers.submit(()->{validate(s);return s.connection.execute(command);});
            try {result=task.get(18,TimeUnit.SECONDS);}
            catch(Exception ex){
                task.cancel(true);
                // Cancellation does not establish whether a write took effect. Never retry automatically.
                audit.result(id,s.grant.target().getProtocol(),command,attempt,"UNKNOWN","执行中断或目标拒绝命令；写操作是否生效请在目标侧核实",false);
                close(s,true,"EXECUTION_FAILED");
                throw new FortressException(502,"执行失败或超时，会话已关闭；写操作是否生效请在目标侧核实");
            }
            audit.result(id,s.grant.target().getProtocol(),command,attempt,"SUCCEEDED",json.writeValueAsString(result),result.truncated());
            validate(s);s.lastUsed=System.nanoTime();return result;
        } catch(FortressException ex){if(ex.status()!=400 && ex.status()!=403 || s.closed.get())close(s,true,"ACCESS_DENIED");throw ex;}
        catch(Exception ex){close(s,true,"AUDIT_FAILED");throw new FortressException(503,"数据库审计不可用，会话已关闭");}
        finally{s.busy.set(false);}
    }
    private void validate(Active s) {
        if(s.closed.get())throw FortressException.denied();
        long now=System.nanoTime();
        if(now-s.started>TimeUnit.HOURS.toNanos(1) || now-s.lastUsed>TimeUnit.MINUTES.toNanos(10))throw FortressException.denied();
        try {logins.require(s.loginKey,s.grant.userId());access.revalidate(s.grant);}
        catch(RuntimeException ex){close(s,true,"ACCESS_REVOKED_OR_EXPIRED");throw ex;}
    }
    private Active require(String id,Long owner,boolean all) {
        var s=active.get(id);if(s==null)throw new FortressException(410,"数据库会话已结束，请重新连接");
        if(!all && !s.grant.userId().equals(owner))throw FortressException.denied();return s;
    }
    public void terminate(String id,Long owner,boolean all){var s=active.get(id);if(s==null){audit.requireSession(id,owner,all);return;}close(require(id,owner,all),false,"USER_CLOSED");}
    private void close(Active s,boolean failed,String reason) { synchronized(s) {
        if(s.closed.compareAndSet(false,true)){s.failed=failed;s.reason=reason;var connection=s.connection;if(connection!=null)connection.close();}
        if(!s.auditCreated){active.remove(s.id,s);return;}
        try {audit.finish(s.id,s.failed,s.reason);active.remove(s.id,s);}
        catch(RuntimeException ex){log.warn("Database session finalization pending: {}",s.id);}
    } }
    @Scheduled(fixedDelay=5000) public void revalidate() {
        for(var s:active.values()) {
            if(s.closed.get()){close(s,s.failed,s.reason);continue;}
            try{validate(s);}catch(RuntimeException ex){close(s,true,"ACCESS_REVOKED_OR_EXPIRED");}
        }
    }
    @PreDestroy public void shutdown(){for(var s:active.values())close(s,true,"SERVER_STOPPED");workers.shutdownNow();}
}
