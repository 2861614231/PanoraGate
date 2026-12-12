package com.panora.gate.bootstrap.keys;

import com.panora.gate.fortress.account.AccountCrypto;
import com.panora.gate.fortress.service.FortressException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;

/** Single active KEK metadata. Rewrap and metadata update share one InnoDB transaction. */
final class CredentialKeyStore {
    private static final String ACCOUNT_ROWS = "SELECT id,secret_key,password,param_json FROM bus_fortress_account FOR UPDATE";
    record State(String keyId, String check) { }
    record Rotation(int accountCount, boolean alreadyCommitted) { }

    private CredentialKeyStore() { }

    static String initializeOrVerify(Connection connection, AccountCrypto crypto) throws SQLException {
        return transaction(connection, () -> {
            State state = readLocked(connection);
            if (state.keyId() != null) {
                verify(state, crypto);
                return state.keyId();
            }
            // V030 may be applied to an existing database. Never bind a new key before authenticating
            // all pre-existing account envelopes with the configured (original) key.
            verifyAccounts(connection, crypto);
            String id = UUID.randomUUID().toString();
            write(connection, id, crypto.createMasterKeyCheck(id));
            return id;
        });
    }

    static String requireBoundKey(Connection connection, AccountCrypto crypto) throws SQLException {
        return transaction(connection, () -> {
            State state = readLocked(connection);
            verify(state, crypto);
            return state.keyId();
        });
    }

    static Rotation rotateOrResume(Connection connection, String oldId, AccountCrypto oldCrypto,
            String newId, AccountCrypto newCrypto) throws SQLException {
        requireKeyId(oldId);
        requireKeyId(newId);
        if (oldId.equals(newId)) throw new KeyManagementException("Rotation must use a new key ID");
        return transaction(connection, () -> {
            State state = readLocked(connection);
            if (newId.equals(state.keyId())) {
                verify(state, newCrypto);
                return new Rotation(verifyAccounts(connection, newCrypto), true);
            }
            if (!oldId.equals(state.keyId())) {
                throw new KeyManagementException("Database key ID does not match the pending rotation");
            }
            verify(state, oldCrypto);
            int count = 0;
            try (var select = connection.prepareStatement(ACCOUNT_ROWS);
                 var rows = select.executeQuery();
                 var update = connection.prepareStatement("UPDATE bus_fortress_account SET secret_key=? WHERE id=?")) {
                while (rows.next()) {
                    String id = rows.getString("id");
                    String replacement = oldCrypto.rewrapAccount(id, rows.getString("secret_key"),
                            rows.getString("password"), rows.getString("param_json"), newCrypto);
                    update.setString(1, replacement);
                    update.setString(2, id);
                    if (update.executeUpdate() != 1) throw new KeyManagementException("Credential row changed during rotation");
                    count++;
                }
            } catch (FortressException failure) {
                throw new KeyManagementException("An account envelope is unavailable; no key rotation was committed");
            }
            // Verify the complete new state before commit; no password or parameter column is changed.
            if (verifyAccounts(connection, newCrypto) != count) {
                throw new KeyManagementException("Account count changed during rotation");
            }
            write(connection, newId, newCrypto.createMasterKeyCheck(newId));
            return new Rotation(count, false);
        });
    }

    private static State readLocked(Connection connection) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT kek_id,key_check FROM pg_credential_key_state WHERE singleton_id=1 FOR UPDATE");
             var rows = statement.executeQuery()) {
            if (!rows.next()) throw new KeyManagementException("Missing key state row; apply V030__credential_key_state.sql");
            State state = new State(rows.getString(1), rows.getString(2));
            if ((state.keyId() == null) != (state.check() == null)) {
                throw new KeyManagementException("Incomplete credential key metadata; restore a consistent backup");
            }
            if (state.keyId() != null) requireKeyId(state.keyId());
            return state;
        }
    }

    private static void verify(State state, AccountCrypto crypto) {
        if (state.keyId() == null) throw new KeyManagementException("Credential key state is not initialized; start the server with the original key first");
        try { crypto.verifyMasterKeyCheck(state.keyId(), state.check()); }
        catch (FortressException failure) {
            throw new KeyManagementException("Credential master key does not match the database; restore the correct key or complete the pending rotation");
        }
    }

    private static int verifyAccounts(Connection connection, AccountCrypto crypto) throws SQLException {
        int count = 0;
        try (var statement = connection.prepareStatement(ACCOUNT_ROWS); var rows = statement.executeQuery()) {
            while (rows.next()) {
                crypto.verifyAccount(rows.getString("id"), rows.getString("secret_key"),
                        rows.getString("password"), rows.getString("param_json"));
                count++;
            }
        } catch (FortressException failure) {
            throw new KeyManagementException("Existing account envelopes cannot be authenticated; check the original key and database integrity");
        }
        return count;
    }

    private static void write(Connection connection, String id, String check) throws SQLException {
        try (var statement = connection.prepareStatement("UPDATE pg_credential_key_state SET kek_id=?,key_check=? WHERE singleton_id=1")) {
            statement.setString(1, id);
            statement.setString(2, check);
            if (statement.executeUpdate() != 1) throw new KeyManagementException("Credential key state could not be written");
        }
    }

    static String requireKeyId(String value) {
        try {
            if (value != null && UUID.fromString(value).toString().equals(value)) return value;
        } catch (IllegalArgumentException ignored) { }
        throw new KeyManagementException("Invalid credential key ID");
    }

    @FunctionalInterface private interface Work<T> { T execute() throws SQLException; }
    private static <T> T transaction(Connection connection, Work<T> work) throws SQLException {
        if (!connection.getAutoCommit()) throw new KeyManagementException("Key maintenance requires its own database transaction");
        connection.setAutoCommit(false);
        boolean clean = false;
        try {
            T value = work.execute();
            connection.commit();
            clean = true;
            return value;
        } catch (SQLException | RuntimeException failure) {
            try { connection.rollback(); clean = true; } catch (SQLException ignored) { }
            throw failure;
        } finally {
            // Never implicitly commit after a failed rollback. The caller closes the connection.
            if (clean) connection.setAutoCommit(true);
        }
    }
}
