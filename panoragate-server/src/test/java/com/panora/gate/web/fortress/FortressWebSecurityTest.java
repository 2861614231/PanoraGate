package com.panora.gate.web.fortress;

import com.panora.gate.fortress.account.*;
import com.panora.gate.fortress.model.FortressRequests.AccountWrite;
import com.panora.gate.fortress.model.FortressRequests.AssetCreate;
import com.panora.gate.fortress.model.FortressRequests.InitialEndpoint;
import com.panora.gate.fortress.service.*;
import com.panora.gate.common.annotation.Log;
import com.panora.gate.common.core.domain.entity.SysUser;
import com.panora.gate.common.core.domain.model.LoginUser;
import com.panora.gate.common.core.redis.RedisCache;
import com.panora.gate.common.constant.CacheConstants;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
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

@WebMvcTest(controllers=FortressController.class,properties={
    "token.header=Authorization","token.expireTime=30","token.secret=fortress-test-only-signing-key-over-32-bytes"
})
@ContextConfiguration(classes=FortressWebSecurityTest.Config.class)
@ActiveProfiles("fortress-web-test")
class FortressWebSecurityTest {
    @Autowired WebApplicationContext context;
    @Autowired FilterChainProxy filters;
    @Autowired TokenService tokens;
    @MockitoBean RedisCache redis;
    @MockitoBean PermitAllUrlProperties permitAll;
    @MockitoBean FortressAssetService assets;
    @MockitoBean FortressAccountService accounts;
    @MockitoBean FortressAccessService access;
    @MockitoBean com.panora.gate.fortress.ssh.SshAccessService ssh;
    @MockitoBean AccountParamSchemaRegistry schemas;
    MockMvc mvc;
    @BeforeEach void setup() {
        SecurityContextHolder.clearContext(); when(permitAll.getUrls()).thenReturn(List.of());
        mvc=MockMvcBuilders.webAppContextSetup(context).addFilters(filters).build();
    }
    @AfterEach void cleanup() { SecurityContextHolder.clearContext(); }
    String token(String... permissions) {
        var user=new SysUser(); user.setUserId(2L); user.setUserName("operator"); user.setStatus("0");
        var login=new LoginUser(2L,1L,user,Set.of(permissions));
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        String token;
        try { token=tokens.createToken(login); } finally { RequestContextHolder.resetRequestAttributes(); }
        when(redis.getCacheObject(CacheConstants.LOGIN_TOKEN_KEY+login.getToken())).thenReturn(login);
        return "Bearer "+token;
    }
    @Test void anonymousAndForgedIdentityHeadersDoNotAuthorize() throws Exception {
        mvc.perform(get("/fortress/assets").header("user_id","1").header("username","admin"))
            .andExpect(status().isUnauthorized()); verifyNoInteractions(assets);
    }
    @Test void menuPermissionRequiredForReadsAndWrites() throws Exception {
        String authorization=token("fortress:target:list");
        mvc.perform(get("/fortress/assets").header("Authorization",authorization)).andExpect(status().isForbidden());
        mvc.perform(post("/fortress/roles/1/grants").header("Authorization",authorization).contentType(MediaType.APPLICATION_JSON)
            .content("{\"endpointId\":\"e\",\"assetIpId\":\"i\",\"accountIds\":[\"a\"]}"))
            .andExpect(status().isForbidden()); verifyNoInteractions(assets,access);
    }
    @Test void currentUserComesFromVerifiedToken() throws Exception {
        when(access.listAuthorizedEndpoints(2L)).thenReturn(List.of());
        mvc.perform(get("/fortress/my/targets").header("Authorization",token("fortress:target:list")).header("user_id","1").param("userId","1"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data").isArray());
        verify(access).listAuthorizedEndpoints(2L); verify(access,never()).listAuthorizedEndpoints(1L);
    }
    @Test void accountDirectoryUsesAccountReadPermissionAndServerPaging() throws Exception {
        String targetOnly=token("fortress:target:list");
        for (String path : List.of("/fortress/account-assets","/fortress/assets/host/accounts","/fortress/host-groups"))
            mvc.perform(get(path).header("Authorization",targetOnly)).andExpect(status().isForbidden());
        verifyNoInteractions(assets,accounts);
        String accountReader=token("fortress:account:list");
        when(assets.accountAssets("192.0.2","group",null,2,30)).thenReturn(new FortressAssetService.AccountAssetPage(List.of(),31,27,4));
        mvc.perform(get("/fortress/account-assets").param("keyword","192.0.2").param("group","group").param("pageNum","2").header("Authorization",accountReader))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(31)).andExpect(jsonPath("$.data.enabledCount").value(27));
        when(assets.accountAssets("","",false,1,10)).thenReturn(new FortressAssetService.AccountAssetPage(List.of(),4,27,4));
        mvc.perform(get("/fortress/account-assets").param("enabled","false").param("pageSize","10").header("Authorization",accountReader))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(4)).andExpect(jsonPath("$.data.disabledCount").value(4));
        mvc.perform(get("/fortress/host-groups").header("Authorization",accountReader)).andExpect(status().isOk());
        mvc.perform(get("/fortress/assets/host/accounts").header("Authorization",accountReader)).andExpect(status().isOk());
        verify(accounts).listForAsset("host");
    }
    @Test void approvalModeUsesVerifiedUserAndResolvedIp() throws Exception {
        var target=new com.panora.gate.fortress.vo.AuthorizedConnectionTarget();
        target.setProtocol("ssh");target.setFortressEndpointId("endpoint");target.setFortressAssetIpId("ip");
        when(access.resolve(2L,"endpoint","ip")).thenReturn(target);
        when(ssh.loginApprovalRequired(2L,"endpoint","ip")).thenReturn(true,false);
        var authorization=token("fortress:target:list");
        var query=get("/fortress/my/login-approval-required").param("endpointId","endpoint").param("ipId","ip").param("userId","1");
        mvc.perform(query.header("Authorization",authorization)).andExpect(status().isOk()).andExpect(jsonPath("$.data").value(true));
        mvc.perform(query).andExpect(status().isOk()).andExpect(jsonPath("$.data").value(false));
        verify(ssh,times(2)).loginApprovalRequired(2L,"endpoint","ip");
    }
    @Test void createHostAcceptsProtocolsAndPortsFromTheHostForm() throws Exception {
        mvc.perform(post("/fortress/assets").header("Authorization", token("fortress:asset:edit"))
                .contentType(MediaType.APPLICATION_JSON).content("""
                    {"assetName":"test-host","systemType":"linux","address":"192.0.2.10",
                     "assetGroupId":"group-1","enabled":true,"remark":"",
                     "endpoints":[{"protocol":"ssh","port":22},{"protocol":"rdp","port":3389}]}
                    """))
                .andExpect(status().isOk());
        verify(assets).create(new AssetCreate("test-host", "linux", "192.0.2.10", null, null, "", "group-1",
                List.of(new InitialEndpoint("ssh", 22), new InitialEndpoint("rdp", 3389)), true), "operator");
    }
    @Test void createHostStillAcceptsSingleProtocolAtTheTopLevel() throws Exception {
        mvc.perform(post("/fortress/assets").header("Authorization", token("fortress:asset:edit"))
                .contentType(MediaType.APPLICATION_JSON).content("""
                    {"assetName":"test-host","address":"192.0.2.10","protocol":"ssh","port":22}
                    """))
                .andExpect(status().isOk());
        verify(assets).create(new AssetCreate("test-host", null, "192.0.2.10", "ssh", 22, null), "operator");
    }
    @Test void ruleEditorsCanSearchReviewersWithoutRoleOrPlatformUserAdministration() throws Exception {
        when(access.candidates("reviewer")).thenReturn(List.of());
        mvc.perform(get("/fortress/role-user-candidates").param("keyword","reviewer")
                .header("Authorization",token("fortress:rule:edit")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data").isArray());
        verify(access).candidates("reviewer");
        mvc.perform(post("/fortress/roles/1/members/2").header("Authorization",token("fortress:rule:edit")))
            .andExpect(status().isForbidden());
        verify(access,never()).addMember(anyLong(),anyLong());
    }
    @Test void reviewerSearchRequiresAnEditorPermission() throws Exception {
        mvc.perform(get("/fortress/role-user-candidates").header("Authorization",token("fortress:rule:list")))
            .andExpect(status().isForbidden());
        mvc.perform(get("/fortress/role-user-candidates")).andExpect(status().isUnauthorized());
        verifyNoInteractions(access);
    }
    @Test void ruleAuditorPickerReadsOnlyWithRuleEditPermission() throws Exception {
        String ruleReader=token("fortress:rule:list");
        for(String path:List.of("/fortress/rule-auditor-candidates","/fortress/rule-auditors?ids=2,3"))
            mvc.perform(get(path).header("Authorization",ruleReader)).andExpect(status().isForbidden());
        verifyNoInteractions(access);
        String editor=token("fortress:rule:edit");
        when(access.auditorCandidates("operator",2,20)).thenReturn(new FortressAccessService.MemberPage(List.of(),51));
        when(access.auditorsById(List.of(2L,3L))).thenReturn(List.of());
        mvc.perform(get("/fortress/rule-auditor-candidates").param("keyword","operator").param("pageNum","2").header("Authorization",editor))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(51));
        mvc.perform(get("/fortress/rule-auditors").param("ids","2,3").header("Authorization",editor))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data").isArray());
        verify(access).auditorsById(List.of(2L,3L));
    }
    @Test void roleEditorsRetainUserCandidateAccess() throws Exception {
        when(access.candidates(null)).thenReturn(List.of());
        mvc.perform(get("/fortress/role-user-candidates").header("Authorization",token("fortress:role:edit")))
            .andExpect(status().isOk());
        verify(access).candidates(null);
    }
    @Test void validationErrorsDoNotEchoCredentialRequest() throws Exception {
        mvc.perform(post("/fortress/accounts").header("Authorization",token("fortress:account:edit")).contentType(MediaType.APPLICATION_JSON)
            .content("{\"endpointId\":\"endpoint\",\"account\":\"\",\"password\":\"synthetic-sensitive-value\"}"))
            .andExpect(status().isBadRequest()).andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("synthetic-sensitive-value"))));
        verifyNoInteractions(accounts);
    }
    @Test void credentialInputPreservesExactCharacters() throws Exception {
        mvc.perform(post("/fortress/accounts").header("Authorization",token("fortress:account:edit")).contentType(MediaType.APPLICATION_JSON)
            .content("{\"endpointId\":\"e\",\"account\":\"root\",\"password\":\"  <test> & secret  \"}"))
            .andExpect(status().isOk());
        verify(accounts).create(argThat(r -> "  <test> & secret  ".equals(r.password())));
    }
    @Test void sqlFailureIsSanitizedAndUsesRealHttpConflict() throws Exception {
        when(accounts.create(any(AccountWrite.class))).thenThrow(new DataIntegrityViolationException("SQL internal synthetic-sensitive-value"));
        mvc.perform(post("/fortress/accounts").header("Authorization",token("fortress:account:edit")).contentType(MediaType.APPLICATION_JSON)
            .content("{\"endpointId\":\"e\",\"account\":\"root\",\"password\":\"synthetic-sensitive-value\"}"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(409))
            .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("synthetic-sensitive-value"))));
    }
    @Test void everyMutationHasPermissionAndSuppressesRequestAndResponseAuditPayloads() {
        Set<String> checked = new HashSet<>();
        for (var method : FortressController.class.getDeclaredMethods()) {
            if (method.isAnnotationPresent(PostMapping.class) || method.isAnnotationPresent(PutMapping.class)
                    || method.isAnnotationPresent(DeleteMapping.class) || method.isAnnotationPresent(PatchMapping.class)) {
                checked.add(method.getName());
                var log = method.getAnnotation(Log.class);
                assertNotNull(log, method.getName());
                assertFalse(log.isSaveRequestData(), method.getName());
                assertFalse(log.isSaveResponseData(), method.getName());
                assertNotNull(method.getAnnotation(org.springframework.security.access.prepost.PreAuthorize.class), method.getName());
            }
        }
        assertTrue(checked.containsAll(Set.of("createHostGroup", "renameHostGroup", "deleteHostGroup")), checked::toString);
        assertEquals(26, checked.size(), checked::toString);
    }
    @Configuration(proxyBeanMethods=false)
    @Profile("fortress-web-test")
    @EnableWebSecurity
    @Import({FortressController.class,FortressExceptionHandler.class,SecurityConfig.class,PermissionService.class,JwtAuthenticationTokenFilter.class,
        AuthenticationEntryPointImpl.class,LogoutSuccessHandlerImpl.class,TokenService.class})
    static class Config {
        @Bean CorsFilter corsFilter() { var source=new UrlBasedCorsConfigurationSource(); source.registerCorsConfiguration("/**",new CorsConfiguration()); return new CorsFilter(source); }
    }
}
