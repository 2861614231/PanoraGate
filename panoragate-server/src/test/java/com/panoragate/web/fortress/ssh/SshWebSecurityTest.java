package com.panoragate.web.fortress.ssh;

import com.panoragate.fortress.service.FortressException;
import com.panoragate.fortress.service.HostTerminalService;
import com.panoragate.fortress.ssh.*;
import com.panoragate.web.fortress.FortressExceptionHandler;
import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.constant.CacheConstants;
import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.common.core.redis.RedisCache;
import com.ruoyi.framework.config.*;
import com.ruoyi.framework.config.properties.PermitAllUrlProperties;
import com.ruoyi.framework.security.filter.JwtAuthenticationTokenFilter;
import com.ruoyi.framework.security.handle.*;
import com.ruoyi.framework.web.service.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.*;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.context.request.*;
import org.springframework.web.cors.*;
import org.springframework.web.filter.CorsFilter;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers=SshController.class,properties={"token.header=Authorization","token.expireTime=30","token.secret=ssh-test-only-signing-key-over-32-bytes"})
@ContextConfiguration(classes=SshWebSecurityTest.Config.class)
@ActiveProfiles("ssh-web-test")
class SshWebSecurityTest {
    @Autowired WebApplicationContext context;
    @Autowired FilterChainProxy filters;
    @Autowired TokenService tokens;
    @MockitoBean RedisCache redis;
    @MockitoBean PermitAllUrlProperties permitAll;
    @MockitoBean SshAccessService access;
    @MockitoBean SshAuditService audit;
    @MockitoBean HostTerminalService terminal;
    @MockitoBean SshTickets tickets;
    @MockitoBean SshSessions sessions;
    @MockitoBean NativeSshGateway nativeGateway;
    @MockitoBean SshStorageMaintenance maintenance;
    MockMvc mvc;
    @BeforeEach void setup() {SecurityContextHolder.clearContext();when(permitAll.getUrls()).thenReturn(List.of());mvc=MockMvcBuilders.webAppContextSetup(context).addFilters(filters).build();}
    @AfterEach void cleanup() {SecurityContextHolder.clearContext();}
    String token(String... permissions) {
        var user=new SysUser();user.setUserId(2L);user.setUserName("operator");user.setStatus("0");user.setDelFlag("0");
        var login=new LoginUser(2L,1L,user,Set.of(permissions));RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        String token;try {token=tokens.createToken(login);}finally{RequestContextHolder.resetRequestAttributes();}
        when(redis.getCacheObject(CacheConstants.LOGIN_TOKEN_KEY+login.getToken())).thenReturn(login);return "Bearer "+token;
    }
    @Test void anonymousAndForgedIdentityHeadersCannotIssueTicket() throws Exception {
        mvc.perform(post("/fortress/ssh/tickets").header("user_id","1").contentType(MediaType.APPLICATION_JSON)
            .content("{\"endpointId\":\"e\",\"ipId\":\"i\",\"accountId\":\"a\",\"columns\":80,\"rows\":24}"))
            .andExpect(status().isUnauthorized());verifyNoInteractions(tickets);
    }
    @Test void ticketIdentityOriginAndNetworkPeerComeFromVerifiedRequest() throws Exception {
        when(tickets.issue(any(),any(),any(),any())).thenReturn(new SshTickets.Issued("test-ticket",30));
        mvc.perform(post("/fortress/ssh/tickets").header("Authorization",token("fortress:target:list")).header("Origin","http://localhost:5173")
            .header("user_id","1").header("X-Forwarded-For","192.0.2.5").contentType(MediaType.APPLICATION_JSON)
            .content("{\"userId\":1,\"endpointId\":\"e\",\"ipId\":\"i\",\"accountId\":\"a\",\"columns\":80,\"rows\":24}"))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"));
        verify(tickets).issue(argThat(login->login.getUserId().equals(2L)),any(),eq("http://localhost:5173"),eq("127.0.0.1"));
    }
    @Test void ordinaryOperatorCannotChangeTrustOrPolicyOrApproveOthers() throws Exception {
        String auth=token("fortress:target:list");
        mvc.perform(put("/fortress/ssh/endpoints/e/host-keys").header("Authorization",auth).contentType(MediaType.APPLICATION_JSON).content("{\"ipId\":\"i\",\"fingerprint\":\"SHA256:synthetic\"}"))
            .andExpect(status().isForbidden());
        mvc.perform(post("/fortress/ssh/approvals/a/decision").header("Authorization",auth).contentType(MediaType.APPLICATION_JSON).content("{\"approved\":true}"))
            .andExpect(status().isForbidden());verifyNoInteractions(access);
    }
    @Test void workspaceUsesVerifiedIdentityAndRequiresTargetPermission() throws Exception {
        String root="/fortress/ssh/workspace";
        mvc.perform(get(root+"/preferences")).andExpect(status().isUnauthorized());
        mvc.perform(get(root+"/snippets").header("Authorization",token("unrelated:menu"))).andExpect(status().isForbidden());
        verifyNoInteractions(terminal);
        String authorization=token("fortress:target:list");
        mvc.perform(put(root+"/preferences/theme").header("Authorization",authorization).header("user_id","1")
            .param("userId","1").contentType(MediaType.APPLICATION_JSON).content("{\"theme\":\"nord\"}"))
            .andExpect(status().isOk());
        verify(terminal).savePreference(eq(2L),eq("theme"),argThat(value->"nord".equals(value.path("theme").asString())));
        mvc.perform(get(root+"/recent").header("Authorization",authorization).param("userId","1")).andExpect(status().isOk());
        verify(terminal).recent(2L);
    }
    @Test void recordingsAndEventsAreScopedToCurrentUserAndSanitizeFailures() throws Exception {
        when(audit.events("other",2L,false,0)).thenThrow(FortressException.denied());
        mvc.perform(get("/fortress/ssh/sessions/other/events").header("Authorization",token("fortress:target:list")).param("userId","1"))
            .andExpect(status().isForbidden());verify(audit).events("other",2L,false,0);
        when(audit.commands("other",2L,false,0)).thenThrow(FortressException.denied());
        mvc.perform(get("/fortress/ssh/sessions/other/events").header("Authorization",token("fortress:target:list"))
                .param("userId","1").param("groupCommands","true"))
            .andExpect(status().isForbidden());verify(audit).commands("other",2L,false,0);
        when(audit.sessions(null)).thenReturn(List.of());
        mvc.perform(get("/fortress/ssh/sessions").header("Authorization",token("fortress:ssh:audit"))).andExpect(status().isOk());verify(audit).sessions(null);
    }
    @Test void ticketResponsesAreNotLoggedAndManagementMutationsSuppressBodies() {
        for(var method:SshController.class.getDeclaredMethods()) {
            if(!method.isAnnotationPresent(PostMapping.class) && !method.isAnnotationPresent(PutMapping.class) && !method.isAnnotationPresent(DeleteMapping.class)) continue;
            assertNotNull(method.getAnnotation(org.springframework.security.access.prepost.PreAuthorize.class));
            var log=method.getAnnotation(Log.class);
            if(method.getName().equals("ticket")) assertNull(log);
            else {assertNotNull(log,method.getName());assertFalse(log.isSaveRequestData());assertFalse(log.isSaveResponseData());}
        }
    }
    @Test void nativeCredentialsRequireAuthenticatedMenuPermissionAndNeverAcceptIdentityHeaders() throws Exception {
        String body="{\"endpointId\":\"e\",\"ipId\":\"i\",\"accountId\":\"a\",\"columns\":80,\"rows\":24}";
        mvc.perform(post("/fortress/ssh/native/credentials").header("user_id","1").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());
        mvc.perform(post("/fortress/ssh/native/credentials").header("Authorization",token("unrelated:menu")).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        verifyNoInteractions(nativeGateway);
        when(nativeGateway.issue(any(),any(),any())).thenReturn(new NativeSshGateway.Issued("one-use","panoragate","localhost",2222,"SHA256:synthetic",60));
        mvc.perform(post("/fortress/ssh/native/credentials").header("Authorization",token("fortress:target:list")).header("user_id","1").header("Origin","http://localhost:5173")
            .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"));
        verify(nativeGateway).issue(argThat(login->login.getUserId().equals(2L)),any(),eq("http://localhost:5173"));
        var method=NativeSshController.class.getDeclaredMethods()[0];assertNull(method.getAnnotation(Log.class));
        assertFalse(new NativeSshGateway.Issued("one-use","panoragate","localhost",2222,"SHA256:synthetic",60).toString().contains("one-use"));
    }
    @Test void storageCapacityAndRetentionPreviewRequireDedicatedPermission() throws Exception {
        mvc.perform(get("/fortress/ssh/storage")).andExpect(status().isUnauthorized());
        mvc.perform(get("/fortress/ssh/storage").header("Authorization",token("fortress:target:list","fortress:ssh:audit"))).andExpect(status().isForbidden());
        verifyNoInteractions(maintenance);
        when(maintenance.status()).thenReturn(new SshStorageMaintenance.Status(new LocalSessionRecorder.StorageStatus("NORMAL",100,10000,50000,1000,1,0),30,false,List.of("synthetic-id"),100));
        mvc.perform(get("/fortress/ssh/storage").header("Authorization",token("fortress:ssh:storage")))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
            .andExpect(jsonPath("$.data.storage.usedBytes").value(100)).andExpect(jsonPath("$.data.cleanupEnabled").value(false));
        verify(maintenance).status();
    }
    @Configuration(proxyBeanMethods=false) @Profile("ssh-web-test") @EnableWebSecurity
    @Import({SshController.class,NativeSshController.class,SshStorageController.class,HostTerminalController.class,FortressExceptionHandler.class,SecurityConfig.class,PermissionService.class,JwtAuthenticationTokenFilter.class,
        AuthenticationEntryPointImpl.class,LogoutSuccessHandlerImpl.class,TokenService.class})
    static class Config {
        @Bean CorsFilter corsFilter() {var source=new UrlBasedCorsConfigurationSource();var config=new CorsConfiguration();config.addAllowedOrigin("http://localhost:5173");config.addAllowedHeader("*");config.addAllowedMethod("*");source.registerCorsConfiguration("/**",config);return new CorsFilter(source);}
    }
}
