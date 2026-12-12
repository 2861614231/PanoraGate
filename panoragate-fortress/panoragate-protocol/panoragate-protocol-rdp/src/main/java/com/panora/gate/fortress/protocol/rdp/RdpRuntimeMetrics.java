package com.panora.gate.fortress.protocol.rdp;

import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/** RDP 会话、传输与录像的低基数运行指标。 */
@Component
public final class RdpRuntimeMetrics {

    private final AtomicInteger activeSessions = new AtomicInteger();
    private final AtomicInteger reservedSessions = new AtomicInteger();
    private final LongAdder startedSessions = new LongAdder();
    private final LongAdder failedSessions = new LongAdder();
    private final LongAdder sentFrames = new LongAdder();
    private final LongAdder sentBytes = new LongAdder();
    private final LongAdder timedOutSessions = new LongAdder();
    private final LongAdder rejectedSessions = new LongAdder();
    private final LongAdder webPacingWaitNanos = new LongAdder();
    private final LongAdder webAckWindowWaitNanos = new LongAdder();

    void webDisplayWait(boolean windowFull, long nanos) {
        (windowFull ? webAckWindowWaitNanos : webPacingWaitNanos).add(nanos);
    }
    void sessionOpened() {
        activeSessions.incrementAndGet();
        startedSessions.increment();
    }

    void sessionClosed(long durationNanos, boolean failed) {
        activeSessions.updateAndGet(value -> Math.max(0, value - 1));
        if (failed) failedSessions.increment();
    }

    void frameSent(int bytes) {
        sentFrames.increment();
        sentBytes.add(Math.max(0, bytes));
    }

    public void sessionTimedOut() {
        timedOutSessions.increment();
    }

    public void sessionReservationChanged(int count) {
        reservedSessions.set(Math.max(0, count));
    }

    public void sessionRejected() {
        rejectedSessions.increment();
    }

    int activeSessions() {
        return activeSessions.get();
    }

    int reservedSessions() {
        return reservedSessions.get();
    }

}
