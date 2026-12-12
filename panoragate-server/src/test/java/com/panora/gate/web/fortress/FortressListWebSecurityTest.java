package com.panora.gate.web.fortress;

import com.panora.gate.fortress.service.FortressListService;
import com.panora.gate.common.constant.CacheConstants;
import com.panora.gate.common.core.domain.entity.SysUser;
import com.panora.gate.common.core.domain.model.LoginUser;
import com.panora.gate.common.core.redis.RedisCache;
import com.panora.gate.framework.config.SecurityConfig;
import com.panora.gate.framework.config.properties.PermitAllUrlProperties;
import com.panora.gate.framework.security.filter.JwtAuthenticationTokenFilter;
import com.panora.gate.framework.security.handle.*;
import com.panora.gate.framework.web.service.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.*;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.context.request.*;
import org.springframework.web.cors.*;
import org.springframework.web.filter.CorsFilter;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers=FortressListController.class,properties={"token.header=Authorization","token.expireTime=30","token.secret=list-test-only-signing-key-over-32-bytes"})
@ContextConfiguration(classes=FortressListWebSecurityTest.Config.class)
@ActiveProfiles("list-web-test")
class FortressListWebSecurityTest {
    @Autowired WebApplicationContext context;
    @Autowired FilterChainProxy filters;
    @Autowired TokenService tokens;
    @MockitoBean RedisCache redis;
    @MockitoBean PermitAllUrlProperties permitAll;
    @MockitoBean FortressListService service;
    MockMvc mvc;
    @BeforeEach void setup(){SecurityContextHolder.clearContext();when(permitAll.getUrls()).thenReturn(List.of());mvc=MockMvcBuilders.webAppContextSetup(context).addFilters(filters).build();}
    @AfterEach void cleanup(){SecurityContextHolder.clearContext();}
    String token(String... permissions) {
        var user=new SysUser();user.setUserId(2L);user.setUserName("operator");user.setStatus("0");user.setDelFlag("0");
        var login=new LoginUser(2L,1L,user,Set.of(permissions));RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        String token;try{token=tokens.createToken(login);}finally{RequestContextHolder.resetRequestAttributes();}
        when(redis.getCacheObject(CacheConstants.LOGIN_TOKEN_KEY+login.getToken())).thenReturn(login);return "Bearer "+token;
    }
    FortressListService.Page empty(){return new FortressListService.Page(List.of(),0,1,20);}
    @Test void anonymousAndUsersWithoutPermissionCannotReadUnifiedLists()throws Exception {
        for(String path:List.of("sessions","approvals","commands")) {
            mvc.perform(get("/fortress/lists/"+path)).andExpect(status().isUnauthorized());
            mvc.perform(get("/fortress/lists/"+path).header("Authorization",token("system:user:list"))).andExpect(status().isForbidden());
        }
        verifyNoInteractions(service);
    }
    @Test void targetPermissionAllowsOnlyOwnSessionsAndCannotApprove()throws Exception {
        when(service.sessions(any(),eq(2L),anyMap())).thenReturn(empty());
        String auth=token("fortress:target:list");
        mvc.perform(get("/fortress/lists/sessions").header("Authorization",auth).param("userId","1").param("all","true"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"));
        verify(service).sessions(any(),eq(2L),eq(Map.of("ssh",false,"database",false,"desktop",false)));
        mvc.perform(get("/fortress/lists/approvals").header("Authorization",auth)).andExpect(status().isForbidden());
        when(service.approvals(any(),eq(2L),eq(false),anySet(),eq("mine"))).thenReturn(empty());
        mvc.perform(get("/fortress/lists/approvals").header("Authorization",auth).param("scope","mine").param("userId","1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
        verify(service).approvals(any(),eq(2L),eq(false),eq(Set.of("ssh","database","desktop")),eq("mine"));
        mvc.perform(get("/fortress/lists/approvals").header("Authorization",auth).param("scope","log")).andExpect(status().isForbidden());
    }
    @Test void protocolAuditDoesNotGrantAuditOfOtherProtocols()throws Exception {
        when(service.sessions(any(),eq(2L),anyMap())).thenReturn(empty());
        mvc.perform(get("/fortress/lists/sessions").header("Authorization",token("fortress:database:audit"))).andExpect(status().isOk());
        verify(service).sessions(any(),eq(2L),eq(Map.of("database",true)));
    }
    @Test void targetFilterIsAllowedOnlyForTheAuthenticatedApplicantsOwnOrders() throws Exception {
        var target=new FortressListService.ApprovalTarget("endpoint","ip");
        when(service.approvals(any(),eq(2L),eq(false),anySet(),eq("mine"),eq(target))).thenReturn(empty());
        String applicant=token("fortress:target:list");
        mvc.perform(get("/fortress/lists/approvals").header("Authorization",applicant)
                .param("scope","mine").param("endpointId","endpoint").param("ipId","ip").param("userId","1"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"));
        verify(service).approvals(any(),eq(2L),eq(false),eq(Set.of("ssh","database","desktop")),eq("mine"),eq(target));
        mvc.perform(get("/fortress/lists/approvals").header("Authorization",applicant)
                .param("scope","mine").param("endpointId","endpoint")).andExpect(status().isBadRequest());
        mvc.perform(get("/fortress/lists/approvals").header("Authorization",token("fortress:ssh:approve"))
                .param("endpointId","endpoint").param("ipId","ip")).andExpect(status().isForbidden());
    }
    @Test void protocolApprovalOnlyIncludesAuthorizedProtocolSource()throws Exception {
        when(service.approvals(any(),eq(2L),eq(false),anySet(),eq("pending"))).thenReturn(empty());
        mvc.perform(get("/fortress/lists/approvals").header("Authorization",token("fortress:desktop:approve")).param("pageNum","3").param("pageSize","50"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"));
        verify(service).approvals(argThat(q->q.pageNum()==3&&q.pageSize()==50),eq(2L),eq(false),eq(Set.of("desktop")),eq("pending"));
    }
    @Test void invalidPagingCannotReachRepository()throws Exception {
        mvc.perform(get("/fortress/lists/sessions").header("Authorization",token("fortress:target:list")).param("pageSize","1000")).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }
    @Configuration(proxyBeanMethods=false) @Profile("list-web-test") @EnableWebSecurity
    @Import({FortressListController.class,FortressExceptionHandler.class,SecurityConfig.class,PermissionService.class,JwtAuthenticationTokenFilter.class,AuthenticationEntryPointImpl.class,LogoutSuccessHandlerImpl.class,TokenService.class})
    static class Config {
        @Bean CorsFilter corsFilter(){var source=new UrlBasedCorsConfigurationSource();var config=new CorsConfiguration();config.addAllowedOrigin("http://localhost:5173");config.addAllowedMethod("*");config.addAllowedHeader("*");source.registerCorsConfiguration("/**",config);return new CorsFilter(source);}
    }
}
