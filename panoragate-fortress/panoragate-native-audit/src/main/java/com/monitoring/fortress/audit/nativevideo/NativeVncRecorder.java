package com.monitoring.fortress.audit.nativevideo;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/** Thin JNI binding. run() blocks its Java worker thread; no pixel arrays cross JNI. */
public final class NativeVncRecorder implements AutoCloseable {
    private static boolean loaded;
    private static boolean dependenciesLoaded;
    private final ReentrantReadWriteLock lifecycle = new ReentrantReadWriteLock();
    private long handle;

    public static synchronized void load() throws IOException {
        if (loaded) return;
        String platform = platform();
        try {
            if (platform.equals("windows-x86_64") && !dependenciesLoaded) {
                Path dependencies = Files.createTempDirectory("vnc-audit-ffmpeg-");
                for (String name : new String[]{"libwinpthread-1.dll", "avutil-60.dll", "swresample-6.dll", "avcodec-62.dll", "avformat-62.dll", "swscale-9.dll"}) {
                    String resource = "/org/bytedeco/ffmpeg/windows-x86_64-gpl/" + name;
                    try (InputStream input = NativeVncRecorder.class.getResourceAsStream(resource)) {
                        if (input == null) throw new IOException("Missing FFmpeg dependency: " + resource);
                        Path library = dependencies.resolve(name);
                        Files.copy(input, library);
                        System.load(library.toAbsolutePath().toString());
                    }
                }
                dependenciesLoaded = true;
            }
            String explicit = System.getProperty("fortress.audit.native-library", "");
            if (!explicit.isBlank()) System.load(Path.of(explicit).toAbsolutePath().toString());
            else if (platform.startsWith("linux-")) NativeAuditLibraries.loadLinux(platform);
            else {
                String name = System.mapLibraryName("smart-vnc-audit");
                try (InputStream input = NativeVncRecorder.class.getResourceAsStream("/native/" + platform + "/" + name)) {
                    if (input == null) throw new IOException("Missing VNC JNI library for " + platform + "; build native-audit and set -Dfortress.audit.native-library=<path>");
                    Path library = Files.createTempDirectory("vnc-audit-jni-").resolve(name);
                    Files.copy(input, library, StandardCopyOption.REPLACE_EXISTING);
                    System.load(library.toAbsolutePath().toString());
                }
            }
            if (abiVersion() != 2) throw new IOException("Unsupported audit recorder JNI ABI; rebuild native-audit for commit-driven VFR and duration verification (ABI 2)");
            loaded = true;
        } catch (LinkageError error) { throw new IOException("Cannot load VNC recording library: " + error.getMessage(), error); }
    }

    private static String platform() throws IOException {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        String cpu = switch (arch) { case "amd64", "x86_64" -> "x86_64"; case "aarch64", "arm64" -> "aarch64"; default -> throw new IOException("Unsupported CPU: " + arch); };
        if (os.contains("win")) return "windows-" + cpu;
        if (os.contains("linux")) return "linux-" + cpu;
        throw new IOException("Unsupported OS: " + os);
    }

    /** Reject a pre-SMRG native library before allowing a mandatory RDP recording. */
    public static void requireRdpSupport() throws IOException {
        load();
        try {
            int version = rdpAbiVersion();
            if (version != 1 && version != 2) throw new IOException("Unsupported RDP recorder JNI ABI");
        } catch (LinkageError error) {
            throw new IOException("RDP recording requires an updated native-audit library with SMRG support", error);
        }
    }

    static void requireRdpFixedRateSupport() throws IOException {
        requireRdpSupport();
        if (rdpAbiVersion() < 2) throw new IOException("Fixed-rate RDP recording requires an updated native-audit library");
    }

    static long[] verifyFixedRate(Path video, long expectedFrames, int fps) throws IOException {
        requireRdpFixedRateSupport();
        return verifyFixedRateNative(video.toAbsolutePath().toString(), expectedFrames, fps);
    }

    public NativeVncRecorder(Path source, Path output, int fps, int bitrateKbps, String encoder) throws IOException {
        load();
        handle = open(source.toAbsolutePath().toString(), output.toAbsolutePath().toString(), fps, bitrateKbps, encoder);
        if (handle == 0) throw new IOException("Cannot create VNC recording task");
    }

    public void run() throws IOException {
        lifecycle.readLock().lock();
        try { requireOpen(); runNative(handle); }
        finally { lifecycle.readLock().unlock(); }
    }
    /** [decoded frames, last PTS microseconds, width, height, duration microseconds].
     * Full decode verifies positive durations and continuous coverage from zero before archive. */
    public static long[] verify(Path video, long expectedFrames) throws IOException {
        load();
        return verifyNative(video.toAbsolutePath().toString(), expectedFrames);
    }
    /** [records processed, timestamp microseconds, output frames, state]. */
    public long[] getProgress() {
        lifecycle.readLock().lock();
        try { requireOpen(); return progressNative(handle); }
        finally { lifecycle.readLock().unlock(); }
    }
    public void cancel() {
        lifecycle.readLock().lock();
        try { if (handle != 0) cancelNative(handle); }
        finally { lifecycle.readLock().unlock(); }
    }
    private void requireOpen() { if (handle == 0) throw new IllegalStateException("VNC recording task closed"); }
    @Override public void close() {
        lifecycle.writeLock().lock();
        try { if (handle != 0) { closeNative(handle); handle = 0; } }
        finally { lifecycle.writeLock().unlock(); }
    }
    private static native int abiVersion();
    private static native int rdpAbiVersion();
    private static native long[] verifyNative(String path, long expectedFrames) throws IOException;
    private static native long[] verifyFixedRateNative(String path, long expectedFrames, int fps) throws IOException;
    private static native long open(String source, String output, int fps, int bitrateKbps, String encoder) throws IOException;
    private static native void runNative(long handle) throws IOException;
    private static native long[] progressNative(long handle);
    private static native void cancelNative(long handle);
    private static native void closeNative(long handle);
}
