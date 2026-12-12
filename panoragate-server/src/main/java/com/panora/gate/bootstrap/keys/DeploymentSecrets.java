package com.panora.gate.bootstrap.keys;

import com.panora.gate.fortress.account.AccountCrypto;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/** Explicit, idempotent first-install command. A missing key in an existing deployment is never regenerated. */
final class DeploymentSecrets {
    static final int APP_UID = 10001;
    static final String MASTER = "PANORAGATE_CREDENTIAL_MASTER_KEY";
    static final String TOKEN = "PANORAGATE_TOKEN_SECRET";
    static final String DB_PASSWORD = "PANORAGATE_DB_PASSWORD";
    static final String REDIS_PASSWORD = "PANORAGATE_REDIS_PASSWORD";
    static final String ADMIN_PASSWORD = "PANORAGATE_BOOTSTRAP_ADMIN_PASSWORD";
    static final String LOCK = "credential-key.lock";
    private static final String INSTANCE = "instance-id";
    private static final String INSTALL_MARKER = ".panoragate-instance-id";
    private static final List<String> DATA_DIRECTORIES = List.of("mysql", "redis", "platform", "logs");

    private DeploymentSecrets() { }

    static boolean initialize(Path root, int appUid) throws IOException {
        SecretFiles.requireDirectory(root);
        Path initLock = root.resolve(".panoragate-init.lock");
        try { SecretFiles.writeNew(initLock, "", -1); }
        catch (FileAlreadyExistsException alreadyCreated) { SecretFiles.requireFile(initLock); }
        try (var ignored = KeyLifecycleLock.acquire(initLock, false)) {
            Path secrets = root.resolve("secrets");
            Path marker = root.resolve(INSTALL_MARKER);
            if (SecretFiles.exists(secrets)) {
                validate(root, appUid);
                String id = SecretFiles.read(secrets.resolve(INSTANCE));
                if (SecretFiles.exists(marker)) {
                    if (!id.equals(SecretFiles.read(marker))) throw new KeyManagementException("Deployment marker and secret instance ID disagree");
                } else {
                    // Safe repair only from an already complete secret set; never generate new keys.
                    SecretFiles.writeNew(marker, id, -1);
                    SecretFiles.syncDirectory(root);
                }
                if (SecretFiles.exists(secrets.resolve("rotation.pending")) || SecretFiles.exists(secrets.resolve("rotation.completed"))) {
                    throw new KeyManagementException("Finish the interrupted credential key rotation before normal deployment operations");
                }
                return false;
            }
            if (SecretFiles.exists(marker)) refuseExistingData();
            rejectInterruptedInitialization(root);
            requireFreshData(root);
            prepareData(root, appUid);
            Path staged = SecretFiles.temporaryDirectory(root, ".secrets-init-");
            Path server = staged.resolve("server");
            Path mysql = staged.resolve("mysql");
            Path redis = staged.resolve("redis");
            Path archive = staged.resolve("archive");
            SecretFiles.directory(server, appUid);
            SecretFiles.directory(mysql, -1);
            SecretFiles.directory(redis, appUid);
            SecretFiles.directory(archive, -1);
            String dbPassword = SecretFiles.randomHex(32);
            String redisPassword = SecretFiles.randomHex(32);
            SecretFiles.writeNew(server.resolve(MASTER), SecretFiles.randomBase64(16), appUid);
            SecretFiles.writeNew(server.resolve(TOKEN), SecretFiles.randomBase64(64), appUid);
            SecretFiles.writeNew(server.resolve(DB_PASSWORD), dbPassword, appUid);
            SecretFiles.writeNew(server.resolve(REDIS_PASSWORD), redisPassword, appUid);
            SecretFiles.writeNew(server.resolve(ADMIN_PASSWORD), "Pg!" + SecretFiles.randomHex(24), appUid);
            SecretFiles.writeNew(mysql.resolve("app-password"), dbPassword, -1);
            SecretFiles.writeNew(mysql.resolve("root-password"), SecretFiles.randomHex(32), -1);
            SecretFiles.writeNew(redis.resolve("password"), redisPassword, appUid);
            SecretFiles.writeNew(redis.resolve("redis.conf"), redisConfig(redisPassword), appUid);
            SecretFiles.writeNew(staged.resolve(LOCK), "", appUid);
            String instanceId = UUID.randomUUID().toString();
            SecretFiles.writeNew(staged.resolve(INSTANCE), instanceId, -1);
            for (Path directory : List.of(server, mysql, redis, archive, staged)) SecretFiles.syncDirectory(directory);
            // The marker outside secrets prevents accidental regeneration even if the entire secret
            // directory is lost before the first database boot. A crash here fails closed.
            SecretFiles.writeNew(marker, instanceId, -1);
            SecretFiles.syncDirectory(root);
            SecretFiles.publish(staged, secrets, false);
            validate(root, appUid);
            return true;
        }
    }

    static void validate(Path root, int appUid) throws IOException {
        SecretFiles.requireDirectory(root);
        Path secrets = root.resolve("secrets");
        SecretFiles.requireDirectory(secrets);
        CredentialKeyStore.requireKeyId(SecretFiles.read(secrets.resolve(INSTANCE)));
        SecretFiles.requireFile(secrets.resolve(LOCK));
        Path server = secrets.resolve("server");
        Path mysql = secrets.resolve("mysql");
        Path redis = secrets.resolve("redis");
        for (Path directory : List.of(server, mysql, redis, secrets.resolve("archive"))) SecretFiles.requireDirectory(directory);
        new AccountCrypto(SecretFiles.read(server.resolve(MASTER)));
        if (SecretFiles.read(server.resolve(TOKEN)).getBytes(java.nio.charset.StandardCharsets.UTF_8).length < 32) {
            throw new KeyManagementException("Invalid token signing secret; recover or rotate it explicitly");
        }
        SecretFiles.read(mysql.resolve("root-password"));
        String db = SecretFiles.read(server.resolve(DB_PASSWORD));
        String rp = SecretFiles.read(server.resolve(REDIS_PASSWORD));
        if (!db.equals(SecretFiles.read(mysql.resolve("app-password"))) || !rp.equals(SecretFiles.read(redis.resolve("password")))) {
            throw new KeyManagementException("Database or Redis password files disagree; restore the deployment configuration");
        }
        SecretFiles.requireFile(redis.resolve("redis.conf"));
        if (!redisConfig(rp).equals(Files.readString(redis.resolve("redis.conf")))) {
            throw new KeyManagementException("Redis configuration does not match its password file");
        }
        if (SecretFiles.exists(server.resolve(ADMIN_PASSWORD))) SecretFiles.read(server.resolve(ADMIN_PASSWORD));
        SecretFiles.requireDirectory(root.resolve("data"));
        // MySQL changes its own data directory owner/permissions at first boot. Only require a real directory.
        if (!Files.isDirectory(root.resolve("data/mysql"), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            throw new KeyManagementException("Existing deployment MySQL data directory is missing; restore it rather than reinitializing keys");
        }
        for (String name : List.of("redis", "platform", "logs")) SecretFiles.requireDirectory(root.resolve("data").resolve(name));
        SecretFiles.requireDirectory(root.resolve("recordings"));
        SecretFiles.requireOwner(secrets.resolve(LOCK), appUid);
        for (Path owned : List.of(server, redis, redis.resolve("password"), redis.resolve("redis.conf"),
                root.resolve("recordings"), root.resolve("data/redis"), root.resolve("data/platform"), root.resolve("data/logs"))) {
            SecretFiles.requireOwner(owned, appUid);
        }
        for (String name : List.of(MASTER, TOKEN, DB_PASSWORD, REDIS_PASSWORD, ADMIN_PASSWORD)) {
            Path file = server.resolve(name);
            if (SecretFiles.exists(file)) SecretFiles.requireOwner(file, appUid);
        }
    }

    private static void rejectInterruptedInitialization(Path root) throws IOException {
        try (var entries = Files.newDirectoryStream(root, ".secrets-init-*")) {
            if (entries.iterator().hasNext()) throw new KeyManagementException("An interrupted initialization exists; preserve and inspect its private staging directory before retrying");
        }
    }

    private static void requireFreshData(Path root) throws IOException {
        Path data = root.resolve("data");
        if (SecretFiles.exists(data)) {
            SecretFiles.requireDirectory(data);
            try (var entries = Files.newDirectoryStream(data)) {
                for (Path entry : entries) {
                    if (!DATA_DIRECTORIES.contains(entry.getFileName().toString())) refuseExistingData();
                    requireEmpty(entry);
                }
            }
        }
        Path recordings = root.resolve("recordings");
        if (SecretFiles.exists(recordings)) requireEmpty(recordings);
    }
    private static void requireEmpty(Path path) throws IOException {
        SecretFiles.requireDirectory(path);
        try (var entries = Files.newDirectoryStream(path)) {
            if (entries.iterator().hasNext()) refuseExistingData();
        }
    }
    private static void refuseExistingData() {
        throw new KeyManagementException("Deployment data already exists but its secrets are missing; restore the original secrets, do not initialize new keys");
    }
    private static void prepareData(Path root, int appUid) throws IOException {
        Path data = root.resolve("data");
        if (!SecretFiles.exists(data)) SecretFiles.directory(data, -1);
        for (String name : DATA_DIRECTORIES) {
            Path dir = data.resolve(name);
            int owner = name.equals("mysql") ? -1 : appUid;
            if (!SecretFiles.exists(dir)) SecretFiles.directory(dir, owner);
            else SecretFiles.owner(dir, owner);
        }
        Path recordings = root.resolve("recordings");
        if (!SecretFiles.exists(recordings)) SecretFiles.directory(recordings, appUid);
        else SecretFiles.owner(recordings, appUid);
        SecretFiles.syncDirectory(data);
        SecretFiles.syncDirectory(root);
    }
    private static String redisConfig(String password) {
        // The generated hexadecimal password is safe as a literal Redis configuration token.
        return "bind 0.0.0.0\nprotected-mode yes\nport 6379\ndir /data\nappendonly yes\nappendfsync everysec\nrequirepass " + password + "\n";
    }
}
