package com.panora.gate.fortress.media;

import dev.onvoid.webrtc.media.FourCC;
import dev.onvoid.webrtc.media.video.CustomVideoSource;
import dev.onvoid.webrtc.media.video.NativeI420Buffer;
import dev.onvoid.webrtc.media.video.VideoBufferConverter;
import dev.onvoid.webrtc.media.video.VideoFrame;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** Keep one newest frame; idle desktops send a heartbeat without converting pixels again. */
final class ExternalVideoFrames implements AutoCloseable {
    private final CustomVideoSource source;
    private final Consumer<Throwable> failure;
    private final AtomicReference<MediaPipe.RawFrame> pending = new AtomicReference<>();
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon(true).name("desktop-video-frames").factory());
    private NativeI420Buffer previous;
    private long lastPushAt;
    private volatile boolean stopped;

    ExternalVideoFrames(CustomVideoSource source, int fps, Consumer<Throwable> failure) {
        this.source = source;
        this.failure = failure;
        executor.scheduleAtFixedRate(this::push, 0, Math.max(1, 1_000_000_000L / fps), TimeUnit.NANOSECONDS);
    }

    void submit(MediaPipe.RawFrame frame) {
        if (!stopped) pending.set(frame);
    }

    private void push() {
        if (stopped) return;
        try {
            MediaPipe.RawFrame next = pending.getAndSet(null);
            if (next != null) {
                NativeI420Buffer converted = NativeI420Buffer.allocate(next.width(), next.height());
                try {
                    // libyuv ARGB is stored B,G,R,A in little-endian memory.
                    VideoBufferConverter.convertToI420(next.bgra(), converted, FourCC.ARGB);
                } catch (Throwable error) {
                    converted.release();
                    throw error;
                }
                if (previous != null) previous.release();
                previous = converted;
            }
            long now = System.nanoTime();
            if (previous == null || (next == null && now - lastPushAt < TimeUnit.SECONDS.toNanos(1))) return;
            previous.retain();
            VideoFrame frame = new VideoFrame(previous, now);
            try { source.pushFrame(frame); }
            finally { frame.release(); }
            lastPushAt = now;
        } catch (Throwable error) {
            stopped = true;
            failure.accept(error);
        }
    }

    @Override public void close() throws Exception {
        executor.submit(this::push);
        executor.shutdown();
        if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
            stopped = true;
            executor.shutdownNow();
            throw new IllegalStateException("外部视频帧处理结束超时");
        }
        stopped = true;
        pending.set(null);
        if (previous != null) { previous.release(); previous = null; }
    }
}
