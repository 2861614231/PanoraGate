package com.panora.gate.web.fortress.ssh;

import com.panora.gate.fortress.account.ManualLogin;

import com.panora.gate.fortress.account.ManagedCredentialService;
import com.panora.gate.fortress.service.FortressException;
import com.panora.gate.fortress.rules.CommandApprovalService;
import com.panora.gate.fortress.ssh.*;
import com.panora.gate.fortress.ssh.vt.TerminalEmulationMode;
import com.panora.gate.fortress.spi.*;
import com.panora.gate.web.fortress.ssh.SshTickets.Handshake;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import tools.jackson.databind.json.JsonMapper;

/** One coordinator for every SSH entry: common limits, authorization, audit and termination. */
@Component
public class SshSessions {
    private static final class Active {
        final String id=UUID.randomUUID().toString();
        final Handshake auth;
        final SshTransport transport;
        final AtomicBoolean closed=new AtomicBoolean(),checking=new AtomicBoolean();
        volatile SshTerminal terminal;
        volatile SshConnection connection;
        volatile boolean ready;
        volatile Thread openingThread;
        Active(Handshake auth,SshTransport transport) {this.auth=auth;this.transport=transport;}
    }
    private final ConcurrentMap<String,Active> active=new ConcurrentHashMap<>();
    private final ExecutorService connections=Executors.newVirtualThreadPerTaskExecutor();
    private final SshAccessService access;
    private final ManagedCredentialService credentials;
    private final SshAuditService audit;
    private final LocalSessionRecorder recorder;
    private final SshLoginSessions logins;
    private final CommandApprovalService commandApprovals;
    private final JsonMapper json=JsonMapper.builder().build();
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(SshSessions.class);
    @org.springframework.beans.factory.annotation.Autowired
    public SshSessions(SshAccessService access,ManagedCredentialService credentials,SshAuditService audit,LocalSessionRecorder recorder,SshLoginSessions logins,CommandApprovalService commandApprovals) {
        this.access=access;this.credentials=credentials;this.audit=audit;this.recorder=recorder;this.logins=logins;this.commandApprovals=commandApprovals;
    }
    /** Compatibility constructor for focused tests that exercise SSH transport without command approvals. */
    public SshSessions(SshAccessService access,ManagedCredentialService credentials,SshAuditService audit,LocalSessionRecorder recorder,SshLoginSessions logins) {
        this(access,credentials,audit,recorder,logins,null);
    }
    public void register(WebSocketSession socket,Handshake auth) throws IOException {
        try {register(new WebTransport(socket),auth);}
        catch(RuntimeException ex) { /* Admission already closed the transport and finalized any audit. */ }
    }
    synchronized SshTransport.Control register(SshTransport transport,Handshake auth) {
        if(active.size()>=100 || active.values().stream().filter(s->s.auth.grant.userId().equals(auth.grant.userId())).count()>=5) {
            transport.close("LIMIT_REACHED");throw new FortressException(429,"SSH 会话数量已达上限");
        }
        var entry=new Active(auth,transport);
        try {
            validate(entry);
            audit.create(entry.id,auth.grant,auth.clientIp,auth.filesOnly ? "WEB_SFTP" : transport.entryType());
            if (!auth.filesOnly) recorder.startRecording(entry.id,"ssh",auth.grant.userId(),auth.columns,auth.rows);
            if(active.putIfAbsent(transport.id(),entry)!=null)throw new IllegalStateException("Duplicate SSH transport");
            connections.submit(()->open(entry));
        }catch(RuntimeException ex) {
            active.remove(transport.id(),entry);try {if(!auth.filesOnly)recorder.stopRecording(entry.id);}catch(RuntimeException ignored) { }
            try {audit.finish(entry.id,true,"AUDIT_FAILED",false);}catch(RuntimeException ignored) { }
            transport.close("AUDIT_FAILED");throw ex;
        }
        return new SshTransport.Control() {
            @Override public void input(byte[] data) {inputBytes(entry,data);}
            @Override public void resize(int columns,int rows) {resizeTerminal(entry,columns,rows);}
            @Override public void disconnected() {close(entry,"CLIENT_CLOSED");}
        };
    }
    private void open(Active e) {
        e.openingThread=Thread.currentThread();
        try {
            if(e.closed.get())return;validate(e);
            access.checkApproval(e.auth.grant,e.auth.approvalId,false);
            var g=e.auth.grant;var t=g.target();
            if (e.auth.filesOnly) {
                if (!(e.transport instanceof WebTransport)) throw FortressException.denied();
                access.requireSftp(g);
            }
            var secret=ManualLogin.ACCOUNT_ID.equals(g.accountId())
                    ?ManualLogin.credential(g.accountName(),e.auth.takePassword())
                    :credentials.resolve(credentials.issue(g.userId(),t.getFortressEndpointId(),t.getFortressAssetIpId(),g.accountId(),"ssh"),e.auth.takePassword());
            String pin=SshModels.UNVERIFIED_HOST_FINGERPRINT.equals(g.fingerprint()) ? null : g.fingerprint();
            var connection=SshConnection.connect(t.getIpAddress(),t.getPort(),secret.username(),secret.password(),pin);
            e.connection=connection;
            if(e.closed.get()) {connection.close();return;}
            if(e.auth.filesOnly) {
                // Fail before announcing readiness if the remote subsystem is disabled.
                try (var ignored=connection.files()) { validate(e); }
                ready(e);
                return;
            }
            CommandRuleChecker checker=new CommandRuleChecker(){
                @Override public CommandRuleDecision check(Long user,String protocol,String command){
                    var decision=access.checkCommand(g,command);
                    if(commandApprovals==null) return decision;
                    return commandApprovals.ssh(user,null,e.id,g,command,decision);
                }
                @Override public CommandRuleDecision checkUnconfirmed(Long user,String protocol){return access.checkUnconfirmedCommand(g);}
                @Override public CommandRuleDecision checkExec(Long user,String protocol,String command){return access.checkExecCommand(g,command);}
            };
            var terminal=SshTerminal.attach(connection,e.id,g.userId(),
                    audit.sink(e.id,g.userId()),recorder,checker,
                    data->{try {e.transport.output(data);}catch(IOException ex) {throw new IllegalStateException("SSH client output unavailable");}},
                    reason->close(e,reason),e.auth.columns,e.auth.rows,TerminalEmulationMode.SHADOW);
            e.terminal=terminal;
            if(e.closed.get()) {terminal.close();return;}
            ready(e);terminal.start();
        }catch(Exception ex) {close(e,ex instanceof AuditPersistenceException?"AUDIT_FAILED":"CONNECT_FAILED");}
        finally {e.openingThread=null;}
    }
    private void ready(Active e) throws IOException {
        validate(e);
        access.checkApproval(e.auth.grant,e.auth.approvalId,true);
        audit.activate(e.id);
        e.ready=true;
        e.transport.ready(e.id);
    }
    record FileSession(SshModels.Grant grant,SshConnection connection,Runnable validate) { }
    FileSession files(String id,Long userId,String loginKey,String clientIp) {
        // active is bounded to 100 connections. The business id is not the WebSocket id.
        for (var e : active.values()) {
            if (!e.id.equals(id) || !(e.transport instanceof WebTransport) || !e.ready
                    || !e.auth.grant.userId().equals(userId) || !e.auth.loginKey.equals(loginKey)
                    || !e.auth.clientIp.equals(clientIp)) continue;
            validate(e);
            return new FileSession(e.auth.grant,e.connection,()->validate(e));
        }
        throw FortressException.denied();
    }
    private void inputBytes(Active e,byte[] data) {
        try {
            validate(e);if(data==null || data.length>16384)throw new IllegalArgumentException();
            if(e.terminal!=null)e.terminal.input(data);
        }catch(Exception ex) {close(e,ex instanceof AuditPersistenceException?"AUDIT_FAILED":"INPUT_DENIED");}
    }
    private void resizeTerminal(Active e,int columns,int rows) {
        try {validate(e);if(e.terminal!=null)e.terminal.resize(columns,rows);}
        catch(Exception ex) {close(e,ex instanceof AuditPersistenceException?"AUDIT_FAILED":"INPUT_DENIED");}
    }
    public void message(WebSocketSession socket,String payload) {
        var e=active.get(socket.getId());if(e==null)return;
        try {
            var node=json.readTree(payload);
            if(!node.isObject() || !node.path("type").isString())throw new IllegalArgumentException();
            String type=node.path("type").asString();
            if("close".equals(type)) {close(e,"USER_CLOSED");return;}
            if(e.auth.filesOnly) throw FortressException.denied();
            if("input".equals(type) && node.path("data").isString())inputBytes(e,node.path("data").asString().getBytes(StandardCharsets.UTF_8));
            else if("resize".equals(type) && node.path("columns").isIntegralNumber() && node.path("rows").isIntegralNumber())resizeTerminal(e,node.path("columns").asInt(),node.path("rows").asInt());
            else throw new IllegalArgumentException();
        }catch(Exception ex) {close(e,"INPUT_DENIED");}
    }
    public void disconnected(WebSocketSession socket) {var e=active.get(socket.getId());if(e!=null)close(e,"CLIENT_CLOSED");}
    public void terminate(String id,Long userId,boolean mayCloseAll) {
        audit.requireSession(id,userId,mayCloseAll);
        for(var e:active.values())if(e.id.equals(id)) {close(e,"OPERATOR_CLOSED");return;}
    }
    private void validate(Active e) {
        if(e.closed.get())throw FortressException.denied();logins.require(e.auth.loginKey,e.auth.grant.userId());access.revalidate(e.auth.grant);
        if(e.ready && (!e.transport.isOpen() || !e.connection.isOpen())) throw FortressException.denied();
        if(e.auth.filesOnly) access.requireSftp(e.auth.grant);
    }
    @Scheduled(fixedDelay=2000) public void watch() {
        for(var e:active.values()) {
            if(!e.checking.compareAndSet(false,true))continue;
            try {connections.submit(()->{
                try {validate(e);if(e.terminal!=null)e.terminal.tick();e.transport.check();}
                catch(Exception ex) {close(e,ex instanceof AuditPersistenceException?"AUDIT_FAILED":"AUTHORIZATION_ENDED");}
                finally {e.checking.set(false);}
            });}catch(RejectedExecutionException ex) {e.checking.set(false);close(e,"SERVER_SHUTDOWN");}
        }
    }
    private void close(Active e,String reason) {
        e.auth.takePassword();
        if(!e.closed.compareAndSet(false,true))return;
        active.remove(e.transport.id(),e);
        Thread opening=e.openingThread;if(opening!=null && opening!=Thread.currentThread())opening.interrupt();
        boolean ok=true;
        try {if(e.terminal!=null)e.terminal.close();else if(e.connection!=null)e.connection.close();}catch(RuntimeException ex) {ok=false;reason="AUDIT_FAILED";}
        try {if(!e.auth.filesOnly)recorder.stopRecording(e.id);}catch(RuntimeException ex) {ok=false;reason="AUDIT_FAILED";}
        try {audit.finish(e.id,!Set.of("REMOTE_CLOSED","USER_CLOSED","CLIENT_CLOSED","OPERATOR_CLOSED","SERVER_SHUTDOWN").contains(reason),reason,ok);}
        catch(RuntimeException ex) {log.error("SSH session final audit unavailable: sessionId={}, exception={}",e.id,ex.getClass().getSimpleName());}
        e.transport.close(reason);
    }
    @PreDestroy public void shutdown() {for(var e:active.values())close(e,"SERVER_SHUTDOWN");connections.close();}

    private final class WebTransport implements SshTransport {
        private final WebSocketSession socket;
        WebTransport(WebSocketSession socket) {this.socket=new ConcurrentWebSocketSessionDecorator(socket,5000,1024*1024);}
        @Override public String id() {return socket.getId();}
        @Override public String entryType() {return "WEB";}
        @Override public boolean isOpen() {return socket.isOpen();}
        private void send(Map<String,?> message) throws IOException {socket.sendMessage(new TextMessage(json.writeValueAsString(message)));}
        @Override public void ready(String id) throws IOException {send(Map.of("type","ready","sessionId",id));}
        @Override public void output(String text) throws IOException {send(Map.of("type","output","data",text));}
        @Override public void check() throws IOException {if(!isOpen())throw new IOException("SSH WebSocket closed");socket.sendMessage(new PingMessage());}
        @Override public void close(String reason) {
            try {if(socket.isOpen()) {send(Map.of("type","closed","reason",reason));socket.close(CloseStatus.NORMAL);}}
            catch(Exception ignored) {try {socket.close(CloseStatus.SERVER_ERROR);}catch(IOException ignoredClose) { }}
        }
    }
}
