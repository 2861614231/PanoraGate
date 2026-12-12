package com.panora.gate.fortress.protocol.rdp;

import com.monitoring.fortress.protocol.rdp.FreeRdpNative;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class FreeRdpNativeLibrary {

    private static final List<String> WINDOWS_LIBRARIES = List.of(
            "libcrypto-57.dll",
            "libssl-60.dll",
            "libwinpthread-1.dll",
            "libgcc_s_seh-1.dll",
            "libwinpr3.dll",
            "libfreerdp3.dll",
            "libfreerdp-client3.dll",
            "smart-rdp-jni.dll"
    );
    private static final String WINDOWS_RESOURCE_DIRECTORY = "/native/windows-x86_64/";
    private static final String LINUX_X86_64_RESOURCE_DIRECTORY = "/native/linux-x86_64/";
    private static final String LINUX_AARCH64_RESOURCE_DIRECTORY = "/native/linux-aarch64/";
    private static final String LINUX_LIBRARY_MANIFEST = "native-libraries.list";
    private static final String WINDOWS_MAIN_LIBRARY = "smart-rdp-jni.dll";
    private static final String LINUX_MAIN_LIBRARY = "libsmart-rdp-jni.so";

    /**
     * OpenSSL 3.x 把 MD4 放进了 legacy provider，而 NTLM/CredSSP（RDP 的 NLA）需要 MD4。
     * 随包分发的 libcrypto.so.3 编译期把 provider 目录写死成了构建机的路径
     * （Ubuntu 上是 /usr/lib/&lt;triple&gt;/ossl-modules），在 openEuler/麒麟/UOS 等系统上不存在，
     * 导致「有 libcrypto 却拿不到 MD4」，NLA 握手直接失败。
     * 因此这里把该模块与原生库一起解压到同一个目录，由 JNI 侧按「同目录绝对路径」
     * 显式激活（先 default、后 legacy，顺序原因见 smart_rdp_jni.cpp）。
     * 它只解压，不做 System.load —— provider 模块由 OpenSSL 自己 dlopen。
     * Windows 走系统 SSPI，不需要这个模块。
     */
    private static final List<String> LINUX_OPENSSL_PROVIDER_MODULES = List.of("legacy.so");

    private static boolean loaded;
    private static String attemptedLocation;
    private static String loadError;

    private FreeRdpNativeLibrary() {
    }

    static synchronized String readinessError(String configuredLibrary) {
        if (loaded) return null;
        String location = configuredLibrary == null ? "" : configuredLibrary.trim();
        if (attemptedLocation != null && attemptedLocation.equals(location)) return loadError;
        attemptedLocation = location;
        try {
            Platform platform = currentPlatform();
            if (location.isEmpty()) loadBundledLibraries(platform);
            else loadExternalLibrary(Path.of(location), platform);
            String version = FreeRdpNative.nativeVersion();
            if (version == null || !version.startsWith("3.")) {
                throw new IOException("FreeRDP 原生库版本不兼容: " + version);
            }
            loaded = true;
            loadError = null;
        } catch (Throwable e) {
            loadError = "RDP JNI 原生库加载失败: " + concise(e);
        }
        return loadError;
    }

    private static void loadBundledLibraries(Platform platform) throws IOException {
        if (platform == Platform.WINDOWS_X86_64) {
            loadBundledLibraries(WINDOWS_RESOURCE_DIRECTORY, WINDOWS_LIBRARIES, List.of(),
                    WINDOWS_MAIN_LIBRARY);
            return;
        }
        String resourceDirectory = platform == Platform.LINUX_AARCH64
                ? LINUX_AARCH64_RESOURCE_DIRECTORY : LINUX_X86_64_RESOURCE_DIRECTORY;
        List<String> libraries = readLibraryManifest(resourceDirectory + LINUX_LIBRARY_MANIFEST);
        if (!libraries.contains(LINUX_MAIN_LIBRARY)) {
            throw new IOException("Linux 原生库清单缺少 " + LINUX_MAIN_LIBRARY);
        }
        loadBundledLibraries(resourceDirectory, libraries, LINUX_OPENSSL_PROVIDER_MODULES,
                LINUX_MAIN_LIBRARY);
    }

    private static void loadBundledLibraries(String resourceDirectory, List<String> libraries,
                                             List<String> providerModules, String mainLibrary)
            throws IOException {
        Path directory = Files.createTempDirectory("smart-rdp-native-").toAbsolutePath();
        directory.toFile().deleteOnExit();
        for (String name : libraries) {
            extract(resourceDirectory, directory, name, true);
        }
        // provider 模块只解压到同一目录，交给 OpenSSL 自己加载；不参与 System.load 顺序。
        for (String name : providerModules) {
            extract(resourceDirectory, directory, name, true);
        }
        loadInOrder(directory, libraries, directory.resolve(mainLibrary), mainLibrary);
    }

    private static void extract(String resourceDirectory, Path directory, String name,
                                boolean required) throws IOException {
        validateLibraryName(name);
        Path target = directory.resolve(name);
        String resource = resourceDirectory + name;
        try (InputStream input = FreeRdpNativeLibrary.class.getResourceAsStream(resource)) {
            if (input == null) {
                if (required) throw new IOException("JAR 中缺少 " + resource);
                return;
            }
            Files.copy(input, target, StandardCopyOption.REPLACE_EXISTING);
        }
        target.toFile().deleteOnExit();
    }

    private static void loadExternalLibrary(Path library, Platform platform) throws IOException {
        Path absolute = library.toAbsolutePath().normalize();
        if (!absolute.isAbsolute() || !Files.isRegularFile(absolute)) {
            throw new IOException("原生库不存在: " + absolute);
        }
        String expectedName = platform == Platform.WINDOWS_X86_64
                ? WINDOWS_MAIN_LIBRARY : LINUX_MAIN_LIBRARY;
        if (!expectedName.equalsIgnoreCase(absolute.getFileName().toString())) {
            throw new IOException("native-library 必须指向 " + expectedName);
        }
        if (platform == Platform.WINDOWS_X86_64) {
            loadInOrder(absolute.getParent(), WINDOWS_LIBRARIES, absolute, expectedName);
        } else {
            System.load(absolute.toString());
        }
    }

    private static void loadInOrder(Path directory, List<String> libraries, Path mainLibrary,
                                    String mainLibraryName) throws IOException {
        for (String name : libraries) {
            Path library = mainLibraryName.equals(name) ? mainLibrary : directory.resolve(name);
            if (!Files.isRegularFile(library)) throw new IOException("缺少依赖库: " + library);
            System.load(library.toAbsolutePath().toString());
        }
    }

    private static List<String> readLibraryManifest(String resource) throws IOException {
        try (InputStream input = FreeRdpNativeLibrary.class.getResourceAsStream(resource)) {
            if (input == null) throw new IOException("JAR 中缺少 " + resource);
            List<String> libraries = new ArrayList<>();
            for (String line : new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
                    .split("\\R")) {
                String name = line.trim();
                if (!name.isEmpty() && !name.startsWith("#")) libraries.add(name);
            }
            if (libraries.isEmpty()) throw new IOException("原生库清单为空: " + resource);
            return libraries;
        }
    }

    private static void validateLibraryName(String name) throws IOException {
        if (name.isBlank() || !Path.of(name).getFileName().toString().equals(name)) {
            throw new IOException("原生库清单包含非法文件名: " + name);
        }
    }

    private static Platform currentPlatform() throws IOException {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        boolean x86_64 = arch.equals("amd64") || arch.equals("x86_64");
        boolean aarch64 = arch.equals("aarch64") || arch.equals("arm64");
        if (os.contains("win") && x86_64) return Platform.WINDOWS_X86_64;
        if (os.contains("linux") && x86_64) return Platform.LINUX_X86_64;
        if (os.contains("linux") && aarch64) return Platform.LINUX_AARCH64;
        throw new IOException("当前不支持的 RDP JNI 平台: " + os + " / " + arch);
    }

    private static String concise(Throwable error) {
        String message = error.getMessage();
        if (message == null || message.isBlank()) message = error.getClass().getSimpleName();
        return message.length() > 320 ? message.substring(0, 320) : message;
    }

    private enum Platform {
        WINDOWS_X86_64,
        LINUX_X86_64,
        LINUX_AARCH64
    }
}
