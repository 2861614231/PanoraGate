package com.panora.gate.bootstrap.keys;

import com.panora.gate.fortress.account.AccountCrypto;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class CredentialKeyRotationTest {
    @TempDir Path temp;
    private Path deployment() throws Exception {
        Path root = temp.resolve("deployment");
        SecretFiles.directory(root, -1);
        DeploymentSecrets.initialize(root, -1);
        return root;
    }

    @Test void offlineRotationArchivesOldKeyAndKeepsCredentialFields() throws Exception {
        Path root = deployment();
        Path secrets = root.resolve("secrets");
        Path active = secrets.resolve("server").resolve(DeploymentSecrets.MASTER);
        String oldKey = SecretFiles.read(active);
        var old = new AccountCrypto(oldKey);
        String url = KeyTestDatabase.url();
        String oldId;
        KeyTestDatabase.Account before;
        try (var connection = KeyTestDatabase.open(url)) {
            KeyTestDatabase.schema(connection);
            before = KeyTestDatabase.insert(connection, old, "a", true);
            oldId = CredentialKeyStore.initializeOrVerify(connection, old);
        }
        var result = CredentialKeyRotation.rotate(root, -1, () -> KeyTestDatabase.open(url));
        assertEquals(oldId, result.oldId());
        assertEquals(1, result.accountCount());
        String newKey = SecretFiles.read(active);
        assertFalse(oldKey.equals(newKey));
        assertTrue(oldKey.equals(SecretFiles.read(secrets.resolve("archive").resolve(oldId + ".key"))));
        assertFalse(Files.exists(secrets.resolve("rotation.pending")));
        assertFalse(Files.exists(secrets.resolve("rotation.completed")));
        try (var connection = KeyTestDatabase.open(url)) {
            var after = KeyTestDatabase.account(connection, "a");
            assertEquals(before.password(), after.password());
            assertEquals(before.params(), after.params());
            assertEquals(result.newId(), CredentialKeyStore.requireBoundKey(connection, new AccountCrypto(newKey)));
            new AccountCrypto(newKey).verifyAccount("a", after.wrappedKey(), after.password(), after.params());
        }
    }

    @Test void resumesAfterDatabaseCommitAndDoesNotRewrapAgain() throws Exception {
        Path root = deployment(), secrets = root.resolve("secrets"), active = secrets.resolve("server").resolve(DeploymentSecrets.MASTER);
        String oldKey = SecretFiles.read(active), newKey = SecretFiles.randomBase64(16);
        String url = KeyTestDatabase.url(), newId = UUID.randomUUID().toString();
        KeyTestDatabase.Account committed;
        try (var connection = KeyTestDatabase.open(url)) {
            KeyTestDatabase.schema(connection);
            var old = new AccountCrypto(oldKey);
            KeyTestDatabase.insert(connection, old, "a", true);
            String oldId = CredentialKeyStore.initializeOrVerify(connection, old);
            Path pending = secrets.resolve("rotation.pending");
            SecretFiles.directory(pending, -1);
            SecretFiles.writeNew(pending.resolve("old-id"), oldId, -1);
            SecretFiles.writeNew(pending.resolve("new-id"), newId, -1);
            SecretFiles.writeNew(pending.resolve("old-key"), oldKey, -1);
            SecretFiles.writeNew(pending.resolve("new-key"), newKey, -1);
            CredentialKeyStore.rotateOrResume(connection, oldId, old, newId, new AccountCrypto(newKey));
            committed = KeyTestDatabase.account(connection, "a");
            assertThrows(KeyManagementException.class, () -> CredentialKeyStore.initializeOrVerify(connection, old));
        }
        var result = CredentialKeyRotation.rotate(root, -1, () -> KeyTestDatabase.open(url));
        assertTrue(result.resumed());
        assertEquals(newId, result.newId());
        assertTrue(newKey.equals(SecretFiles.read(active)));
        try (var connection = KeyTestDatabase.open(url)) { assertEquals(committed, KeyTestDatabase.account(connection, "a")); }
    }

    @Test void runningServerLockPreventsMaintenanceAndTokenRotationDoesNotChangeMasterKey() throws Exception {
        Path root = deployment();
        Path secrets = root.resolve("secrets"), server = secrets.resolve("server");
        String master = SecretFiles.read(server.resolve(DeploymentSecrets.MASTER));
        String token = SecretFiles.read(server.resolve(DeploymentSecrets.TOKEN));
        try (var lock = KeyLifecycleLock.acquire(secrets.resolve(DeploymentSecrets.LOCK), true)) {
            assertThrows(KeyManagementException.class, () -> CredentialKeyRotation.rotateToken(root, -1));
            assertThrows(KeyManagementException.class, () -> CredentialKeyRotation.rotate(root, -1, () -> { throw new AssertionError("Database must not be opened"); }));
        }
        CredentialKeyRotation.rotateToken(root, -1);
        assertTrue(master.equals(SecretFiles.read(server.resolve(DeploymentSecrets.MASTER))));
        assertFalse(token.equals(SecretFiles.read(server.resolve(DeploymentSecrets.TOKEN))));
    }
}
