package com.panora.gate.web.fortress.ssh;

import com.panora.gate.fortress.service.FortressException;
import com.panora.gate.fortress.account.ManualLogin;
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
import org.springframework.http.server.*;
import org.springframework.mock.web.*;
import org.springframework.web.socket.WebSocketHandler;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SshTicketsTest {
    SshAccessService access;
    RedisCache redis;
    SshLoginSessions logins;
    SshTickets tickets;
    MutableClock clock;
    LoginUser login;
    Grant grant;
    final String origin="http://localhost:5173";
    final ConnectRequest request=new ConnectRequest("endpoint","ip","account",null,80,24);
    @BeforeEach void setup() {
        clock=new MutableClock(); redis=mock(RedisCache.class); access=mock(SshAccessService.class);
        logins=new SshLoginSessions(redis,clock); tickets=new SshTickets(access,logins,origin,clock);
        var user=new SysUser(); user.setUserId(2L); user.setUserName("synthetic"); user.setStatus("0"); user.setDelFlag("0");
        login=new LoginUser(2L,1L,user,Set.of("fortress:target:list"));login.setToken("server-only-login-key");login.setExpireTime(clock.millis()+1800000);
        when(redis.getCacheObject(CacheConstants.LOGIN_TOKEN_KEY+login.getToken())).thenReturn(login);
        var target=new AuthorizedConnectionTarget(); target.setFortressEndpointId("endpoint");target.setFortressAssetIpId("ip");
        grant=new Grant(2L,"account","synthetic",target,"SHA256:"+"B".repeat(43),1);
        when(access.authorize(2L,"endpoint","ip","account")).thenReturn(grant);
    }
    @Test void ticketsAreSingleUseBoundToOriginAndClientAndExpire() {
        var first=tickets.issue(login,request,origin,"127.0.0.1"); assertEquals(43,first.ticket().length());
        assertSame(grant,tickets.consume(first.ticket(),origin,"127.0.0.1").grant);
        assertThrows(FortressException.class,()->tickets.consume(first.ticket(),origin,"127.0.0.1"));
        var second=tickets.issue(login,request,origin,"127.0.0.1"); clock.now=clock.now.plusSeconds(30);
        assertThrows(FortressException.class,()->tickets.consume(second.ticket(),origin,"127.0.0.1"));
        var third=tickets.issue(login,request,origin,"127.0.0.1");
        assertThrows(FortressException.class,()->tickets.consume(third.ticket(),origin,"192.0.2.1"));
    }
    @Test void logoutAndPermissionRevocationInvalidateAlreadyIssuedTickets() {
        var ticket=tickets.issue(login,request,origin,"127.0.0.1");
        when(redis.getCacheObject(CacheConstants.LOGIN_TOKEN_KEY+login.getToken())).thenReturn(null);
        assertThrows(FortressException.class,()->tickets.consume(ticket.ticket(),origin,"127.0.0.1"));
        when(redis.getCacheObject(CacheConstants.LOGIN_TOKEN_KEY+login.getToken())).thenReturn(login);
        var revoked=tickets.issue(login,request,origin,"127.0.0.1");login.setPermissions(Set.of());
        assertThrows(FortressException.class,()->tickets.consume(revoked.ticket(),origin,"127.0.0.1"));
        assertThrows(FortressException.class,()->logins.require(login.getToken(),3L));
    }
    @Test void manualPasswordIsReadFromJsonAndHandedOffOnlyOnce() {
        var json=tools.jackson.databind.json.JsonMapper.builder().build();
        var manualRequest=json.readValue("""
                {"endpointId":"endpoint","ipId":"ip","columns":80,"rows":24,
                 "manualLogin":{"username":"operator","password":"test-password"}}
                """,ConnectRequest.class);
        var manualGrant=new Grant(2L,ManualLogin.ACCOUNT_ID,"operator",grant.target(),grant.fingerprint(),1);
        when(access.authorizeLogin(2L,"endpoint","ip",null,"operator")).thenReturn(manualGrant);
        var issued=tickets.issue(login,manualRequest,origin,"127.0.0.1");
        assertFalse(json.writeValueAsString(manualRequest).contains("test-password"));
        assertFalse(json.writeValueAsString(issued).contains("test-password"));
        var handshake=tickets.consume(issued.ticket(),origin,"127.0.0.1");
        assertSame(manualGrant,handshake.grant);
        assertEquals("test-password",handshake.takePassword());
        assertNull(handshake.takePassword());
        var mixedRequest=new ConnectRequest("endpoint","ip","account",null,80,24,manualRequest.manualLogin());
        assertThrows(FortressException.class,()->tickets.issue(login,mixedRequest,origin,"127.0.0.1"));
    }
    @Test void databaseGrantIsRecheckedAndNoCredentialIsIssuedByTicketService() {
        var ticket=tickets.issue(login,request,origin,"127.0.0.1");
        doThrow(FortressException.denied()).when(access).revalidate(grant);
        assertThrows(FortressException.class,()->tickets.consume(ticket.ticket(),origin,"127.0.0.1"));
        assertThrows(FortressException.class,()->tickets.issue(login,request,"https://untrusted.example","127.0.0.1"));
        assertFalse(tickets.issue(login,request,origin,"127.0.0.1").toString().contains(login.getToken()));
    }
    @Test void handshakeAcceptsOnlyHeaderTicketAndNeverJwtOrQueryParameters() {
        var issued=tickets.issue(login,request,origin,"127.0.0.1"); var interceptor=new SshWebSocketConfiguration.TicketHandshake(tickets);
        var http=new MockHttpServletRequest("GET","/fortress/ssh/ws");http.setRemoteAddr("127.0.0.1");http.addHeader("Origin",origin);
        http.addHeader("Sec-WebSocket-Protocol","panoragate, ticket."+issued.ticket());
        var attrs=new HashMap<String,Object>();
        assertTrue(interceptor.beforeHandshake(new ServletServerHttpRequest(http),new ServletServerHttpResponse(new MockHttpServletResponse()),mock(WebSocketHandler.class),attrs));
        assertTrue(attrs.get("sshHandshake") instanceof SshTickets.Handshake);
        assertFalse(interceptor.beforeHandshake(new ServletServerHttpRequest(http),new ServletServerHttpResponse(new MockHttpServletResponse()),mock(WebSocketHandler.class),new HashMap<>()));
        var query=new MockHttpServletRequest("GET","/fortress/ssh/ws");query.setQueryString("token=forged");query.addHeader("Authorization","Bearer forged");
        assertFalse(interceptor.beforeHandshake(new ServletServerHttpRequest(query),new ServletServerHttpResponse(new MockHttpServletResponse()),mock(WebSocketHandler.class),new HashMap<>()));
    }
    @Test void boundedTicketsRejectFloodAndLiveLoginHonorsExactExpiration() {
        tickets.issue(login,request,origin,"127.0.0.1");tickets.issue(login,request,origin,"127.0.0.1");
        assertThrows(FortressException.class,()->tickets.issue(login,request,origin,"127.0.0.1"));
        clock.now=clock.now.plusSeconds(30);tickets.issue(login,request,origin,"127.0.0.1");
        login.setExpireTime(clock.millis());assertThrows(FortressException.class,()->logins.require(login.getToken(),2L));
        assertThrows(IllegalArgumentException.class,()->new SshTickets(access,logins,"*",clock));
        assertThrows(FortressException.class,()->tickets.issue(login,request,null,"127.0.0.1"));
    }
    static class MutableClock extends Clock {
        Instant now=Instant.parse("2026-11-12T08:00:00Z");
        @Override public ZoneId getZone() {return ZoneOffset.UTC;}
        @Override public Clock withZone(ZoneId zone) {return this;}
        @Override public Instant instant() {return now;}
    }
}
