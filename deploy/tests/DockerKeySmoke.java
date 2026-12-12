package com.panora.gate.bootstrap.keys;

import com.panora.gate.fortress.account.AccountCrypto;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.Arrays;

/** Synthetic fixture for docker_key_smoke.py; never part of the server image or normal application. */
public final class DockerKeySmoke {
    public static void main(String[] args) throws Exception {
        Path root = Path.of(System.getenv("PANORAGATE_DEPLOYMENT_PATH")).toRealPath();
        String url = System.getenv("PANORAGATE_DB_URL");
        if (!root.getParent().getFileName().toString().startsWith("panoragate-key-smoke-")
                || !root.getParent().getParent().equals(Path.of("/tmp").toRealPath())
                || !url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/panoragate\\?.*")) {
            throw new IllegalArgumentException("This fixture is only for the isolated Docker smoke test");
        }
        Path server = root.resolve("secrets/server");
        String password = SecretFiles.read(server.resolve(DeploymentSecrets.DB_PASSWORD));
        String oldKey = SecretFiles.read(server.resolve(DeploymentSecrets.MASTER));
        AccountCrypto old = new AccountCrypto(oldKey);
        String oldId, oldWrap, passwordCipher, paramCipher;
        try (Connection connection = DriverManager.getConnection(url, "panoragate", password)) {
            try (var statement = connection.createStatement(); var rows = statement.executeQuery("SELECT COUNT(*) FROM bus_fortress_asset")) {
                require(rows.next() && rows.getInt(1) == 0, "Expected a fresh synthetic database");
            }
            try (var statement = connection.createStatement(); var rows = statement.executeQuery("SELECT kek_id FROM pg_credential_key_state WHERE singleton_id=1")) {
                require(rows.next() && rows.getString(1) == null, "Expected an unbound V030 state");
            }
            try (var statement = connection.createStatement()) {
                statement.executeUpdate("INSERT INTO bus_fortress_asset(id,asset_name) VALUES('smoke-asset','synthetic smoke asset')");
                statement.executeUpdate("INSERT INTO bus_fortress_asset_ip(id,fortress_asset_id,ip_address) VALUES('smoke-ip','smoke-asset','192.0.2.1')");
                statement.executeUpdate("INSERT INTO bus_fortress_endpoint(id,fortress_asset_id,component_name,protocol,source_port,default_ip_id) VALUES('smoke-endpoint','smoke-asset','synthetic','ssh',22,'smoke-ip')");
            }
            byte[] dek = old.newDataKey();
            try {
                oldWrap = old.wrap("smoke-account", dek);
                passwordCipher = old.seal("smoke-account", "password", "synthetic-password", dek);
                paramCipher = old.seal("smoke-account", "params", "{}", dek);
            } finally { Arrays.fill(dek, (byte)0); }
            try (var insert = connection.prepareStatement("INSERT INTO bus_fortress_account(id,fortress_endpoint_id,fortress_asset_id,account,secret_key,password,param_json) VALUES('smoke-account','smoke-endpoint','smoke-asset','synthetic',?,?,?)")) {
                insert.setString(1, oldWrap); insert.setString(2, passwordCipher); insert.setString(3, paramCipher);
                require(insert.executeUpdate() == 1, "Synthetic account was not inserted");
            }
            oldId = CredentialKeyStore.initializeOrVerify(connection, old);
        }
        // This is an isolated, disposable synthetic DB; the production CLI still requires verified-backup confirmation.
        require(DeploymentKeyCommands.execute(new String[]{"rotate-credential-key"}) == 0, "Real MySQL rotation failed");
        String newKey = SecretFiles.read(server.resolve(DeploymentSecrets.MASTER));
        require(!oldKey.equals(newKey), "Active master key did not change");
        require(oldKey.equals(SecretFiles.read(root.resolve("secrets/archive").resolve(oldId + ".key"))), "Old key archive mismatch");
        AccountCrypto next = new AccountCrypto(newKey);
        try (Connection connection = DriverManager.getConnection(url, "panoragate", password)) {
            require(!oldId.equals(CredentialKeyStore.requireBoundKey(connection, next)), "Database key ID did not change");
            try { CredentialKeyStore.requireBoundKey(connection, old); throw new AssertionError("Old key was accepted"); }
            catch (KeyManagementException expected) { }
            try (var statement = connection.createStatement(); var rows = statement.executeQuery("SELECT secret_key,password,param_json FROM bus_fortress_account WHERE id='smoke-account'")) {
                require(rows.next(), "Synthetic account not found after rotation");
                String wrapped = rows.getString(1);
                require(!oldWrap.equals(wrapped) && passwordCipher.equals(rows.getString(2)) && paramCipher.equals(rows.getString(3)), "Credential ciphertext changed incorrectly");
                byte[] dek = next.unwrap("smoke-account", wrapped);
                try { require("synthetic-password".equals(next.open("smoke-account", "password", passwordCipher, dek)), "Cannot decrypt synthetic account"); }
                finally { Arrays.fill(dek, (byte)0); }
            }
        }
    }
    private static void require(boolean condition, String reason) { if (!condition) throw new AssertionError(reason); }
}
