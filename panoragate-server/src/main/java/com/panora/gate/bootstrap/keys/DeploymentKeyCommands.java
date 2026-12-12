package com.panora.gate.bootstrap.keys;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Set;

/** Maintenance entry points execute before Spring is loaded; no web server, schedulers, or Redis sessions. */
public final class DeploymentKeyCommands {
    private static final Set<String> COMMANDS = Set.of("init-secrets", "rotate-credential-key", "rotate-token-secret");
    private DeploymentKeyCommands() { }

    public static boolean isCommand(String[] args) { return args.length > 0 && COMMANDS.contains(args[0]); }

    public static int execute(String[] args) {
        try {
            if (args.length != 1) throw new KeyManagementException("Unexpected maintenance command arguments; never pass secrets on the command line");
            Path root = Path.of(System.getenv().getOrDefault("PANORAGATE_DEPLOYMENT_PATH", "/deployment"));
            if (!SecretFiles.posix(root)) throw new KeyManagementException("Container deployment commands require a POSIX filesystem with private file permissions");
            switch (args[0]) {
                case "init-secrets" -> {
                    if (DeploymentSecrets.initialize(root, DeploymentSecrets.APP_UID)) {
                        System.out.println("Deployment initialized. Back up the credential master key separately and retrieve the initial administrator password locally.");
                    } else System.out.println("Deployment already initialized. Existing secrets were preserved.");
                }
                case "rotate-credential-key" -> {
                    if (!"true".equals(System.getenv("PANORAGATE_ROTATION_BACKUP_CONFIRMED"))) {
                        throw new KeyManagementException("Verify independent database and master-key backups first; then set PANORAGATE_ROTATION_BACKUP_CONFIRMED=true for this offline command");
                    }
                    String url = requiredEnvironment("PANORAGATE_DB_URL");
                    String user = requiredEnvironment("PANORAGATE_DB_USER");
                    if (!url.startsWith("jdbc:mysql:")) throw new KeyManagementException("Offline deployment maintenance requires the PanoraGate MySQL JDBC URL");
                    var result = CredentialKeyRotation.rotate(root, DeploymentSecrets.APP_UID, () -> {
                        try {
                            return DriverManager.getConnection(url, user, SecretFiles.read(root.resolve("secrets/server").resolve(DeploymentSecrets.DB_PASSWORD)));
                        } catch (IOException failure) { throw new KeyManagementException("Cannot read the deployment database password file"); }
                    });
                    System.out.println("Credential key rotation completed; active key ID: " + result.newId()
                            + (result.accountCount() < 0 ? "" : "; verified accounts: " + result.accountCount())
                            + ". Archive the corresponding old key separately before starting the server.");
                }
                case "rotate-token-secret" -> {
                    CredentialKeyRotation.rotateToken(root, DeploymentSecrets.APP_UID);
                    System.out.println("Token signing key replaced. Recreate the server; previous login tokens are no longer valid.");
                }
                default -> throw new KeyManagementException("Unknown deployment command");
            }
            return 0;
        } catch (KeyManagementException failure) {
            System.err.println(failure.getMessage());
        } catch (SQLException failure) {
            System.err.println("Database key maintenance failed. Keep the original key, backups and any pending rotation journal; check V030 and database connectivity before retrying.");
        } catch (IOException | RuntimeException failure) {
            System.err.println("Deployment key command failed. Check protected paths, ownership and secret formats. Existing state and any pending rotation journal must be preserved.");
        }
        return 1;
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new KeyManagementException("Missing deployment configuration: " + name);
        return value;
    }
}
