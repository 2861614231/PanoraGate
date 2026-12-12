package com.panora.gate.bootstrap.keys;

import com.panora.gate.fortress.account.AccountCrypto;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Set;
import java.util.UUID;

/** Offline only. The pending journal survives a crash between the database commit and key-file switch. */
final class CredentialKeyRotation {
    private static final String PENDING = "rotation.pending";
    private static final String COMPLETED = "rotation.completed";
    private static final Set<String> JOURNAL_FILES = Set.of("old-id", "new-id", "old-key", "new-key");
    @FunctionalInterface interface ConnectionFactory { Connection open() throws SQLException; }
    record Result(String oldId, String newId, int accountCount, boolean resumed) { }
    private record Pending(String oldId, String newId, String oldKey, String newKey) {
        @Override public String toString() { return "PendingRotation[redacted]"; }
    }

    private CredentialKeyRotation() { }

    static Result rotate(Path root, int appUid, ConnectionFactory connections) throws IOException, SQLException {
        SecretFiles.requireDirectory(root);
        Path secrets = root.resolve("secrets");
        SecretFiles.requireDirectory(secrets);
        try (var ignored = KeyLifecycleLock.acquire(secrets.resolve(DeploymentSecrets.LOCK), false)) {
            DeploymentSecrets.validate(root, appUid);
            Path activeFile = secrets.resolve("server").resolve(DeploymentSecrets.MASTER);
            Path pendingDir = secrets.resolve(PENDING);
            Path completedDir = secrets.resolve(COMPLETED);
            String active = SecretFiles.read(activeFile);
            try (Connection connection = connections.open()) {
                if (SecretFiles.exists(completedDir)) {
                    if (SecretFiles.exists(pendingDir)) throw new KeyManagementException("Conflicting rotation journals; inspect protected deployment state");
                    String currentId = CredentialKeyStore.requireBoundKey(connection, new AccountCrypto(active));
                    cleanCompleted(completedDir);
                    return new Result(null, currentId, -1, true);
                }
                boolean resumed = SecretFiles.exists(pendingDir);
                Pending pending;
                if (resumed) {
                    pending = readPending(pendingDir);
                } else {
                    rejectInterruptedStaging(secrets);
                    String oldId = CredentialKeyStore.requireBoundKey(connection, new AccountCrypto(active));
                    pending = new Pending(oldId, UUID.randomUUID().toString(), active, SecretFiles.randomBase64(16));
                    if (same(pending.oldKey(), pending.newKey())) throw new KeyManagementException("New master key must differ from the current key");
                    prepareJournal(secrets, pendingDir, pending);
                }
                if (!same(active, pending.oldKey()) && !same(active, pending.newKey())) {
                    throw new KeyManagementException("Active master key is unrelated to the pending rotation; restore a consistent secret set");
                }
                // Persist the old key before any database mutation; copy it to independent offline backup storage too.
                archiveOldKey(secrets.resolve("archive"), pending);
                var result = CredentialKeyStore.rotateOrResume(connection, pending.oldId(), new AccountCrypto(pending.oldKey()),
                        pending.newId(), new AccountCrypto(pending.newKey()));
                if (!pending.newId().equals(CredentialKeyStore.requireBoundKey(connection, new AccountCrypto(pending.newKey())))) {
                    throw new KeyManagementException("Database rotation verification failed; keep the pending journal and retry offline");
                }
                if (!same(active, pending.newKey())) SecretFiles.replace(pendingDir, activeFile, pending.newKey(), appUid);
                // Atomic rename separates a completed rotation from cleanup. Never delete the recovery journal
                // before the DB and the active key file are both durable and the old key is archived.
                SecretFiles.publish(pendingDir, completedDir, false);
                cleanCompleted(completedDir);
                return new Result(pending.oldId(), pending.newId(), result.accountCount(), resumed || result.alreadyCommitted());
            }
        }
    }

    static void rotateToken(Path root, int appUid) throws IOException {
        SecretFiles.requireDirectory(root);
        Path secrets = root.resolve("secrets");
        SecretFiles.requireDirectory(secrets);
        try (var ignored = KeyLifecycleLock.acquire(secrets.resolve(DeploymentSecrets.LOCK), false)) {
            DeploymentSecrets.validate(root, appUid);
            if (SecretFiles.exists(secrets.resolve(PENDING)) || SecretFiles.exists(secrets.resolve(COMPLETED))) {
                throw new KeyManagementException("Finish the pending credential key rotation before other maintenance");
            }
            SecretFiles.replace(secrets, secrets.resolve("server").resolve(DeploymentSecrets.TOKEN), SecretFiles.randomBase64(64), appUid);
        }
    }

    private static Pending readPending(Path directory) throws IOException {
        SecretFiles.requireDirectory(directory);
        Pending value = new Pending(CredentialKeyStore.requireKeyId(SecretFiles.read(directory.resolve("old-id"))),
                CredentialKeyStore.requireKeyId(SecretFiles.read(directory.resolve("new-id"))),
                SecretFiles.read(directory.resolve("old-key")), SecretFiles.read(directory.resolve("new-key")));
        if (value.oldId().equals(value.newId()) || same(value.oldKey(), value.newKey())) throw new KeyManagementException("Invalid pending rotation journal");
        new AccountCrypto(value.oldKey());
        new AccountCrypto(value.newKey());
        return value;
    }
    private static void prepareJournal(Path secrets, Path pendingDir, Pending value) throws IOException {
        Path stage = SecretFiles.temporaryDirectory(secrets, ".rotation-stage-");
        SecretFiles.writeNew(stage.resolve("old-id"), value.oldId(), -1);
        SecretFiles.writeNew(stage.resolve("new-id"), value.newId(), -1);
        SecretFiles.writeNew(stage.resolve("old-key"), value.oldKey(), -1);
        SecretFiles.writeNew(stage.resolve("new-key"), value.newKey(), -1);
        SecretFiles.syncDirectory(stage);
        SecretFiles.publish(stage, pendingDir, false);
    }
    private static void rejectInterruptedStaging(Path secrets) throws IOException {
        try (var entries = Files.newDirectoryStream(secrets, ".rotation-stage-*")) {
            if (entries.iterator().hasNext()) throw new KeyManagementException("An interrupted rotation staging directory exists; preserve and inspect it before retrying");
        }
    }
    private static void archiveOldKey(Path archive, Pending value) throws IOException {
        SecretFiles.requireDirectory(archive);
        Path target = archive.resolve(value.oldId() + ".key");
        if (SecretFiles.exists(target)) {
            if (!same(SecretFiles.read(target), value.oldKey())) throw new KeyManagementException("Existing key archive disagrees with the pending rotation");
            return;
        }
        Path stage = archive.resolve(".archive-" + UUID.randomUUID());
        SecretFiles.writeNew(stage, value.oldKey(), -1);
        SecretFiles.publish(stage, target, false);
    }
    private static void cleanCompleted(Path completed) throws IOException {
        SecretFiles.requireDirectory(completed);
        try (var entries = Files.newDirectoryStream(completed)) {
            for (Path entry : entries) {
                String name = entry.getFileName().toString();
                if (!JOURNAL_FILES.contains(name) && !name.matches("\\.replacement-[0-9a-f-]{36}")) {
                    throw new KeyManagementException("Unexpected file in completed rotation journal; leave it for operator inspection");
                }
                SecretFiles.requireFile(entry);
                Files.delete(entry);
            }
        }
        Files.delete(completed);
        SecretFiles.syncDirectory(completed.getParent());
    }
    private static boolean same(String left, String right) {
        byte[] l = left.getBytes(StandardCharsets.UTF_8), r = right.getBytes(StandardCharsets.UTF_8);
        try { return MessageDigest.isEqual(l, r); }
        finally { java.util.Arrays.fill(l, (byte)0); java.util.Arrays.fill(r, (byte)0); }
    }
}
