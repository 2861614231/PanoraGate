package com.panora.gate.bootstrap.keys;

import com.panora.gate.fortress.account.AccountCrypto;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Verify the configured KEK during context initialization, before starting web traffic. */
@Component
public final class CredentialKeyGuard {
    private final DataSource dataSource;
    private final AccountCrypto crypto;
    private final String lockFile;
    private KeyLifecycleLock lifecycleLock;

    public CredentialKeyGuard(@Qualifier("masterDataSource") DataSource dataSource, AccountCrypto crypto,
            @Value("${PANORAGATE_KEY_LOCK_FILE:}") String lockFile) {
        this.dataSource = dataSource;
        this.crypto = crypto;
        this.lockFile = lockFile;
    }

    @PostConstruct public void verify() {
        try {
            if (!lockFile.isBlank()) lifecycleLock = KeyLifecycleLock.acquire(Path.of(lockFile), true);
            try (var connection = dataSource.getConnection()) {
                CredentialKeyStore.initializeOrVerify(connection, crypto);
            }
        } catch (SQLException failure) {
            releaseQuietly();
            throw new KeyManagementException("Cannot verify the credential key database state; check the database and apply V030__credential_key_state.sql");
        } catch (IOException failure) {
            releaseQuietly();
            throw new KeyManagementException("Cannot acquire credential lifecycle lock");
        } catch (RuntimeException failure) {
            releaseQuietly();
            throw failure;
        }
    }

    @PreDestroy public void releaseQuietly() {
        if (lifecycleLock != null) {
            try { lifecycleLock.close(); } catch (IOException ignored) { }
            lifecycleLock = null;
        }
    }
}
