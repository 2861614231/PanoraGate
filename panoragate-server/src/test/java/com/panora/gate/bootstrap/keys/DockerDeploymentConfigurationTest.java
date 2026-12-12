package com.panora.gate.bootstrap.keys;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;
import static org.junit.jupiter.api.Assertions.*;

/** Static Compose contract (the real Docker/permissions smoke test is a separate Linux deployment check). */
class DockerDeploymentConfigurationTest {
    @Test @SuppressWarnings("unchecked") void composeSeparatesRuntimeAndMaintenanceSecretMounts() throws Exception {
        Map<String, Object> compose;
        try (var stream = Files.newInputStream(Path.of("..", "compose.yml"))) { compose = new Yaml().load(stream); }
        Map<String, Map<String, Object>> services = (Map<String, Map<String, Object>>) compose.get("services");
        var server = services.get("server");
        var init = services.get("init-secrets");
        var rotate = services.get("rotate-credential-key");
        var token = services.get("rotate-token-secret");
        Map<String, Object> env = (Map<String, Object>) server.get("environment");
        assertEquals("configtree:/run/secrets/", env.get("SPRING_CONFIG_IMPORT"));
        assertEquals("/run/panoragate-key.lock", env.get("PANORAGATE_KEY_LOCK_FILE"));
        for (String secret : List.of(DeploymentSecrets.MASTER, DeploymentSecrets.TOKEN, DeploymentSecrets.DB_PASSWORD,
                DeploymentSecrets.REDIS_PASSWORD, DeploymentSecrets.ADMIN_PASSWORD)) assertFalse(env.containsKey(secret));
        assertEquals("10001:10001", server.get("user"));
        var serverMounts = (List<Map<String, Object>>) server.get("volumes");
        assertTrue(serverMounts.stream().anyMatch(v -> "/run/secrets".equals(v.get("target"))
                && Boolean.TRUE.equals(v.get("read_only")) && v.get("source").toString().endsWith("/secrets/server")));
        assertTrue(serverMounts.stream().anyMatch(v -> "/run/panoragate-key.lock".equals(v.get("target"))
                && Boolean.TRUE.equals(v.get("read_only"))));
        assertFalse(serverMounts.stream().anyMatch(v -> v.get("source").toString().endsWith("/secrets")));
        assertEquals(List.of("init"), init.get("profiles"));
        assertEquals("none", init.get("network_mode"));
        assertEquals(List.of("init-secrets"), init.get("command"));
        assertEquals(List.of("maintenance"), rotate.get("profiles"));
        assertEquals(List.of("rotate-credential-key"), rotate.get("command"));
        assertEquals("none", token.get("network_mode"));
        assertEquals(List.of("rotate-token-secret"), token.get("command"));
        for (String name : List.of("mysql", "redis", "server")) assertFalse(services.get(name).containsKey("ports"));
        for (String name : List.of("mysql", "redis", "server", "init-secrets", "rotate-credential-key", "rotate-token-secret")) {
            for (var mount : (List<Map<String, Object>>) services.get(name).get("volumes")) {
                assertEquals(Boolean.FALSE, ((Map<?, ?>) mount.get("bind")).get("create_host_path"));
            }
        }
    }
}
