package com.panora.gate.fortress.protocol.rdp;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** Web 专用有界发送队列。直接传递不可变的 SMRG 记录，不复制像素、不重新编码或排序。 */
final class RdpDisplayStream implements AutoCloseable {
    private static final long MAX_BYTES = 32L * 1024 * 1024;
    private static final long NODE_MAX_BYTES = 128L * 1024 * 1024;
    private static final AtomicLong NODE_BYTES = new AtomicLong();
    private final Object lock = new Object();
    private final Deque<byte[]> queue = new ArrayDeque<>();
    private final RdpGraphicsStream.Delivery delivery;
    private final Consumer<Throwable> onFailure;
    private final Thread worker;
    private volatile boolean closed;
    private volatile IOException failure;
    // 包括已经出队、但尚未发送完的记录。
    private long bytes;

    RdpDisplayStream(RdpGraphicsStream.Delivery delivery, Consumer<Throwable> onFailure) {
        this.delivery = delivery; this.onFailure = onFailure;
        worker = Thread.ofPlatform().daemon().name("rdp-display-send").start(this::run);
    }
    void offer(byte[] packet) throws IOException {
        long charge = packet.length + 128L;
        if (charge > MAX_BYTES) throw new IOException("RDP display record exceeds queue limit");
        synchronized (lock) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            for (;;) {
                if (failure != null) throw failure;
                if (closed) return;
                if (queue.size() < 1024 && bytes + charge <= MAX_BYTES && reserve(charge)) break;
                if (System.nanoTime() >= deadline) throw new IOException("RDP display queue stalled");
                try { lock.wait(20); }
                catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IOException(error); }
            }
            queue.addLast(packet);
            bytes += charge;
            lock.notifyAll();
        }
    }
    private static boolean reserve(long charge) {
        long current;
        do { current = NODE_BYTES.get(); if (charge > NODE_MAX_BYTES - current) return false; }
        while (!NODE_BYTES.compareAndSet(current, current + charge));
        return true;
    }
    private void run() {
        try {
            for (;;) {
                byte[] packet;
                synchronized (lock) {
                    while (queue.isEmpty() && !closed) lock.wait();
                    if (closed) return;
                    packet = queue.removeFirst();
                }
                try { delivery.send(packet); }
                finally {
                    synchronized (lock) {
                        long charge = packet.length + 128L;
                        bytes -= charge; NODE_BYTES.addAndGet(-charge); lock.notifyAll();
                    }
                }
            }
        } catch (Throwable error) {
            if (!closed) {
                failure = error instanceof IOException io ? io : new IOException("RDP display processing failed", error);
                onFailure.accept(failure);
            }
        } finally {
            synchronized (lock) {
                NODE_BYTES.addAndGet(-bytes); bytes = 0; queue.clear(); closed = true; lock.notifyAll();
            }
        }
    }
    @Override public void close() {
        synchronized (lock) { closed = true; lock.notifyAll(); }
        worker.interrupt();
        if (Thread.currentThread() == worker) return;
        try { worker.join(1000); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }
}
