package com.panora.gate.fortress.protocol.rdp;

import com.monitoring.fortress.audit.nativevideo.RdpAuditJournal;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.TimeUnit;

/** Web 图形按序发送，通过浏览器真实 ACK 背压，不丢弃有依赖的图形更新。 */
final class RdpGraphicsStream implements AutoCloseable {
    @FunctionalInterface interface Delivery { void send(byte[] packet) throws Exception; }
    private record Pending(int frameId, long sentAt) { }
    private final RdpAuditJournal journal;
    private final Delivery delivery;
    private final int maxPendingFrames;
    private final long ackTimeoutNanos;
    private final boolean paced;
    private final RdpRuntimeMetrics metrics;
    private final Deque<Pending> pending = new ArrayDeque<>();
    private long acknowledged;
    private long nextFrameAt;
    private volatile boolean deliveryStopped;
    private boolean closed;

    RdpGraphicsStream(RdpAuditJournal journal, Delivery delivery, int maxPendingFrames, int timeoutSeconds) {
        this(journal, delivery, maxPendingFrames, timeoutSeconds, false, null);
    }

    RdpGraphicsStream(RdpAuditJournal journal, Delivery delivery, int maxPendingFrames, int timeoutSeconds,
                      boolean paced, RdpRuntimeMetrics metrics) {
        this.paced = paced;
        this.metrics = metrics;
        this.journal = journal;
        this.delivery = delivery;
        this.maxPendingFrames = Math.max(1, Math.min(256, maxPendingFrames));
        this.ackTimeoutNanos = Math.max(1, Math.min(300, timeoutSeconds)) * 1_000_000_000L;
    }
    synchronized void start() throws Exception { delivery.send(journal.initialRecord()); }
    void publish(byte[] packet) throws Exception {
        if (deliveryStopped) return;
        int type = Byte.toUnsignedInt(packet[5]);
        boolean start = type == RdpAuditJournal.COMMAND && packet.length >= RdpAuditJournal.HEADER_SIZE + 4
                && ByteBuffer.wrap(packet).getInt(RdpAuditJournal.HEADER_SIZE) == 14;
        if ((start || type == RdpAuditJournal.FRAME) && !admitFrame(packet, start)) return;
        delivery.send(packet);
    }

    /** 只有显示发送线程等待；不丢弃增量指令，帧起点和提交点共用同一 ACK 窗口。 */
    private synchronized boolean admitFrame(byte[] packet, boolean start) throws IOException {
        while (!deliveryStopped) {
            long now = System.nanoTime();
            long ackRemaining = remainingAckNanos(now);
            boolean windowFull = pending.size() >= maxPendingFrames;
            long waitNanos = windowFull ? ackRemaining
                    : (start && paced && nextFrameAt != 0 ? Math.min(ackRemaining, nextFrameAt - now) : 0);
            if (waitNanos <= 0) {
                if (!start) pending.addLast(new Pending(ByteBuffer.wrap(packet).getInt(RdpAuditJournal.HEADER_SIZE), now));
                else if (paced) nextFrameAt = now + TimeUnit.SECONDS.toNanos(1) / RdpRuntimeConstants.WEB_PACED_FRAME_RATE;
                return true;
            }
            try {
                TimeUnit.NANOSECONDS.timedWait(this, waitNanos);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted waiting for RDP display", interrupted);
            } finally {
                if (metrics != null) metrics.webDisplayWait(windowFull, System.nanoTime() - now);
            }
        }
        return false;
    }
    /** ACKs are accepted once, in frame order, only for frames actually delivered to this viewer. */
    synchronized boolean acknowledge(int frameId, long totalDecoded) throws IOException {
        Pending first = pending.peekFirst();
        if (first == null || totalDecoded <= acknowledged) return false;
        if (first.frameId() != frameId || totalDecoded != acknowledged + 1 || totalDecoded > 0xffffffffL)
            throw new IOException("Invalid RDP graphics acknowledgement");
        pending.removeFirst();
        acknowledged = totalDecoded;
        notifyAll();
        return true;
    }
    synchronized void checkAckTimeout() throws IOException {
        remainingAckNanos(System.nanoTime());
    }
    private long remainingAckNanos(long now) throws IOException {
        Pending first = pending.peekFirst();
        long remaining = first == null ? ackTimeoutNanos : ackTimeoutNanos - (now - first.sentAt());
        if (remaining <= 0) throw new IOException("RDP 浏览器画面确认超时，会话已停止，审计源记录保留");
        return remaining;
    }
    synchronized void stopDelivery() { deliveryStopped = true; notifyAll(); }
    @Override public synchronized void close() throws IOException {
        if (closed) return;
        closed = true;
        try { checkAckTimeout(); }
        finally { stopDelivery(); journal.close(); }
    }
}
