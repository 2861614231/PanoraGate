package com.panora.gate.bootstrap.keys;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.annotation.Configuration;
import static org.junit.jupiter.api.Assertions.*;

class ReleaseSecretConfigurationTest {
    @TempDir Path directory;
    @Configuration(proxyBeanMethods = false) static class ConfigurationOnly { }

    @Test void packagedDefaultsContainReferencesAndNoLiteralKeys() throws Exception {
        String defaults = resource("application.yml"), datasource = resource("application-druid.yml");
        assertFalse(defaults.matches("(?s).*\\nPANORAGATE_(CREDENTIAL_MASTER_KEY|BOOTSTRAP_ADMIN_PASSWORD):.*"));
        assertTrue(defaults.contains("secret: ${PANORAGATE_TOKEN_SECRET:}"));
        assertTrue(defaults.contains("password: ${PANORAGATE_REDIS_PASSWORD:}"));
        assertTrue(datasource.contains("password: ${PANORAGATE_DB_PASSWORD:}"));
    }

    @Test void springBootResolvesUppercaseSecretFilesThroughConfigTree() throws Exception {
        String master = SecretFiles.randomBase64(16), token = SecretFiles.randomBase64(64);
        SecretFiles.writeNew(directory.resolve(DeploymentSecrets.MASTER), master, -1);
        SecretFiles.writeNew(directory.resolve(DeploymentSecrets.TOKEN), token, -1);
        SecretFiles.writeNew(directory.resolve(DeploymentSecrets.DB_PASSWORD), "synthetic-db-password", -1);
        SecretFiles.writeNew(directory.resolve(DeploymentSecrets.REDIS_PASSWORD), "synthetic-redis-password", -1);
        SpringApplication application = new SpringApplication(ConfigurationOnly.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setLogStartupInfo(false);
        try (var context = application.run("--spring.config.location=classpath:/application.yml",
                "--spring.config.import=configtree:" + directory.toAbsolutePath().toString().replace('\\', '/') + "/", "--spring.main.banner-mode=off")) {
            var env = context.getEnvironment();
            assertTrue(master.equals(env.getProperty(DeploymentSecrets.MASTER)));
            assertTrue(token.equals(env.getProperty("token.secret")));
            assertEquals("synthetic-db-password", env.getProperty("spring.datasource.druid.master.password"));
            assertEquals("synthetic-redis-password", env.getProperty("spring.data.redis.password"));
        }
    }

    private static String resource(String name) throws Exception {
        try (var stream = ReleaseSecretConfigurationTest.class.getClassLoader().getResourceAsStream(name)) {
            assertNotNull(stream);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
