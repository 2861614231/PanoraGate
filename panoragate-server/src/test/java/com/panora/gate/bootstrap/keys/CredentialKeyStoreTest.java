package com.panora.gate.bootstrap.keys;

import com.panora.gate.fortress.service.FortressException;
import java.util.Arrays;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CredentialKeyStoreTest {
    @Test void bindsEmptyDatabaseOnceAndRejectsAnyOtherKey() throws Exception {
        try (var connection = KeyTestDatabase.open(KeyTestDatabase.url())) {
            KeyTestDatabase.schema(connection);
            var original = KeyTestDatabase.crypto();
            String id = CredentialKeyStore.initializeOrVerify(connection, original);
            assertEquals(id, CredentialKeyStore.initializeOrVerify(connection, original));
            assertThrows(KeyManagementException.class, () -> CredentialKeyStore.initializeOrVerify(connection, KeyTestDatabase.crypto()));
            assertEquals(id, KeyTestDatabase.boundId(connection));
            assertTrue(connection.getAutoCommit());
        }
    }

    @Test void legacyDatabaseMustAuthenticateExistingAccountsBeforeBinding() throws Exception {
        try (var connection = KeyTestDatabase.open(KeyTestDatabase.url())) {
            KeyTestDatabase.schema(connection);
            var original = KeyTestDatabase.crypto();
            var row = KeyTestDatabase.insert(connection, original, "a", true);
            assertThrows(KeyManagementException.class, () -> CredentialKeyStore.initializeOrVerify(connection, KeyTestDatabase.crypto()));
            assertNull(KeyTestDatabase.boundId(connection));
            assertEquals(row, KeyTestDatabase.account(connection, "a"));
            assertNotNull(CredentialKeyStore.initializeOrVerify(connection, original));
        }
    }

    @Test void rotationChangesOnlyWrappedKeysAndOneKeyIdAndIsResumable() throws Exception {
        try (var connection = KeyTestDatabase.open(KeyTestDatabase.url())) {
            KeyTestDatabase.schema(connection);
            var old = KeyTestDatabase.crypto();
            var next = KeyTestDatabase.crypto();
            var a = KeyTestDatabase.insert(connection, old, "a", true);
            var b = KeyTestDatabase.insert(connection, old, "b", false);
            String oldId = CredentialKeyStore.initializeOrVerify(connection, old);
            String newId = UUID.randomUUID().toString();
            var rotation = CredentialKeyStore.rotateOrResume(connection, oldId, old, newId, next);
            assertEquals(2, rotation.accountCount());
            assertFalse(rotation.alreadyCommitted());
            var newA = KeyTestDatabase.account(connection, "a");
            var newB = KeyTestDatabase.account(connection, "b");
            assertEquals(a.password(), newA.password());
            assertEquals(a.params(), newA.params());
            assertNull(newB.password()); assertNull(newB.params());
            assertNotEquals(a.wrappedKey(), newA.wrappedKey());
            assertNotEquals(b.wrappedKey(), newB.wrappedKey());
            assertThrows(FortressException.class, () -> old.unwrap("a", newA.wrappedKey()));
            byte[] dek = next.unwrap("a", newA.wrappedKey());
            try { assertEquals("synthetic-password", next.open("a", "password", newA.password(), dek)); }
            finally { Arrays.fill(dek, (byte)0); }
            assertEquals(newId, CredentialKeyStore.initializeOrVerify(connection, next));
            assertThrows(KeyManagementException.class, () -> CredentialKeyStore.initializeOrVerify(connection, old));
            assertTrue(CredentialKeyStore.rotateOrResume(connection, oldId, old, newId, next).alreadyCommitted());
            assertEquals(newA, KeyTestDatabase.account(connection, "a"));
            assertEquals(newB, KeyTestDatabase.account(connection, "b"));
        }
    }

    @Test void corruptedCredentialRollsBackAllRewrapsAndMetadata() throws Exception {
        try (var connection = KeyTestDatabase.open(KeyTestDatabase.url())) {
            KeyTestDatabase.schema(connection);
            var old = KeyTestDatabase.crypto();
            KeyTestDatabase.insert(connection, old, "a", true);
            KeyTestDatabase.insert(connection, old, "z", true);
            String oldId = CredentialKeyStore.initializeOrVerify(connection, old);
            KeyTestDatabase.updatePassword(connection, "z", "corrupt-test-envelope");
            var a = KeyTestDatabase.account(connection, "a");
            var z = KeyTestDatabase.account(connection, "z");
            assertThrows(KeyManagementException.class, () -> CredentialKeyStore.rotateOrResume(connection, oldId, old,
                    UUID.randomUUID().toString(), KeyTestDatabase.crypto()));
            assertEquals(a, KeyTestDatabase.account(connection, "a"));
            assertEquals(z, KeyTestDatabase.account(connection, "z"));
            assertEquals(oldId, CredentialKeyStore.requireBoundKey(connection, old));
        }
    }
}
