package com.monitoring.fortress.audit.nativevideo;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** 实时 RDP 编码器生成内存中的 fMP4 分片，不打开录像文件。 */
public final class NativeRdpLiveRecorder implements AutoCloseable {
    private long handle;
    private boolean samplingStatsUnavailable;

    public NativeRdpLiveRecorder(int width, int height) throws IOException {
        NativeRdpRecorder.load();
        try {
            handle = openNative(width, height);
        } catch (LinkageError error) {
            throw new IOException("实时 RDP 录像需要新版 native-audit 运行库", error);
        }
    }

    public synchronized void command(byte[] record, long micros) throws IOException {
        commandNative(requireOpen(), Objects.requireNonNull(record), micros);
    }

    public synchronized void frame(int frameId, long micros) throws IOException {
        frameNative(requireOpen(), frameId, micros);
    }

    public synchronized void advance(long micros, boolean finish) throws IOException {
        advanceNative(requireOpen(), micros, finish);
    }

    public synchronized byte[] output() throws IOException {
        return outputNative(requireOpen());
    }

    /** 返回采样执行计数；旧版运行库不支持统计时返回空映射。 */
    public synchronized Map<String, Long> samplingStats() {
        long current = requireOpen();
        if (samplingStatsUnavailable) return Map.of();
        long[] values;
        try { values = samplingStatsNative(current); }
        catch (UnsatisfiedLinkError error) {
            samplingStatsUnavailable = true;
            return Map.of();
        }
        String[] names = {"commands", "frameCommits", "stateCommits", "composites", "conversions",
                "encodedFrames", "snapshotDetaches", "snapshotCopyBytes", "graphicsBytes",
                "peakGraphicsBytes", "timelineMicros", "initialSnapshots"};
        if (values.length != names.length) throw new IllegalStateException("Invalid native RDP sampling statistics");
        Map<String, Long> result = new LinkedHashMap<>();
        for (int index = 0; index < names.length; index++) result.put(names[index], values[index]);
        return Map.copyOf(result);
    }

    private long requireOpen() {
        if (handle == 0) throw new IllegalStateException("RDP live recorder is closed");
        return handle;
    }

    @Override
    public synchronized void close() {
        if (handle != 0) closeNative(handle);
        handle = 0;
    }

    private static native long openNative(int width, int height) throws IOException;
    private static native void commandNative(long handle, byte[] record, long micros) throws IOException;
    private static native void frameNative(long handle, int frameId, long micros) throws IOException;
    private static native void advanceNative(long handle, long micros, boolean finish) throws IOException;
    private static native byte[] outputNative(long handle) throws IOException;
    private static native long[] samplingStatsNative(long handle);
    private static native void closeNative(long handle);
}
