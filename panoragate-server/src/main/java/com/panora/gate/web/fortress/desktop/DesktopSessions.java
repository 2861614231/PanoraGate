package com.panora.gate.web.fortress.desktop;

import com.panora.gate.fortress.account.ManualLogin;

import com.alibaba.fastjson2.*;
import com.panora.gate.fortress.account.ManagedCredentialService;
import com.panora.gate.fortress.desktop.*;
import com.panora.gate.fortress.desktop.DesktopModels.Grant;
import com.panora.gate.fortress.protocol.rdp.FreeRdpSessionRuntimeFactory;
import com.panora.gate.fortress.protocol.rdp.RdpProperties;
import com.panora.gate.fortress.protocol.vnc.VernacularSessionRuntimeFactory;
import com.panora.gate.fortress.protocol.vnc.VncProperties;
import com.panora.gate.fortress.service.FortressException;
import com.panora.gate.fortress.spi.desktop.*;
import com.panora.gate.web.fortress.ssh.SshLoginSessions;
import jakarta.annotation.PreDestroy;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;

/** Server-owned target snapshots; credentials never enter tickets, websocket messages or logs. */
@Component
public class DesktopSessions {
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(DesktopSessions.class);
    private static final class Active {
        final String id=UUID.randomUUID().toString();
        final DesktopTickets.Handshake auth;
        final WebSocketSession socket;
        final AtomicBoolean closing=new AtomicBoolean(),terminated=new AtomicBoolean();
        final long created=System.nanoTime();
        final LongAdder inputCount=new LongAdder();
        volatile long lastInput=created,lastSummary=created;
        DesktopClientChannel channel;
        volatile DesktopSessionRuntime runtime;
        volatile RdpExchange drive;
        volatile Future<?> task;
        volatile boolean audited,failed,started,reserved,finalized;
        volatile String reason="CLIENT_CLOSED";
        long rateSecond,ackSecond;int rate,ackRate;
        Active(DesktopTickets.Handshake auth,WebSocketSession socket){this.auth=auth;this.socket=socket;}
    }
    private final Map<String,DesktopSessionRuntimeFactory> factories;
    private final ConcurrentMap<String,Active> active=new ConcurrentHashMap<>();
    private final ExecutorService workers=Executors.newVirtualThreadPerTaskExecutor();
    private final DesktopAccessService access;
    private final DesktopAuditService audit;
    private final ManagedCredentialService credentials;
    private final LocalDesktopRecordings recordings;
    private final SshLoginSessions logins;
    private final RdpProperties rdpProperties;
    private final VncProperties vncProperties;
    DesktopSessions(FreeRdpSessionRuntimeFactory rdp,VernacularSessionRuntimeFactory vnc,
            DesktopAccessService access,DesktopAuditService audit,ManagedCredentialService credentials,
            LocalDesktopRecordings recordings,SshLoginSessions logins,RdpProperties rdpProperties) {
        this(rdp,vnc,access,audit,credentials,recordings,logins,rdpProperties,new VncProperties());
    }
    @org.springframework.beans.factory.annotation.Autowired
    public DesktopSessions(FreeRdpSessionRuntimeFactory rdp,VernacularSessionRuntimeFactory vnc,
            DesktopAccessService access,DesktopAuditService audit,ManagedCredentialService credentials,
            LocalDesktopRecordings recordings,SshLoginSessions logins,RdpProperties rdpProperties,VncProperties vncProperties) {
        this.vncProperties=vncProperties;
        factories=Map.of("rdp",rdp,"vnc",vnc);this.access=access;this.audit=audit;this.credentials=credentials;this.recordings=recordings;this.logins=logins;this.rdpProperties=rdpProperties;
    }
    public Map<String,Object> capabilities() {
        var result=new LinkedHashMap<String,Object>();
        factories.forEach((protocol,factory)->{String error=factory.readinessError();result.put(protocol,Map.of("enabled",factory.isEnabled(),"ready",error==null,"message",error==null?"可用":error));});
        return result;
    }
    public DesktopSessionRuntimeFactory requireRuntime(String protocol) {
        var factory=factories.get(protocol);if(factory==null)throw FortressException.invalid("不支持的桌面协议");
        String error=factory.readinessError();if(error!=null)throw new FortressException(503,error);return factory;
    }
    void register(WebSocketSession original,DesktopTickets.Handshake auth) {
        var socket=new ConcurrentWebSocketSessionDecorator(original,10000,16*1024*1024);
        var session=new Active(auth,socket);
        int binaryChunkBytes="rdp".equals(auth.grant.target().getProtocol())?rdpProperties.getWebsocketBinaryChunkBytes():Integer.MAX_VALUE;
        session.channel=new WebSocketDesktopClientChannel(socket,binaryChunkBytes,()->!session.closing.get(),()->stop(session,false,"CLIENT_CLOSED"));
        synchronized(active) {
            if(active.size()>=8 || active.values().stream().filter(s->s.auth.grant.userId().equals(auth.grant.userId())).count()>=2
                    || active.values().stream().filter(s->s.auth.grant.target().getFortressAssetIpId().equals(auth.grant.target().getFortressAssetIpId())).count()>=2) {
                try{socket.close(CloseStatus.POLICY_VIOLATION);}catch(Exception ignored){}return;
            }
            active.put(original.getId(),session);
        }
        session.task=workers.submit(()->open(session));
    }
    private void open(Active s) {
        try {
            var grant=s.auth.grant;String protocol=grant.target().getProtocol();
            var factory=requireRuntime(protocol);validate(s);
            audit.create(s.id,grant,s.auth.clientIp);s.audited=true;
            recordings.reserveNative(s.id,protocol);s.reserved=true;
            access.checkApproval(grant,s.auth.approvalId,false);validate(s);
            var target=grant.target();
            boolean manualLogin=ManualLogin.ACCOUNT_ID.equals(grant.accountId());
            var c=manualLogin
                    ?ManualLogin.credential(grant.accountName(),s.auth.takePassword())
                    :credentials.resolve(credentials.issue(grant.userId(),target.getFortressEndpointId(),target.getFortressAssetIpId(),grant.accountId(),protocol),s.auth.takePassword());
            String domain=c.params().getString("domain","");
            if(domain.length()>255 || domain.codePoints().anyMatch(Character::isISOControl))throw FortressException.invalid("Windows 域格式错误");
            validate(s);
            DesktopClientChannel channel=s.channel;
            var permissions=grant.exchange();
            if("rdp".equals(protocol) && permissions.rdpDrive() && rdpProperties.isFileTransferEnabled()
                    && (rdpProperties.isFileTransferUploadEnabled() || rdpProperties.isFileTransferDownloadEnabled())) {
                s.drive=new RdpExchange(s.id,rdpProperties,audit);
            }
            var launch=new DesktopLaunchRequest(target.getIpAddress(),target.getPort(),c.username(),c.password(),domain,s.auth.width,s.auth.height,
                    s.drive==null ? null : s.drive.directory(),s.drive==null ? null : rdpProperties.getFileTransferDriveName(),
                    Long.toString(grant.userId()),target.getAssetName(),s.id,permissions.clipboardUpload(),permissions.clipboardDownload());
            var runtime=factory.create(s.id,null,grant.userId(),launch,channel,new DesktopSessionLifecycleListener() {
                @Override public void onStarted(DesktopSessionRuntime runtime){
                    try{validate(s);access.checkApproval(grant,s.auth.approvalId,true);audit.activate(s.id);s.started=true;audit.event(s.id,protocol,"CONNECTED");}
                    catch(RuntimeException ex){stop(s,true,"AUDIT_OR_ACCESS_FAILED");throw ex;}
                }
                @Override public void onTerminated(DesktopSessionRuntime runtime,Throwable failure){
                    if(failure!=null){s.failed=true;s.reason="PROTOCOL_OR_RECORDING_FAILED";}
                    s.terminated.set(true);stop(s,s.failed,s.reason);finish(s);
                }
            });
            s.runtime=runtime;
            if(s.closing.get())runtime.stop();
            channel.sendText(JSON.toJSONString(Map.of("type","session","sessionId",s.id,"protocol",protocol,
                    "accountName",c.username(),"manualLogin",manualLogin)));
            runtime.run();
        } catch(Throwable ex){
            log.warn("Desktop connection ended before ready: sessionId={}",s.id);
            if(!s.closing.get() && ex instanceof FortressException reason) {
                try{s.channel.sendText(JSON.toJSONString(Map.of("type","error","message",reason.getMessage())));}
                catch(Exception ignored){}
            }
            s.terminated.set(true);stop(s,true,"CONNECT_FAILED");finish(s);
        } finally {
            s.terminated.set(true);stop(s,s.failed,s.reason);finish(s);
        }
    }
    private void validate(Active s) {
        if(s.closing.get())throw FortressException.denied();
        long now=System.nanoTime();
        if(now-s.created>TimeUnit.HOURS.toNanos(8) || now-s.lastInput>TimeUnit.MINUTES.toNanos(30)
                || !s.started && now-s.created>TimeUnit.SECONDS.toNanos(120))throw FortressException.denied();
        logins.require(s.auth.loginKey,s.auth.grant.userId());access.revalidate(s.auth.grant);
        if(s.reserved)recordings.check(s.id);
    }
    void message(WebSocketSession socket,String payload) {
        var s=active.get(socket.getId());if(s==null || s.closing.get())return;
        try {
            if(payload.length()>131072)throw FortressException.invalid("输入过长");
            var value=JSON.parseObject(payload);if(value==null)throw FortressException.denied();
            String type=value.getString("type");
            // This socket can only close its own session, even if its grant or login expired.
            if("close".equals(type)){stop(s,false,"CLIENT_CLOSED");return;}
            if("frame-ack".equals(type)||"vnc-ack".equals(type)) {
                synchronized(s){long second=System.nanoTime()/1_000_000_000L;if(second!=s.ackSecond){s.ackSecond=second;s.ackRate=0;}if(++s.ackRate>1200)throw FortressException.denied();}
                if(s.runtime==null)throw FortressException.denied();
                var ack=new JSONObject();ack.put("type",type);
                if("frame-ack".equals(type)){
                    if(!"rdp".equals(s.auth.grant.target().getProtocol()))throw FortressException.denied();
                    ack.put("frameId",integer(value,"frameId",0,0xffffffffL));ack.put("totalFramesDecoded",integer(value,"totalFramesDecoded",1,0xffffffffL));
                }else{
                    if(!"vnc".equals(s.auth.grant.target().getProtocol()))throw FortressException.denied();
                    ack.put("sequence",integer(value,"sequence",1,Long.MAX_VALUE));
                }
                // Decode acknowledgements neither extend idle time nor enter user operation counts.
                s.runtime.dispatch(ack.toJSONString());return;
            }
            synchronized(s) {long second=System.nanoTime()/1_000_000_000L;if(second!=s.rateSecond){s.rateSecond=second;s.rate=0;}if(++s.rate>300)throw FortressException.denied();}
            validate(s);
            if("ping".equals(type)){s.channel.sendText("{\"type\":\"pong\"}");return;}
            if(s.runtime==null)throw FortressException.denied();
            JSONObject sanitized=new JSONObject();sanitized.put("type",type);
            switch(Objects.toString(type,"")) {
                case "mouse","wheel" -> {
                    for(String coordinate:List.of("x","y")){int v=value.getIntValue(coordinate);if(v<0 || v>8192)throw FortressException.denied();sanitized.put(coordinate,v);}
                    if("mouse".equals(type)) {
                        String action=value.getString("action");if(!Set.of("move","down","up").contains(Objects.toString(action,"")))throw FortressException.denied();
                        int button=value.getIntValue("button");if(button<0 || button>2)throw FortressException.denied();sanitized.put("action",action);sanitized.put("button",button);
                        if(value.containsKey("buttons"))sanitized.put("buttons",integer(value,"buttons",0,7));
                    }else for(String axis:List.of("deltaX","deltaY")){double d=value.getDoubleValue(axis);if(!Double.isFinite(d) || Math.abs(d)>10000)throw FortressException.denied();sanitized.put(axis,d);}
                }
                case "clipboard" -> {
                    boolean rdp="rdp".equals(s.auth.grant.target().getProtocol());
                    boolean allowed=rdp ? rdpProperties.isClipboardEnabled() && rdpProperties.isClipboardUploadEnabled()
                            : vncProperties.isClipboardEnabled() && vncProperties.isClipboardUploadEnabled();
                    int limit=rdp ? rdpProperties.getClipboardMaxChars() : vncProperties.getClipboardMaxChars();
                    if(!s.started || !allowed || !s.auth.grant.exchange().clipboardUpload()
                            || !(value.get("text") instanceof String text) || text.indexOf(0)>=0
                            || text.length()>Math.clamp(limit,1,60000)
                            || value.containsKey("paste") && !(value.get("paste") instanceof Boolean)) throw FortressException.denied();
                    sanitized.put("text",text);sanitized.put("paste",Boolean.TRUE.equals(value.get("paste")));
                }
                case "key" -> {
                    String action=value.getString("action"),code=value.getString("code"),key=value.getString("key");
                    if(!Set.of("down","up").contains(Objects.toString(action,"")) || code==null || !code.matches("[A-Za-z][A-Za-z0-9]{0,31}") || key==null || key.length()>32)throw FortressException.denied();
                    sanitized.put("action",action);sanitized.put("code",code);sanitized.put("key",key);sanitized.put("repeat",value.getBooleanValue("repeat"));
                }
                default -> throw FortressException.denied();
            }
            // Key content may contain passwords. Only aggregate counts are audited.
            s.inputCount.increment();s.lastInput=System.nanoTime();s.runtime.dispatch(sanitized.toJSONString());
        }catch(Exception ex){stop(s,true,"ACCESS_OR_INPUT_REJECTED");}
    }
    private static long integer(JSONObject object,String key,long min,long max){
        Object value=object.get(key);if(value==null||!(value instanceof Number||value instanceof String))throw FortressException.denied();
        long number=new java.math.BigDecimal(value.toString()).longValueExact();if(number<min||number>max)throw FortressException.denied();return number;
    }
    record DriveAccess(RdpExchange drive,Runnable recheck) { }
    DriveAccess drive(String id,Long user,String loginKey,String ip) {
        for(var s:active.values()) {
            if(!s.id.equals(id) || s.drive==null || !s.started || !s.auth.grant.userId().equals(user)
                    || !s.auth.loginKey.equals(loginKey) || !s.auth.clientIp.equals(ip)) continue;
            validate(s);
            s.lastInput=System.nanoTime();
            return new DriveAccess(s.drive,()->validate(s));
        }
        throw FortressException.denied();
    }
    void transportClosed(WebSocketSession socket) {
        var s=active.get(socket.getId());
        if(s!=null)stop(s,false,"CLIENT_CLOSED",false); // Do not write another close frame on an ended transport.
    }
    void disconnected(WebSocketSession socket){var s=active.get(socket.getId());if(s!=null)stop(s,false,"CLIENT_CLOSED");}
    public void terminate(String id,Long userId,boolean all) {
        audit.requireSession(id,userId,all);
        active.values().stream().filter(s->s.id.equals(id)).findFirst().ifPresent(s->stop(s,false,"OPERATOR_CLOSED"));
    }
    private void stop(Active s,boolean failed,String reason) {
        stop(s,failed,reason,true);
    }
    private void stop(Active s,boolean failed,String reason,boolean closeTransport) {
        s.auth.takePassword();
        synchronized(s) {
            if(failed){s.failed=true;s.reason=reason;}
            if(!s.closing.compareAndSet(false,true))return;
            s.reason=reason;
        }
        var runtime=s.runtime;if(runtime!=null)try{runtime.stop();}catch(Exception ignored){}
        try{if(closeTransport && s.socket.isOpen())s.socket.close(failed?CloseStatus.SERVER_ERROR:CloseStatus.NORMAL);}catch(Exception ignored){}
    }
    private void finish(Active s) {synchronized(s) {
        if(!s.terminated.get() || s.finalized)return;
        try {
            if(s.drive!=null)s.drive.close();
            if(s.audited){
                if(s.reserved)recordings.finish(s.id,s.failed || !s.started);
                audit.event(s.id,s.auth.grant.target().getProtocol(),"INPUT_COUNT="+s.inputCount.sum());
                audit.finish(s.id,s.failed,s.reason);
            }
            s.finalized=true;active.remove(s.socket.getId(),s);
        }catch(RuntimeException ex){s.failed=true;s.reason="FINALIZATION_FAILED";log.warn("Desktop finalization pending: sessionId={}",s.id);}
    }}
    @Scheduled(fixedDelay=2000) public void revalidate() {
        for(var s:active.values()) {
            if(s.terminated.get()){finish(s);continue;}
            if(s.closing.get())continue;
            if(!s.socket.isOpen()){stop(s,false,"CLIENT_CLOSED",false);continue;}
            try{validate(s);if(s.drive!=null)s.drive.checkQuota();long now=System.nanoTime();if(s.started && now-s.lastSummary>TimeUnit.SECONDS.toNanos(30)){audit.event(s.id,s.auth.grant.target().getProtocol(),"INPUT_COUNT="+s.inputCount.sum());s.lastSummary=now;}}
            catch(Exception ex){stop(s,true,"ACCESS_RECORDING_OR_TIMEOUT");}
        }
    }
    @PreDestroy public void shutdown() {
        for(var s:active.values())stop(s,true,"SERVER_STOPPED");
        workers.shutdown();try{if(!workers.awaitTermination(20,TimeUnit.SECONDS))workers.shutdownNow();}catch(InterruptedException ex){Thread.currentThread().interrupt();workers.shutdownNow();}
        for(var s:active.values())if(s.terminated.get())finish(s);
    }
}
