package com.panora.gate.web.fortress.desktop;

import com.panora.gate.fortress.service.FortressException;
import com.panora.gate.fortress.desktop.*;
import com.panora.gate.web.fortress.FortressExceptionHandler;
import com.panora.gate.common.annotation.Log;
import com.panora.gate.common.constant.CacheConstants;
import com.panora.gate.common.core.domain.entity.SysUser;
import com.panora.gate.common.core.domain.model.LoginUser;
import com.panora.gate.common.core.redis.RedisCache;
import com.panora.gate.framework.config.*;
import com.panora.gate.framework.config.properties.PermitAllUrlProperties;
import com.panora.gate.framework.security.filter.JwtAuthenticationTokenFilter;
import com.panora.gate.framework.security.handle.*;
import com.panora.gate.framework.web.service.*;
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

@WebMvcTest(controllers=DesktopController.class,properties={"token.header=Authorization","token.expireTime=30","token.secret=ssh-test-only-signing-key-over-32-bytes"})
@ContextConfiguration(classes=DesktopWebSecurityTest.Config.class)
@ActiveProfiles("desktop-web-test")
class DesktopWebSecurityTest {
    @Autowired WebApplicationContext context;
    @Autowired FilterChainProxy filters;
    @Autowired TokenService tokens;
    @MockitoBean RedisCache redis;
    @MockitoBean PermitAllUrlProperties permitAll;
    @MockitoBean DesktopAccessService access;
    @MockitoBean DesktopAuditService audit;
    @MockitoBean DesktopTickets tickets;
    @MockitoBean DesktopSessions sessions;
    @MockitoBean LocalDesktopRecordings recordings;
    MockMvc mvc;
    @BeforeEach void setup() {SecurityContextHolder.clearContext();when(permitAll.getUrls()).thenReturn(List.of());mvc=MockMvcBuilders.webAppContextSetup(context).addFilters(filters).build();}
    @AfterEach void cleanup() {SecurityContextHolder.clearContext();}
    String token(String... permissions) {
        var user=new SysUser();user.setUserId(2L);user.setUserName("operator");user.setStatus("0");user.setDelFlag("0");
        var login=new LoginUser(2L,1L,user,Set.of(permissions));RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        String token;try {token=tokens.createToken(login);}finally{RequestContextHolder.resetRequestAttributes();}
        when(redis.getCacheObject(CacheConstants.LOGIN_TOKEN_KEY+login.getToken())).thenReturn(login);return "Bearer "+token;
    }
    @Test void driveHttpBindsLoginKeyAndPeerAndTransfersBytes(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        String path="/fortress/desktop/sessions/desktop-id/files";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).header("Authorization",token("other:menu"))).andExpect(status().isForbidden());
        String auth=token("fortress:target:list");
        mvc.perform(put("/fortress/desktop/roles/3/grants/4/exchange").header("Authorization",auth)
                .contentType(MediaType.APPLICATION_JSON).content("{\"clipboardUpload\":true,\"clipboardDownload\":false,\"rdpDrive\":true}"))
            .andExpect(status().isForbidden());
        verifyNoInteractions(access,sessions);
        var p=new com.panora.gate.fortress.protocol.rdp.RdpProperties();
        p.setFileTransferDirectory(dir.toString());p.setFileTransferUploadEnabled(true);p.setFileTransferDownloadEnabled(true);
        try(var drive=new RdpExchange("desktop-id",p,audit)) {
            when(sessions.drive(eq("desktop-id"),eq(2L),anyString(),eq("127.0.0.1"))).thenReturn(new DesktopSessions.DriveAccess(drive,()->{}));
            when(audit.attempt(anyString(),anyString(),anyString())).thenReturn(1L);
            byte[] data={-1,0,2,3};
            mvc.perform(put(path+"/upload").header("Authorization",auth).header("X-File-Name","%E6%B5%8B%E8%AF%95.txt")
                    .header("X-File-Size",data.length).header("X-Forwarded-For","192.0.2.1").contentType(MediaType.APPLICATION_OCTET_STREAM).content(data))
                .andExpect(status().isOk());
            mvc.perform(get(path).header("Authorization",auth)).andExpect(status().isOk()).andExpect(jsonPath("$.data[0].name").value("测试.txt"));
            mvc.perform(post(path+"/download").header("Authorization",auth).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"测试.txt\"}"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store")).andExpect(content().bytes(data));
            verify(sessions,times(3)).drive(eq("desktop-id"),eq(2L),anyString(),eq("127.0.0.1"));
        }
    }
    @Test void anonymousAndUnrelatedMenuCannotIssueDesktopTicket() throws Exception {
        String body="{\"endpointId\":\"e\",\"ipId\":\"i\",\"accountId\":\"a\",\"width\":1280,\"height\":720}";
        mvc.perform(post("/fortress/desktop/tickets").header("user_id","1").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());
        mvc.perform(post("/fortress/desktop/tickets").header("Authorization",token("other:menu")).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        verifyNoInteractions(tickets,access);
    }
    @Test void ticketUsesVerifiedIdentityOriginAndSocketPeerAndDisablesCaching() throws Exception {
        var target=new com.panora.gate.fortress.vo.AuthorizedConnectionTarget();target.setProtocol("rdp");
        when(access.authorizeLogin(2L,"e","i","a",null)).thenReturn(new DesktopModels.Grant(2L,"a","operator",target,"version",0));
        when(tickets.issue(any(),any(),any(),any())).thenReturn(new DesktopTickets.Issued("synthetic",30));
        mvc.perform(post("/fortress/desktop/tickets").header("Authorization",token("fortress:target:list")).header("Origin","http://localhost:5173").header("user_id","1").header("X-Forwarded-For","192.0.2.5")
            .contentType(MediaType.APPLICATION_JSON).content("{\"userId\":1,\"endpointId\":\"e\",\"ipId\":\"i\",\"accountId\":\"a\",\"width\":1280,\"height\":720}"))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"));
        verify(sessions).requireRuntime("rdp");
        verify(tickets).issue(argThat(login->login.getUserId().equals(2L)),any(),eq("http://localhost:5173"),eq("127.0.0.1"));
    }
    @Test void operatorCannotEditPolicyOrApproveOwnAccessThroughReviewerApi() throws Exception {
        String auth=token("fortress:target:list");
        mvc.perform(put("/fortress/desktop/endpoints/e/policy").header("Authorization",auth).contentType(MediaType.APPLICATION_JSON)
            .content("{\"zoneId\":\"Asia/Shanghai\",\"weekdays\":\"1,2,3,4,5\",\"timeStart\":\"09:00\",\"timeEnd\":\"18:00\",\"approvalRequired\":false}")).andExpect(status().isForbidden());
        mvc.perform(post("/fortress/desktop/approvals/a/decision").header("Authorization",auth).contentType(MediaType.APPLICATION_JSON).content("{\"approved\":true}")).andExpect(status().isForbidden());
        verifyNoInteractions(access);
    }
    @Test void recordingAndEventsUseCurrentUserAndNeverTrustUserIdQuery() throws Exception {
        when(audit.requireSession("foreign",2L,false)).thenThrow(FortressException.denied());
        when(audit.events("foreign",2L,false,0)).thenThrow(FortressException.denied());
        String auth=token("fortress:target:list");
        mvc.perform(get("/fortress/desktop/sessions/foreign/recording").param("userId","1").header("Authorization",auth)).andExpect(status().isForbidden());
        mvc.perform(get("/fortress/desktop/sessions/foreign/events").param("userId","1").header("Authorization",auth)).andExpect(status().isForbidden());
        verifyNoInteractions(recordings);
    }
    @Test void rangeDownloadIsProtectedBoundedAndNotCached() throws Exception {
        var session=new DesktopModels.Session();session.setProtocol("vnc");session.setRecordingState("READY");
        when(audit.requireSession("owned",2L,false)).thenReturn(session);
        java.nio.file.Path file=java.nio.file.Files.createTempFile(java.nio.file.Path.of("target"),"desktop-http-",".mp4");
        try {
            java.nio.file.Files.write(file,new byte[]{1,2,3,4});
            when(recordings.openRead("owned","vnc")).thenAnswer(call->java.nio.channels.FileChannel.open(file,java.nio.file.StandardOpenOption.READ));
            mvc.perform(get("/fortress/desktop/sessions/owned/recording").header("Authorization",token("fortress:target:list")).header("Range","bytes=1-2"))
                .andExpect(status().isPartialContent()).andExpect(header().string("Content-Range","bytes 1-2/4"))
                .andExpect(header().string("Cache-Control","no-store")).andExpect(content().bytes(new byte[]{2,3}));
            mvc.perform(get("/fortress/desktop/sessions/owned/recording").header("Authorization",token("fortress:target:list")).header("Range","bytes=999-" )).andExpect(status().isRequestedRangeNotSatisfiable());
        } finally {java.nio.file.Files.deleteIfExists(file);}
    }
    @Configuration(proxyBeanMethods=false) @Profile("desktop-web-test") @EnableWebSecurity
    @Import({DesktopController.class,FortressExceptionHandler.class,SecurityConfig.class,PermissionService.class,JwtAuthenticationTokenFilter.class,
        AuthenticationEntryPointImpl.class,LogoutSuccessHandlerImpl.class,TokenService.class})
    static class Config {
        @Bean CorsFilter corsFilter() {var source=new UrlBasedCorsConfigurationSource();var config=new CorsConfiguration();config.addAllowedOrigin("http://localhost:5173");config.addAllowedHeader("*");config.addAllowedMethod("*");source.registerCorsConfiguration("/**",config);return new CorsFilter(source);}
    }
}
