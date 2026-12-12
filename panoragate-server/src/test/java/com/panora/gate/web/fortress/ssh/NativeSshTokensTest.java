package com.panora.gate.web.fortress.ssh;

import com.panora.gate.fortress.service.FortressException;
import com.panora.gate.fortress.ssh.SshAccessService;
import com.panora.gate.fortress.ssh.SshModels.*;
import com.panora.gate.fortress.vo.AuthorizedConnectionTarget;
import com.panora.gate.common.constant.CacheConstants;
import com.panora.gate.common.core.domain.entity.SysUser;
import com.panora.gate.common.core.domain.model.LoginUser;
import com.panora.gate.common.core.redis.RedisCache;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NativeSshTokensTest {
    SshAccessService access;
    RedisCache redis;
    NativeSshTokens tokens;
    SshTicketsTest.MutableClock clock;
    LoginUser login;
    Grant grant;
    ConnectRequest request=new ConnectRequest("endpoint","ip","account","approval",80,24);
    @BeforeEach void setup() {
        access=mock(SshAccessService.class);redis=mock(RedisCache.class);clock=new SshTicketsTest.MutableClock();
        tokens=new NativeSshTokens(access,new SshLoginSessions(redis,clock),Set.of("http://localhost:5173"),clock);
        var user=new SysUser();user.setUserId(2L);user.setUserName("test");user.setStatus("0");user.setDelFlag("0");
        login=new LoginUser(2L,1L,user,Set.of("fortress:target:list"));login.setToken("server-login-key");login.setExpireTime(clock.millis()+1800000);
        when(redis.getCacheObject(CacheConstants.LOGIN_TOKEN_KEY+login.getToken())).thenReturn(login);
        var target=new AuthorizedConnectionTarget();target.setFortressEndpointId("endpoint");target.setFortressAssetIpId("ip");
        grant=new Grant(2L,"account","managed",target,"SHA256:"+"B".repeat(43),1);
        when(access.authorizeForConnection(2L,"endpoint","ip","account",null,"approval")).thenReturn(grant);
    }
    NativeSshTokens.Secret issue() {return tokens.issue(login,request,"http://localhost:5173");}
    @Test void credentialIsSingleUseAndContainsNoPlatformOrTargetPassword() {
        var secret=issue();assertTrue(secret.credential().matches("pgs_[A-Za-z0-9_-]{43}"));assertEquals(60,secret.expiresInSeconds());
        assertFalse(secret.toString().contains(secret.credential()));assertFalse(secret.toString().contains(login.getToken()));
        var pending=tokens.consume(secret.credential());assertSame(grant,pending.grant);
        assertThrows(FortressException.class,()->tokens.consume(secret.credential()));
        assertThrows(FortressException.class,()->tokens.consume("Bearer forged-platform-token"));
    }
    @Test void exactExpirationIsEnforcedAtAuthenticationAndShellStart() {
        var first=issue();clock.now=clock.now.plusSeconds(60);
        assertThrows(FortressException.class,()->tokens.consume(first.credential()));
        var pending=tokens.consume(issue().credential());clock.now=clock.now.plusSeconds(60);
        assertThrows(FortressException.class,()->tokens.open(pending,"127.0.0.1",80,24));
        verify(access,never()).checkApproval(grant,"approval",true);
    }
    @Test void approvalIsRecheckedAtShellStartAndTokenCannotOpenTwice() {
        var pending=tokens.consume(issue().credential());verify(access,never()).checkApproval(grant,"approval",true);
        var auth=tokens.open(pending,"192.0.2.5",120,40);assertEquals("192.0.2.5",auth.clientIp);assertEquals(120,auth.columns);
        assertEquals(login.getToken(),auth.loginKey);verify(access,times(3)).checkApproval(grant,"approval",false);
        verify(access,never()).checkApproval(grant,"approval",true);
        assertThrows(FortressException.class,()->tokens.open(pending,"192.0.2.5",120,40));
    }
    @Test void logoutBetweenHttpAndAuthenticationRejectsCredential() {
        var secret=issue();when(redis.getCacheObject(CacheConstants.LOGIN_TOKEN_KEY+login.getToken())).thenReturn(null);
        assertThrows(FortressException.class,()->tokens.consume(secret.credential()));
    }
    @Test void revocationBetweenAuthenticationAndShellStartIsEnforced() {
        var pending=tokens.consume(issue().credential());doThrow(FortressException.denied()).when(access).revalidate(grant);
        assertThrows(FortressException.class,()->tokens.open(pending,"127.0.0.1",80,24));
        verify(access,never()).checkApproval(grant,"approval",true);
    }
    @Test void currentMenuPermissionAndTargetApprovalAreRechecked() {
        var secret=issue();login.setPermissions(Set.of());assertThrows(FortressException.class,()->tokens.consume(secret.credential()));
        login.setPermissions(Set.of("fortress:target:list"));doThrow(FortressException.denied()).when(access).checkApproval(grant,"approval",false);
        assertThrows(FortressException.class,this::issue);
    }
    @Test void originAndPendingLimitsAreEnforcedWithoutConsumingApproval() {
        assertThrows(FortressException.class,()->tokens.issue(login,request,null));
        assertThrows(FortressException.class,()->tokens.issue(login,request,"https://untrusted.example"));
        issue();issue();assertThrows(FortressException.class,this::issue);clock.now=clock.now.plusSeconds(60);assertNotNull(issue());
        verify(access,never()).checkApproval(grant,"approval",true);
    }
    @Test void invalidTerminalSizeCannotConsumeApprovalOrBeRetried() {
        var pending=tokens.consume(issue().credential());assertThrows(FortressException.class,()->tokens.open(pending,"127.0.0.1",Integer.MAX_VALUE,24));
        assertThrows(FortressException.class,()->tokens.open(pending,"127.0.0.1",80,24));verify(access,never()).checkApproval(grant,"approval",true);
    }
}
