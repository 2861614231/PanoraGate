package com.panora.gate.bootstrap.keys;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class DeploymentSecretsTest {
    @TempDir Path temp;
    private Path root(String name) throws Exception {
        Path root = temp.resolve(name);
        SecretFiles.directory(root, -1);
        return root;
    }
    @Test void freshInstallIsIndependentStableAndAllowsRemovalOfBootstrapFile() throws Exception {
        Path one = root("one"), two = root("two");
        assertTrue(DeploymentSecrets.initialize(one, -1));
        assertTrue(DeploymentSecrets.initialize(two, -1));
        Path server = one.resolve("secrets/server");
        String master = SecretFiles.read(server.resolve(DeploymentSecrets.MASTER));
        String token = SecretFiles.read(server.resolve(DeploymentSecrets.TOKEN));
        assertEquals(16, Base64.getDecoder().decode(master).length);
        assertEquals(64, Base64.getDecoder().decode(token).length);
        assertFalse(master.equals(SecretFiles.read(two.resolve("secrets/server").resolve(DeploymentSecrets.MASTER))));
        assertFalse(token.equals(SecretFiles.read(two.resolve("secrets/server").resolve(DeploymentSecrets.TOKEN))));
        assertFalse(DeploymentSecrets.initialize(one, -1));
        assertTrue(master.equals(SecretFiles.read(server.resolve(DeploymentSecrets.MASTER))));
        assertTrue(token.equals(SecretFiles.read(server.resolve(DeploymentSecrets.TOKEN))));
        Files.delete(server.resolve(DeploymentSecrets.ADMIN_PASSWORD));
        assertFalse(DeploymentSecrets.initialize(one, -1));
        assertFalse(Files.exists(server.resolve(DeploymentSecrets.ADMIN_PASSWORD)));
        if (SecretFiles.posix(server)) {
            assertEquals(PosixFilePermissions.fromString("rwx------"), Files.getPosixFilePermissions(server));
            assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(server.resolve(DeploymentSecrets.MASTER)));
        }
    }

    @Test void refusesToRegenerateMissingKeyOnExistingDeployment() throws Exception {
        Path root = root("existing");
        DeploymentSecrets.initialize(root, -1);
        Path key = root.resolve("secrets/server").resolve(DeploymentSecrets.MASTER);
        Files.delete(key);
        assertThrows(KeyManagementException.class, () -> DeploymentSecrets.initialize(root, -1));
        assertFalse(Files.exists(key));
    }

    @Test void refusesInitializationWhenDataAlreadyExists() throws Exception {
        Path root = root("existing-data");
        SecretFiles.directory(root.resolve("data"), -1);
        SecretFiles.directory(root.resolve("data/mysql"), -1);
        Files.writeString(root.resolve("data/mysql/prior-database-file"), "fixture");
        assertThrows(KeyManagementException.class, () -> DeploymentSecrets.initialize(root, -1));
        assertFalse(Files.exists(root.resolve("secrets")));
    }

    @Test void markerPreventsRegenerationEvenIfSecretsVanishBeforeDatabaseBoot() throws Exception {
        Path root = root("lost-secrets");
        DeploymentSecrets.initialize(root, -1);
        Files.move(root.resolve("secrets"), root.resolve("protected-test-backup"));
        assertThrows(KeyManagementException.class, () -> DeploymentSecrets.initialize(root, -1));
        assertFalse(Files.exists(root.resolve("secrets")));
    }
    @Test void interruptedInitializationIsNotSilentlyOverwritten() throws Exception {
        Path root = root("interrupted");
        SecretFiles.temporaryDirectory(root, ".secrets-init-");
        assertThrows(KeyManagementException.class, () -> DeploymentSecrets.initialize(root, -1));
        assertFalse(Files.exists(root.resolve("secrets")));
    }
}
