package com.panora.gate.web.fortress.ssh;

import com.panora.gate.fortress.account.ManualLogin;

import com.panora.gate.fortress.service.FortressException;
import com.panora.gate.fortress.ssh.SshAccessService;
import com.panora.gate.fortress.ssh.SshModels.*;
import com.panora.gate.common.core.domain.model.LoginUser;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.stereotype.Component;
import org.springframework.scheduling.annotation.Scheduled;

/** One-use WebSocket tickets, kept in memory as hashes and delivered via a subprotocol header. */
@Component
public class SshTickets {
    public record Issued(String ticket,int expiresInSeconds) { }
    static final class Handshake {
        final Grant grant;
        final String loginKey,origin,clientIp,approvalId;
        final int columns,rows;
        final boolean filesOnly;
        final Instant expiresAt;
        private String suppliedPassword;
        Handshake(Grant grant,String loginKey,String origin,String clientIp,ConnectRequest request,Instant expiresAt) {
            this.grant=grant; this.loginKey=loginKey; this.origin=origin; this.clientIp=clientIp; this.approvalId=request.approvalId();
            this.suppliedPassword=request.manualLogin()==null?request.accountPassword():request.manualLogin().password();
            this.filesOnly=Boolean.TRUE.equals(request.filesOnly()); this.columns=request.columns(); this.rows=request.rows(); this.expiresAt=expiresAt;
        }
        @Override public String toString() { return "SshHandshake[redacted]"; }
        synchronized String takePassword() { String password=suppliedPassword; suppliedPassword=null; return password; }
    }
    private final SshAccessService access;
    private final SshLoginSessions logins;
    private final Set<String> origins;
    private final Map<String,Handshake> tickets=new HashMap<>();
    private final Clock clock;
    @Autowired public SshTickets(SshAccessService access,SshLoginSessions logins,
            @Value("${panoragate.ssh.allowed-origins:http://localhost:5173,http://127.0.0.1:5173,http://localhost:8088,http://127.0.0.1:8088}") String origins) {
        this(access,logins,origins,Clock.systemUTC());
    }
    SshTickets(SshAccessService access,SshLoginSessions logins,String origins,Clock clock) {
        this.access=access; this.logins=logins; this.clock=clock;
        var result=new HashSet<String>();
        for(String item:origins.split(",")) {
            String value=item.trim(); java.net.URI uri=java.net.URI.create(value);
            if(uri.getScheme()==null || !Set.of("http","https").contains(uri.getScheme()) || uri.getHost()==null || uri.getUserInfo()!=null
                    || uri.getQuery()!=null || uri.getFragment()!=null || uri.getPath()!=null && !uri.getPath().isEmpty())
                throw new IllegalArgumentException("SSH allowed origins must be exact HTTP(S) origins");
            result.add(value);
        }
        if(result.isEmpty()) throw new IllegalArgumentException("SSH allowed origins required"); this.origins=Set.copyOf(result);
    }
    public String[] allowedOrigins() { return origins.toArray(String[]::new); }
    public synchronized Issued issue(LoginUser login,ConnectRequest request,String origin,String clientIp) {
        requireOrigin(origin); logins.require(login.getToken(),login.getUserId());
        if(request.columns()<2 || request.columns()>500 || request.rows()<2 || request.rows()>200) throw FortressException.invalid("终端尺寸无效");
        var manual=request.manualLogin();
        ManualLogin.validateRequest(manual,request.accountId(),request.accountPassword());
        var grant=request.approvalId()!=null?access.authorizeForConnection(login.getUserId(),request.endpointId(),request.ipId(),request.accountId(),manual==null?null:manual.username(),request.approvalId())
                :manual==null?access.authorize(login.getUserId(),request.endpointId(),request.ipId(),request.accountId())
                :access.authorizeLogin(login.getUserId(),request.endpointId(),request.ipId(),null,manual.username());
        access.checkApproval(grant,request.approvalId(),false);
        if(Boolean.TRUE.equals(request.filesOnly())) access.requireSftp(grant);
        Instant now=clock.instant(); expireTickets();
        if(tickets.size()>=1024 || tickets.values().stream().filter(t->t.grant.userId().equals(login.getUserId())).count()>=2)
            throw new FortressException(429,"连接请求过多，请稍后重试");
        byte[] bytes=new byte[32]; new SecureRandom().nextBytes(bytes); String token=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        tickets.put(digest(token),new Handshake(grant,login.getToken(),origin,clientIp,request,now.plusSeconds(30)));
        return new Issued(token,30);
    }
    @Scheduled(fixedDelay=5000) public synchronized void expireTickets() {
        Instant now=clock.instant();
        tickets.values().removeIf(value->!now.isBefore(value.expiresAt));
    }
    synchronized Handshake consume(String token,String origin,String clientIp) {
        requireOrigin(origin);
        if(token==null || !token.matches("[A-Za-z0-9_-]{43}")) throw FortressException.denied();
        Handshake issued=tickets.remove(digest(token));
        if(issued==null || !clock.instant().isBefore(issued.expiresAt) || !issued.origin.equals(origin) || !issued.clientIp.equals(clientIp)) throw FortressException.denied();
        logins.require(issued.loginKey,issued.grant.userId()); access.revalidate(issued.grant);
        access.checkApproval(issued.grant,issued.approvalId,false); return issued;
    }
    private void requireOrigin(String origin) { if(origin==null || !origins.contains(origin)) throw FortressException.denied(); }
    private static String digest(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII))); }
        catch(NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
}
