package com.panora.gate.bootstrap;

import com.panora.gate.common.core.domain.entity.SysUser;
import com.panora.gate.system.service.ISysUserService;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import com.panora.gate.framework.web.service.SysLoginService;
import com.panora.gate.system.service.ISysConfigService;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class BootstrapAdminInitializerTest {
    private final ISysUserService users = mock(ISysUserService.class);
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
    private SysUser admin(String hash) {
        SysUser user = new SysUser(); user.setUserId(1L); user.setPassword(hash);
        when(users.selectUserByUserName("admin")).thenReturn(user); return user;
    }
    @Test void provisionsInitialAccountUsingHash() {
        admin(BootstrapAdminInitializer.DISABLED_PASSWORD);
        when(users.initializeAdminPassword(eq(1L), anyString())).thenReturn(1);
        new BootstrapAdminInitializer(users, encoder, "test-only-initial-password").run(null);
        verify(users).initializeAdminPassword(eq(1L), argThat(hash -> encoder.matches("test-only-initial-password", hash)));
    }
    @Test void neverResetsAnExistingPassword() {
        admin(encoder.encode("existing-test-only-password"));
        new BootstrapAdminInitializer(users, encoder, "replacement-test-only-password").run(null);
        verify(users, never()).initializeAdminPassword(anyLong(), anyString());
    }
    @Test void provisionedLongPasswordAlsoPassesTheLoginLengthCheck() {
        SysLoginService login = new SysLoginService();
        ISysConfigService configuration = mock(ISysConfigService.class);
        when(configuration.selectConfigByKey("sys.login.blackIPList")).thenReturn("");
        ReflectionTestUtils.setField(login, "configService", configuration);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        try { assertDoesNotThrow(() -> login.loginPreCheck("admin", "test-only-initial-password")); }
        finally { RequestContextHolder.resetRequestAttributes(); }
    }
    @Test void rejectsMissingOrShortInitialPassword() {
        admin(BootstrapAdminInitializer.DISABLED_PASSWORD);
        assertThrows(IllegalStateException.class, () -> new BootstrapAdminInitializer(users, encoder, "").run(null));
        assertThrows(IllegalStateException.class, () -> new BootstrapAdminInitializer(users, encoder, "admin").run(null));
        verify(users, never()).initializeAdminPassword(anyLong(), anyString());
    }
    @Test void explicitLocalLoginMinimumAllowsFiveCharacterPassword() {
        SysLoginService login = new SysLoginService();
        ReflectionTestUtils.setField(login, "loginMinLength", 5);
        assertDoesNotThrow(login::validateLoginMinLength);
        ISysConfigService configuration = mock(ISysConfigService.class);
        when(configuration.selectConfigByKey("sys.login.blackIPList")).thenReturn("");
        ReflectionTestUtils.setField(login, "configService", configuration);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        try { assertDoesNotThrow(() -> login.loginPreCheck("admin", "admin")); }
        finally { RequestContextHolder.resetRequestAttributes(); }
    }
    @Test void loginMinimumCannotDisableLengthLimits() {
        SysLoginService login = new SysLoginService();
        ReflectionTestUtils.setField(login, "loginMinLength", 4);
        assertThrows(IllegalStateException.class, login::validateLoginMinLength);
        ReflectionTestUtils.setField(login, "loginMinLength", 73);
        assertThrows(IllegalStateException.class, login::validateLoginMinLength);
    }
    @Test void failsWhenDatabaseWasNotInitialized() {
        assertThrows(IllegalStateException.class, () -> new BootstrapAdminInitializer(users, encoder, "test-only-initial-password").run(null));
    }
    @Test void rejectsShortTokenSecret() {
        assertThrows(IllegalStateException.class, () -> new TokenSecretGuard("short"));
        assertDoesNotThrow(() -> new TokenSecretGuard("test-only-secret-longer-than-32-bytes"));
    }
}
