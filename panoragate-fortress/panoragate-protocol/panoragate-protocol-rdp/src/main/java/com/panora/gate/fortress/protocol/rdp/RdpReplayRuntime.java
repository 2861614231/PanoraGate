package com.panora.gate.fortress.protocol.rdp;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A private, independently versioned runtime for the offline replay child process, never loaded into the JVM. */
final class RdpReplayRuntime implements AutoCloseable {
    private static final String RESOURCE_ROOT = "/native/rdp-replay/";
    private static final String FILES_MANIFEST = "runtime-files.list";
    private static final String CHECKSUM_MANIFEST = "runtime-files.sha256";
    private static final int MAX_MANIFEST_BYTES = 64 * 1024;
    private static final int MAX_FILES = 128;
    private static final Pattern FILE_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._+\\-]{0,254}");
    private static final Pattern CHECKSUM_LINE = Pattern.compile("([a-fA-F0-9]{64})[ \\t]+\\*?([^ \\t]+)");
    private static final Pattern WINDOWS_DEVICE = Pattern.compile("(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\\..*)?");

    @FunctionalInterface
    interface Resources {
        InputStream open(String resource) throws IOException;
    }

    enum Platform {
        WINDOWS_X86_64("windows-x86_64", "panoragate-rdp-replay.exe", true),
        LINUX_X86_64("linux-x86_64", "panoragate-rdp-replay", false),
        LINUX_AARCH64("linux-aarch64", "panoragate-rdp-replay", false);

        private final String directory;
        private final String executable;
        private final boolean windows;

        Platform(String directory, String executable, boolean windows) {
            this.directory = directory;
            this.executable = executable;
            this.windows = windows;
        }

        static Platform select(String osName, String architecture) throws IOException {
            String os = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
            String arch = architecture == null ? "" : architecture.toLowerCase(Locale.ROOT);
            boolean x64 = arch.equals("amd64") || arch.equals("x86_64");
            if (os.startsWith("windows") && x64) return WINDOWS_X86_64;
            if (os.equals("linux") && x64) return LINUX_X86_64;
            if (os.equals("linux") && (arch.equals("aarch64") || arch.equals("arm64"))) return LINUX_AARCH64;
            throw new IOException("当前不支持的 RDP 离线回放平台: " + os + " / " + arch);
        }
    }

    private final Path executable;
    private final Path directory;
    private final Platform platform;
    private final boolean bundled;
    private boolean closed;

    private RdpReplayRuntime(Path executable, Platform platform, boolean bundled) {
        this.executable = executable;
        this.directory = executable.getParent();
        this.platform = platform;
        this.bundled = bundled;
    }

    static RdpReplayRuntime resolve(String configuredExecutable) throws IOException {
        Platform platform = Platform.select(System.getProperty("os.name"), System.getProperty("os.arch"));
        return resolve(configuredExecutable, platform, resource -> {
            InputStream bundled = RdpReplayRuntime.class.getResourceAsStream(resource);
            // Shared FreeRDP/WinPR libraries live in the adjacent Web JNI bundle.
            // The replay SHA-256 manifest still verifies every extracted file.
            return bundled != null ? bundled : RdpReplayRuntime.class.getResourceAsStream(
                    resource.replace(RESOURCE_ROOT, "/native/"));
        }, null);
    }

    /** Package-private injection keeps extraction and platform routing testable without running native code. */
    static RdpReplayRuntime resolve(String configuredExecutable, Platform platform, Resources resources,
                                         Path temporaryParent) throws IOException {
        Objects.requireNonNull(platform);
        String configured = configuredExecutable == null ? "" : configuredExecutable.trim();
        if (!configured.isEmpty()) {
            Path path = Path.of(configured);
            if (!path.isAbsolute() || !Files.isRegularFile(path) || !Files.isExecutable(path)) {
                throw new IOException("RDP replay-executable 必须是存在且可执行的绝对路径");
            }
            return new RdpReplayRuntime(path.normalize(), platform, false);
        }

        String resourceDirectory = RESOURCE_ROOT + platform.directory + "/";
        List<String> files = readFiles(resources, resourceDirectory, platform.executable);
        Map<String, byte[]> checksums = readChecksums(resources, resourceDirectory, files);
        Path directory = createPrivateDirectory(temporaryParent);
        try {
            for (String name : files) {
                Path target = directory.resolve(name);
                MessageDigest digest = sha256();
                try (DigestInputStream input = new DigestInputStream(
                        requiredResource(resources, resourceDirectory + name), digest)) {
                    // No replacement: unexpected files or links in the new private directory fail closed.
                    Files.copy(input, target);
                }
                if (!MessageDigest.isEqual(checksums.get(name), digest.digest())) {
                    throw new IOException("RDP 离线回放随包文件校验失败: " + name);
                }
                if (Files.getFileAttributeView(target, PosixFileAttributeView.class) != null) {
                    Files.setPosixFilePermissions(target, PosixFilePermissions.fromString(
                            name.equals(platform.executable) ? "r-x------" : "r--------"));
                } else if (name.equals(platform.executable) && !target.toFile().setExecutable(true, true)) {
                    throw new IOException("无法设置 RDP 离线回放可执行权限");
                }
            }
            Path executable = directory.resolve(platform.executable);
            if (!Files.isExecutable(executable)) throw new IOException("随包 RDP 离线回放不可执行");
            return new RdpReplayRuntime(executable, platform, true);
        } catch (IOException | RuntimeException failure) {
            try { deleteDirectory(directory); }
            catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    Path executable() { return executable; }
    Path directory() { return directory; }
    boolean bundled() { return bundled; }

    /** Call before starting the child; the owner must not close this runtime until its process has exited. */
    synchronized ProcessBuilder prepare(ProcessBuilder builder) throws IOException {
        if (closed) throw new IOException("RDP 离线回放运行目录已释放");
        if (!bundled) return builder;
        builder.directory(directory.toFile());
        Map<String, String> environment = builder.environment();
        if (platform.windows) {
            String pathKey = environment.keySet().stream().filter(key -> key.equalsIgnoreCase("PATH"))
                    .findFirst().orElse("PATH");
            prepend(environment, pathKey, directory.toString(), ";");
        } else {
            prepend(environment, "LD_LIBRARY_PATH", directory.toString(), ":");
            if (Files.isRegularFile(directory.resolve("legacy.so"))) {
                environment.put("OPENSSL_MODULES", directory.toString());
            }
        }
        return builder;
    }

    private static void prepend(Map<String, String> environment, String key, String value, String separator) {
        String previous = environment.get(key);
        environment.put(key, previous == null || previous.isBlank() ? value : value + separator + previous);
    }

    /** External installations are never deleted. Bundled directories belong to this runtime alone. */
    @Override public synchronized void close() throws IOException {
        if (closed) return;
        if (bundled) deleteDirectory(directory);
        closed = true;
    }

    private static List<String> readFiles(Resources resources, String directory, String executable) throws IOException {
        List<String> files = new ArrayList<>();
        Set<String> portableNames = new HashSet<>();
        for (String line : readManifest(resources, directory + FILES_MANIFEST).split("\\R")) {
            String name = line.trim();
            if (name.isEmpty() || name.startsWith("#")) continue;
            validateName(name);
            if (name.equals(FILES_MANIFEST) || name.equals(CHECKSUM_MANIFEST)
                    || !portableNames.add(name.toLowerCase(Locale.ROOT))) {
                throw new IOException("RDP 离线回放清单包含重复或保留文件名: " + name);
            }
            files.add(name);
            if (files.size() > MAX_FILES) throw new IOException("RDP 离线回放文件清单过长");
        }
        if (files.isEmpty() || !files.getFirst().equals(executable)) {
            throw new IOException("RDP 离线回放清单首项必须为 " + executable);
        }
        return files;
    }

    private static Map<String, byte[]> readChecksums(Resources resources, String directory, List<String> files)
            throws IOException {
        Map<String, byte[]> checksums = new HashMap<>();
        for (String line : readManifest(resources, directory + CHECKSUM_MANIFEST).split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            Matcher matcher = CHECKSUM_LINE.matcher(trimmed);
            if (!matcher.matches()) throw new IOException("RDP 离线回放 SHA256 清单格式错误");
            String name = matcher.group(2);
            validateName(name);
            if (!files.contains(name) || checksums.putIfAbsent(name, HexFormat.of().parseHex(matcher.group(1))) != null) {
                throw new IOException("RDP 离线回放 SHA256 清单包含未知或重复文件: " + name);
            }
        }
        if (checksums.size() != files.size()) throw new IOException("RDP 离线回放 SHA256 清单未覆盖全部随包文件");
        return checksums;
    }

    private static String readManifest(Resources resources, String resource) throws IOException {
        try (InputStream input = requiredResource(resources, resource)) {
            byte[] bytes = input.readNBytes(MAX_MANIFEST_BYTES + 1);
            if (bytes.length > MAX_MANIFEST_BYTES) throw new IOException("RDP 离线回放清单超过大小限制");
            String text;
            try {
                text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            } catch (CharacterCodingException invalid) {
                throw new IOException("RDP 离线回放清单必须使用 UTF-8", invalid);
            }
            return text.startsWith("\uFEFF") ? text.substring(1) : text;
        }
    }

    private static InputStream requiredResource(Resources resources, String resource) throws IOException {
        InputStream input = resources.open(resource);
        if (input == null) {
            throw new IOException("JAR 中缺少 RDP 离线回放资源 " + resource
                    + "；请使用包含该平台回放工具的部署包，或配置 replay-executable");
        }
        return input;
    }

    private static void validateName(String name) throws IOException {
        if (!FILE_NAME.matcher(name).matches() || name.endsWith(".") || WINDOWS_DEVICE.matcher(name).matches()) {
            throw new IOException("RDP 离线回放清单包含非法文件名: " + name);
        }
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static Path createPrivateDirectory(Path parent) throws IOException {
        Path temporaryParent = parent == null ? Path.of(System.getProperty("java.io.tmpdir")) : parent;
        Path directory;
        if (Files.getFileAttributeView(temporaryParent, PosixFileAttributeView.class) != null) {
            directory = Files.createTempDirectory(temporaryParent, "panoragate-rdp-replay-",
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        } else {
            directory = Files.createTempDirectory(temporaryParent, "panoragate-rdp-replay-");
            try {
                AclFileAttributeView acl = Files.getFileAttributeView(directory, AclFileAttributeView.class);
                if (acl == null) throw new IOException("RDP 离线回放运行目录需要 POSIX 权限或 Windows ACL");
                AclEntry owner = AclEntry.newBuilder().setType(AclEntryType.ALLOW)
                        .setPrincipal(Files.getOwner(directory)).setPermissions(EnumSet.allOf(AclEntryPermission.class))
                        .setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT).build();
                acl.setAcl(List.of(owner));
            } catch (IOException | RuntimeException failure) {
                try { Files.deleteIfExists(directory); }
                catch (IOException cleanup) { failure.addSuppressed(cleanup); }
                throw failure;
            }
        }
        return directory.toAbsolutePath().normalize();
    }

    private static void deleteDirectory(Path directory) throws IOException {
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) return;
        Files.walkFileTree(directory, new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path path, IOException failure) throws IOException {
                if (failure != null) throw failure;
                Files.delete(path);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
