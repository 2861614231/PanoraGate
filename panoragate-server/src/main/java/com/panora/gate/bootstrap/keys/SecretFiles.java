package com.panora.gate.bootstrap.keys;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;

/** Private deployment files. All published keys are written once or atomically replaced, never logged. */
final class SecretFiles {
    private static final SecureRandom RANDOM = new SecureRandom();
    private SecretFiles() { }

    static String randomBase64(int bytes) {
        byte[] value = new byte[bytes];
        RANDOM.nextBytes(value);
        try { return Base64.getEncoder().encodeToString(value); }
        finally { Arrays.fill(value, (byte) 0); }
    }
    static String randomHex(int bytes) {
        byte[] value = new byte[bytes];
        RANDOM.nextBytes(value);
        try { return HexFormat.of().formatHex(value); }
        finally { Arrays.fill(value, (byte) 0); }
    }
    static boolean exists(Path path) { return Files.exists(path, LinkOption.NOFOLLOW_LINKS); }
    static boolean posix(Path path) { return Files.getFileAttributeView(path, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS) != null; }

    static void requireDirectory(Path path) throws IOException {
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) throw new KeyManagementException("Expected a real deployment directory");
        requirePrivatePermissions(path);
    }
    static void requireFile(Path path) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new KeyManagementException("A required secret or state file is missing or invalid");
        requirePrivatePermissions(path);
    }
    private static void requirePrivatePermissions(Path path) throws IOException {
        if (posix(path) && Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS).stream()
                .anyMatch(permission -> permission.name().startsWith("GROUP_") || permission.name().startsWith("OTHERS_"))) {
            throw new KeyManagementException("Secret paths must have owner-only permissions (directories 0700, files 0600)");
        }
    }

    static String read(Path path) throws IOException {
        requireFile(path);
        if (Files.size(path) > 4096) throw new KeyManagementException("Secret or state file is too large");
        String value = Files.readString(path, StandardCharsets.UTF_8).strip();
        if (value.isBlank() || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
            throw new KeyManagementException("Secret or state file must contain one nonempty value");
        }
        return value;
    }
    static void directory(Path path, int uid) throws IOException {
        if (posix(path.getParent())) {
            Files.createDirectory(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        } else Files.createDirectory(path);
        owner(path, uid);
    }
    static Path temporaryDirectory(Path parent, String prefix) throws IOException {
        return posix(parent) ? Files.createTempDirectory(parent, prefix,
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
                : Files.createTempDirectory(parent, prefix);
    }
    static void writeNew(Path path, String value, int uid) throws IOException {
        if (posix(path.getParent())) {
            Files.createFile(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        } else Files.createFile(path);
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            var buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) channel.write(buffer);
            owner(path, uid);
            channel.force(true);
        } finally { Arrays.fill(bytes, (byte) 0); }
    }
    static void requireOwner(Path path, int uid) throws IOException {
        if (uid < 0) return;
        if (((Number) Files.getAttribute(path, "unix:uid", LinkOption.NOFOLLOW_LINKS)).intValue() != uid
                || ((Number) Files.getAttribute(path, "unix:gid", LinkOption.NOFOLLOW_LINKS)).intValue() != uid) {
            throw new KeyManagementException("Deployment file ownership does not match the expected container UID/GID; restore ownership before retrying");
        }
    }
    static void owner(Path path, int uid) throws IOException {
        // uid < 0 is used by portable, synthetic unit tests. Production commands run on Linux.
        if (uid < 0) return;
        Files.setAttribute(path, "unix:gid", uid, LinkOption.NOFOLLOW_LINKS);
        Files.setAttribute(path, "unix:uid", uid, LinkOption.NOFOLLOW_LINKS);
    }
    static void syncDirectory(Path directory) throws IOException {
        if (posix(directory)) {
            try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) { channel.force(true); }
        }
    }
    static void publish(Path source, Path target, boolean replace) throws IOException {
        if (!replace && exists(target)) throw new KeyManagementException("Refusing to overwrite existing deployment state");
        if (replace) Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        else Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
        syncDirectory(target.getParent());
        if (!target.getParent().equals(source.getParent())) syncDirectory(source.getParent());
    }
    static void replace(Path stagingDirectory, Path target, String value, int uid) throws IOException {
        requireFile(target);
        Path staged = stagingDirectory.resolve(".replacement-" + java.util.UUID.randomUUID());
        writeNew(staged, value, uid);
        publish(staged, target, true);
    }
}
