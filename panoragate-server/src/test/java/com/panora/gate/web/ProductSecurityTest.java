package com.panora.gate.web;

import com.panora.gate.common.core.domain.entity.SysUser;
import com.panora.gate.common.core.domain.model.LoginUser;
import com.panora.gate.common.core.redis.RedisCache;
import com.panora.gate.common.constant.CacheConstants;
import com.panora.gate.framework.config.SecurityConfig;
import com.panora.gate.framework.config.properties.PermitAllUrlProperties;
import com.panora.gate.framework.security.filter.JwtAuthenticationTokenFilter;
import com.panora.gate.framework.security.handle.AuthenticationEntryPointImpl;
import com.panora.gate.framework.security.handle.LogoutSuccessHandlerImpl;
import com.panora.gate.framework.web.service.TokenService;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.security.core.context.SecurityContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = ProductController.class, properties = {
    "token.header=Authorization", "token.expireTime=30", "ruoyi.version=1.2.3-rc.4",
    "token.secret=test-only-signing-secret-longer-than-32-bytes"
})
@ContextConfiguration(classes = ProductSecurityTest.SecurityTestConfiguration.class)
@ActiveProfiles("product-web-test")
class ProductSecurityTest {
    MockMvc mvc;
    @Autowired WebApplicationContext context;
    @Autowired FilterChainProxy securityFilters;
    @Autowired TokenService tokens;
    @MockitoBean RedisCache redis;
    @MockitoBean PermitAllUrlProperties permitAll;
    @BeforeEach void prepare() {
        SecurityContextHolder.clearContext();
        when(permitAll.getUrls()).thenReturn(List.of());
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(securityFilters).build();
    }
    @AfterEach void clearSecurityContext() { SecurityContextHolder.clearContext(); }
    @Test void anonymousAccessIsUnauthorized() throws Exception {
        mvc.perform(get("/panoragate/info")).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(401));
    }
    @Test void forgedGatewayIdentityHeadersDoNotAuthenticate() throws Exception {
        mvc.perform(get("/panoragate/info").header("user_id", "1").header("username", "admin").header("user_key", "forged"))
            .andExpect(status().isUnauthorized());
    }
    @Test void verifiedLoginCanReadProductInformation() throws Exception {
        SysUser user = new SysUser(); user.setUserId(1L); user.setUserName("admin"); user.setStatus("0");
        LoginUser login = new LoginUser(1L, 1L, user, Set.of("*:*:*"));
        String token;
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        try { token = tokens.createToken(login); }
        finally { RequestContextHolder.resetRequestAttributes(); }
        when(redis.getCacheObject(CacheConstants.LOGIN_TOKEN_KEY + login.getToken())).thenReturn(login);
        mvc.perform(get("/panoragate/info").header("Authorization", "Bearer " + token))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.name").value("PanoraGate"))
            .andExpect(jsonPath("$.data.version").value("1.2.3-rc.4"));
        mvc.perform(get("/panoragate/info").header("Authorization", "Bearer " + token + "tampered"))
            .andExpect(status().isUnauthorized());
    }
    @Test void malformedTokenIsUnauthorized() throws Exception {
        mvc.perform(get("/panoragate/info").header("Authorization", "Bearer forged-token"))
            .andExpect(status().isUnauthorized());
        verifyNoInteractions(redis);
    }
    @Configuration(proxyBeanMethods = false)
    @Profile("product-web-test")
    @EnableWebSecurity
    @Import({ProductController.class, SecurityConfig.class, JwtAuthenticationTokenFilter.class,
        AuthenticationEntryPointImpl.class, LogoutSuccessHandlerImpl.class, TokenService.class})
    static class SecurityTestConfiguration {
        @Bean CorsFilter corsFilter() {
            UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
            source.registerCorsConfiguration("/**", new CorsConfiguration()); return new CorsFilter(source);
        }
    }
}
