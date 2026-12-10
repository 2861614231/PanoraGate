package com.monitoring.fortress.audit.nativevideo;

import java.io.IOException;
import java.nio.file.Path;

/** Thin RDP facade over the shared C journal decoder and MP4 encoder. */
public final class NativeRdpRecorder implements AutoCloseable {
    public static final int FIXED_FRAME_RATE = 30;
    private final NativeVncRecorder task;

    public static void load() throws IOException { NativeVncRecorder.requireRdpSupport(); }

    public static long[] verify(Path video, long expectedFrames) throws IOException {
        load();
        return NativeVncRecorder.verify(video, expectedFrames);
    }

    /** 解码全部帧并验证每帧严格占用 1/30 秒。 */
    public static long[] verifyFixedRate(Path video, long expectedFrames) throws IOException {
        return NativeVncRecorder.verifyFixedRate(video, expectedFrames, FIXED_FRAME_RATE);
    }

    public NativeRdpRecorder(Path source, Path output, int fps, int bitrateKbps, String encoder) throws IOException {
        if (fps == FIXED_FRAME_RATE) NativeVncRecorder.requireRdpFixedRateSupport();
        else load();
        task = new NativeVncRecorder(source, output, fps, bitrateKbps, encoder);
    }

    public void run() throws IOException { task.run(); }
    public long[] getProgress() { return task.getProgress(); }
    public void cancel() { task.cancel(); }
    @Override public void close() { task.close(); }
}
