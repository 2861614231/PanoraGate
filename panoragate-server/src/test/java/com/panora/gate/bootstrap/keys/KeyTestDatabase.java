package com.panora.gate.bootstrap.keys;

import com.panora.gate.fortress.account.AccountCrypto;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.UUID;

final class KeyTestDatabase {
    record Account(String id, String wrappedKey, String password, String params) { }
    static String url() { return "jdbc:h2:mem:keys-" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1"; }
    static Connection open(String url) throws SQLException { return DriverManager.getConnection(url, "sa", ""); }
    static void schema(Connection connection) throws Exception {
        try (var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE bus_fortress_account(id VARCHAR(36) PRIMARY KEY, secret_key VARCHAR(512) NOT NULL, password TEXT, param_json TEXT)");
        }
        org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(connection,
                new org.springframework.core.io.FileSystemResource(java.nio.file.Path.of("..", "sql", "V030__credential_key_state.sql")));
    }
    static Account insert(Connection connection, AccountCrypto crypto, String id, boolean withFields) throws SQLException {
        byte[] dek = crypto.newDataKey();
        try {
            Account row = new Account(id, crypto.wrap(id, dek), withFields ? crypto.seal(id, "password", "synthetic-password", dek) : null,
                    withFields ? crypto.seal(id, "params", "{\"schema\":\"synthetic\"}", dek) : null);
            try (var statement = connection.prepareStatement("INSERT INTO bus_fortress_account(id,secret_key,password,param_json) VALUES(?,?,?,?)")) {
                statement.setString(1, id);
                statement.setString(2, row.wrappedKey());
                statement.setString(3, row.password());
                statement.setString(4, row.params());
                statement.executeUpdate();
            }
            return row;
        } finally { Arrays.fill(dek, (byte)0); }
    }
    static Account account(Connection connection, String id) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT id,secret_key,password,param_json FROM bus_fortress_account WHERE id=?")) {
            statement.setString(1, id);
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) throw new SQLException("Missing fixture");
                return new Account(rows.getString(1), rows.getString(2), rows.getString(3), rows.getString(4));
            }
        }
    }
    static String boundId(Connection connection) throws SQLException {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("SELECT kek_id FROM pg_credential_key_state WHERE singleton_id=1")) {
            if (!rows.next()) throw new SQLException("Missing fixture state");
            return rows.getString(1);
        }
    }
    static void updatePassword(Connection connection, String id, String password) throws SQLException {
        try (var statement = connection.prepareStatement("UPDATE bus_fortress_account SET password=? WHERE id=?")) {
            statement.setString(1, password);
            statement.setString(2, id);
            statement.executeUpdate();
        }
    }
    static AccountCrypto crypto() { return new AccountCrypto(SecretFiles.randomBase64(16)); }
    private KeyTestDatabase() { }
}
