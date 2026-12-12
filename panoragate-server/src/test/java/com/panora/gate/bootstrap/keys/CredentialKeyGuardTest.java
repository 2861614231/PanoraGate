package com.panora.gate.bootstrap.keys;

import java.nio.file.Path;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class CredentialKeyGuardTest {
    @TempDir Path directory;

    @Test void startupAuthenticatesDatabaseAndKeepsLifecycleLockUntilShutdown() throws Exception {
        String url = KeyTestDatabase.url();
        try (var connection = KeyTestDatabase.open(url)) { KeyTestDatabase.schema(connection); }
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL(url); dataSource.setUser("sa");
        var crypto = KeyTestDatabase.crypto();
        Path lockPath = directory.resolve("credential-key.lock");
        SecretFiles.writeNew(lockPath, "", -1);
        var guard = new CredentialKeyGuard(dataSource, crypto, lockPath.toString());
        try {
            guard.verify();
            assertThrows(KeyManagementException.class, () -> KeyLifecycleLock.acquire(lockPath, false));
        } finally { guard.releaseQuietly(); }
        var wrong = new CredentialKeyGuard(dataSource, KeyTestDatabase.crypto(), lockPath.toString());
        assertThrows(KeyManagementException.class, wrong::verify);
        try (var ignored = KeyLifecycleLock.acquire(lockPath, false)) { assertNotNull(ignored); }
        // The failed startup did not rebind or replace the original database key.
        guard.verify(); guard.releaseQuietly();
    }
}
