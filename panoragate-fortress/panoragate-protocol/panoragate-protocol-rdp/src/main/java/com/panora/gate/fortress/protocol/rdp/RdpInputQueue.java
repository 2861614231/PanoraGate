package com.panora.gate.fortress.protocol.rdp;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** Ordered input delivery, independent of display backpressure. Admit metadata before forwarding. */
final class RdpInputQueue implements AutoCloseable {
    private static final long MAX_BYTES = 1024 * 1024;
    private static final long MAX_NODE_BYTES = 32 * MAX_BYTES;
    private static final AtomicLong NODE_BYTES = new AtomicLong();

    @FunctionalInterface interface Action { void run() throws Exception; }
    private record Input(byte[] metadata, Action action, long charge) { }

    private final RdpProtocolRecording audit;
    private final Consumer<Throwable> onFailure;
    private final ArrayDeque<Input> queue = new ArrayDeque<>();
    private final Thread worker;
    private long bytes;
    private boolean closed;

    RdpInputQueue(RdpProtocolRecording audit, Consumer<Throwable> onFailure) {
        this.audit = audit;
        this.onFailure = onFailure;
        worker = Thread.ofVirtual().name("rdp-audited-input").start(this::run);
    }

    synchronized void offer(byte[] metadata, int retainedBytes, Action action) throws IOException {
        if (closed) throw new IOException("RDP input queue is closed");
        audit.checkFailure();
        long charge = 256L + metadata.length + retainedBytes;
        if (queue.size() >= 1024 || charge > MAX_BYTES - bytes || !reserve(charge))
            throw new IOException("RDP input queue capacity exceeded");
        bytes += charge;
        queue.addLast(new Input(metadata, action, charge));
        notifyAll();
    }

    private static boolean reserve(long charge) {
        long used;
        do {
            used = NODE_BYTES.get();
            if (charge > MAX_NODE_BYTES - used) return false;
        } while (!NODE_BYTES.compareAndSet(used, used + charge));
        return true;
    }

    private void run() {
        try {
            for (;;) {
                Input input;
                synchronized (this) {
                    while (!closed && queue.isEmpty()) wait();
                    if (closed) return;
                    input = queue.removeFirst();
                }
                try {
                    audit.offer(RdpProtocolRecording.INPUT, input.metadata());
                    input.action().run();
                } finally {
                    synchronized (this) {
                        bytes -= input.charge();
                        NODE_BYTES.addAndGet(-input.charge());
                    }
                }
            }
        } catch (Throwable error) {
            synchronized (this) { if (closed) return; }
            onFailure.accept(error);
        } finally {
            synchronized (this) { stop(); }
        }
    }

    private void stop() {
        closed = true;
        while (!queue.isEmpty()) {
            long charge = queue.removeFirst().charge();
            bytes -= charge;
            NODE_BYTES.addAndGet(-charge);
        }
        notifyAll();
    }

    @Override public void close() {
        synchronized (this) { stop(); }
        if (Thread.currentThread() != worker) {
            try { worker.join(1000); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        }
    }
}
