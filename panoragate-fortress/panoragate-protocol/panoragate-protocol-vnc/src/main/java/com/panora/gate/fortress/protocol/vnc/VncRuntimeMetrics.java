package com.panora.gate.fortress.protocol.vnc;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/** Low-cardinality metrics for VNC sessions and full-frame transport. */
@Component
public final class VncRuntimeMetrics {

    private final AtomicInteger activeSessions = new AtomicInteger();
    private final AtomicInteger reservedSessions = new AtomicInteger();
    private final AtomicInteger queuedFrames = new AtomicInteger();
    private final LongAdder startedSessions = new LongAdder();
    private final LongAdder failedSessions = new LongAdder();
    private final LongAdder sentFrames = new LongAdder();
    private final LongAdder sentBytes = new LongAdder();
    private final LongAdder recordedFrames = new LongAdder();
    private final LongAdder recordedBytes = new LongAdder();
    private final LongAdder droppedFrames = new LongAdder();
    private final LongAdder droppedRecordingFrames = new LongAdder();
    private final LongAdder timedOutSessions = new LongAdder();
    private final LongAdder rejectedSessions = new LongAdder();
    void sessionOpened() {
        activeSessions.incrementAndGet();
        startedSessions.increment();
    }

    void sessionClosed(long durationNanos, boolean failed) {
        activeSessions.updateAndGet(value -> Math.max(0, value - 1));
        if (failed) failedSessions.increment();
    }

    void frameQueued() { queuedFrames.incrementAndGet(); }
    void frameDequeued() { queuedFrames.updateAndGet(value -> Math.max(0, value - 1)); }
    void frameDropped() { droppedFrames.increment(); }

    void videoSent(long frames, long bytes) {
        sentFrames.add(frames);
        sentBytes.add(bytes);
    }

    void frameSent(int bytes) {
        sentFrames.increment();
        sentBytes.add(Math.max(0, bytes));
    }

    void frameRecorded(int bytes) {
        recordedFrames.increment();
        recordedBytes.add(Math.max(0, bytes));
    }

    void recordingFrameDropped() { droppedRecordingFrames.increment(); }
    public void sessionTimedOut() { timedOutSessions.increment(); }
    public void sessionRejected() { rejectedSessions.increment(); }
    public void sessionReservationChanged(int count) { reservedSessions.set(Math.max(0, count)); }
    int activeSessions() { return activeSessions.get(); }
    int reservedSessions() { return reservedSessions.get(); }
    int queuedFrames() { return queuedFrames.get(); }


}
