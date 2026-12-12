package com.panora.gate.web.fortress.ssh;

import com.panora.gate.fortress.service.FortressException;
import com.panora.gate.fortress.ssh.SshAccessService;
import com.panora.gate.fortress.ssh.SshModels.*;
import com.panora.gate.common.core.domain.model.LoginUser;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** Distinct from browser tickets and managed credentials; only hashes are stored. */
@Component
public class NativeSshTokens {
    public record Secret(String credential,int expiresInSeconds) {
        @Override public String toString() {return "NativeSshSecret[redacted]";}
    }
    static final class Pending {
        final Grant grant;
        final String loginKey,approvalId;
        final Instant expiresAt;
        final AtomicBoolean opened=new AtomicBoolean();
        Pending(Grant grant,String loginKey,String approvalId,Instant expiresAt) {
            this.grant=grant;this.loginKey=loginKey;this.approvalId=approvalId;this.expiresAt=expiresAt;
        }
        @Override public String toString() {return "NativeSshAdmission[redacted]";}
    }
    private final Map<String,Pending> pending=new HashMap<>();
    private final SshAccessService access;
    private final SshLoginSessions logins;
    private final Set<String> origins;
    private final Clock clock;
    @Autowired public NativeSshTokens(SshAccessService access,SshLoginSessions logins,SshTickets tickets) {
        this(access,logins,Set.of(tickets.allowedOrigins()),Clock.systemUTC());
    }
    NativeSshTokens(SshAccessService access,SshLoginSessions logins,Set<String> origins,Clock clock) {
        this.access=access;this.logins=logins;this.origins=Set.copyOf(origins);this.clock=clock;
    }
    public synchronized Secret issue(LoginUser login,ConnectRequest request,String origin) {
        if(origin==null || !origins.contains(origin))throw FortressException.denied();
        if(request.manualLogin()!=null || request.accountPassword()!=null)throw FortressException.invalid("输入密码仅支持网页连接");
        logins.require(login.getToken(),login.getUserId());
        var grant=request.approvalId()==null?access.authorize(login.getUserId(),request.endpointId(),request.ipId(),request.accountId())
                :access.authorizeForConnection(login.getUserId(),request.endpointId(),request.ipId(),request.accountId(),null,request.approvalId());
        access.checkApproval(grant,request.approvalId(),false);
        Instant now=clock.instant();pending.values().removeIf(value->!now.isBefore(value.expiresAt));
        if(pending.size()>=1024 || pending.values().stream().filter(p->p.grant.userId().equals(login.getUserId())).count()>=2)
            throw new FortressException(429,"原生 SSH 凭证请求过多，请稍后重试");
        byte[] bytes=new byte[32];new SecureRandom().nextBytes(bytes);
        String token="pgs_"+Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        pending.put(digest(token),new Pending(grant,login.getToken(),request.approvalId(),now.plusSeconds(60)));
        return new Secret(token,60);
    }
    synchronized Pending consume(String token) {
        if(token==null || !token.matches("pgs_[A-Za-z0-9_-]{43}"))throw FortressException.denied();
        var value=pending.remove(digest(token));
        require(value);access.checkApproval(value.grant,value.approvalId,false);return value;
    }
    SshTickets.Handshake open(Pending value,String peer,int columns,int rows) {
        if(!value.opened.compareAndSet(false,true))throw FortressException.denied();
        if(columns<2 || columns>500 || rows<2 || rows>200)throw FortressException.denied();
        require(value);access.checkApproval(value.grant,value.approvalId,false);
        var t=value.grant.target();
        var request=new ConnectRequest(t.getFortressEndpointId(),t.getFortressAssetIpId(),value.grant.accountId(),value.approvalId,columns,rows);
        return new SshTickets.Handshake(value.grant,value.loginKey,"native",peer,request,value.expiresAt);
    }
    private void require(Pending value) {
        if(value==null || !clock.instant().isBefore(value.expiresAt))throw FortressException.denied();
        logins.require(value.loginKey,value.grant.userId());access.revalidate(value.grant);
    }
    private static String digest(String token) {
        try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII)));}
        catch(NoSuchAlgorithmException ex) {throw new IllegalStateException(ex);}
    }
}
