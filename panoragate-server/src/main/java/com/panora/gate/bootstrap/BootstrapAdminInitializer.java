package com.panora.gate.bootstrap;

import java.nio.charset.StandardCharsets;
import com.panora.gate.common.core.domain.entity.SysUser;
import com.panora.gate.system.service.ISysUserService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/** Sets a unique initial password once; subsequent launches never reset it. */
@Component
public class BootstrapAdminInitializer implements ApplicationRunner {
    public static final String DISABLED_PASSWORD = "!panoragate-bootstrap-required";
    private final ISysUserService users;
    private final PasswordEncoder passwords;
    private final String initialPassword;
    public BootstrapAdminInitializer(ISysUserService users, PasswordEncoder passwords,
            @Value("${PANORAGATE_BOOTSTRAP_ADMIN_PASSWORD:}") String initialPassword) {
        this.users = users;
        this.passwords = passwords;
        this.initialPassword = initialPassword;
    }
    @Override
    public void run(ApplicationArguments arguments) {
        SysUser admin = users.selectUserByUserName("admin");
        if (admin == null) throw new IllegalStateException("Initialize sql/V001__platform.sql before starting PanoraGate");
        if (!DISABLED_PASSWORD.equals(admin.getPassword())) return;
        int bytes = initialPassword.getBytes(StandardCharsets.UTF_8).length;
        if (initialPassword.length() < 12 || bytes > 72) {
            throw new IllegalStateException("Set PANORAGATE_BOOTSTRAP_ADMIN_PASSWORD to 12 or more characters (at most 72 UTF-8 bytes) for initial provisioning");
        }
        if (users.initializeAdminPassword(admin.getUserId(), passwords.encode(initialPassword)) != 1) {
            throw new IllegalStateException("Failed to provision initial administrator");
        }
    }
}
