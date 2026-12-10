package com.monitoring.fortress.audit.nativevideo;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.zip.CRC32;

/** SMVA records are admitted before delivery, then written in order by a bounded asynchronous writer. */
public final class VncAuditJournal implements AutoCloseable {
    public static final int MAGIC = 0x534d5641;
    public static final int HEADER_SIZE = 32;
    public static final int INIT = 1, RECT = 2, FRAME = 3, INPUT = 4, END = 5, CLIPBOARD = 6;
    public static final int MAX_PAYLOAD = 128 * 1024 * 1024;
    // A VNC framebuffer transaction can itself contain up to 128 MiB and 65535 rectangles.
    private static final long SESSION_BYTES = 160L * 1024 * 1024, NODE_LIMIT = 512L * 1024 * 1024;
    private static final int SESSION_RECORDS = 131_072, RECORD_OVERHEAD = 96;
    private static final int BATCH_RECORDS = 128, BATCH_BYTES = 1024 * 1024;
    private static final long BATCH_NANOS = TimeUnit.MILLISECONDS.toNanos(2), FORCE_NANOS = TimeUnit.SECONDS.toNanos(1);
    private static final AtomicLong NODE_BYTES = new AtomicLong();
    private static final byte[] EMPTY = new byte[0];

    private final Object lock = new Object();
    private final ArrayDeque<byte[]> queue = new ArrayDeque<>();
    private final FileChannel file;
    private final long maxBytes, queueLimit;
    private final int recordLimit;
    private final Runnable checkQuota;
    private final Consumer<Throwable> onFailure;
    private final long origin = System.nanoTime();
    private final byte[] initialization;
    private final Thread worker;
    private long sequence, admittedBytes, queuedBytes, lastTimestamp, endTimestamp;
    private int outstanding;
    private boolean closing, incomplete;
    private volatile IOException failure;

    public VncAuditJournal(Path path, long maxBytes, int width, int height) throws IOException {
        this(path, maxBytes, width, height, () -> { }, ignored -> { });
    }

    public VncAuditJournal(Path path, long maxBytes, int width, int height,
                           Runnable checkQuota, Consumer<Throwable> onFailure) throws IOException {
        this(path, maxBytes, width, height, checkQuota, onFailure, SESSION_BYTES, SESSION_RECORDS);
    }

    VncAuditJournal(Path path, long maxBytes, int width, int height, Runnable checkQuota,
                    Consumer<Throwable> onFailure, long queueLimit, int recordLimit) throws IOException {
        if (maxBytes < 2L * HEADER_SIZE + 8) throw new IOException("Insufficient VNC source recording quota");
        if (queueLimit < HEADER_SIZE + 8 + RECORD_OVERHEAD || recordLimit < 1)
            throw new IllegalArgumentException("Invalid VNC audit queue limits");
        this.maxBytes = maxBytes;
        this.queueLimit = queueLimit;
        this.recordLimit = recordLimit;
        this.checkQuota = checkQuota;
        this.onFailure = onFailure;
        this.file = FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        try {
            initialization = admit(INIT, List.of(ByteBuffer.allocate(8).putInt(width).putInt(height).array()), false).getFirst();
            worker = Thread.ofPlatform().daemon().name("vnc-audit-writer").start(this::run);
        } catch (IOException | RuntimeException | Error error) {
            releaseOutstanding();
            try { file.close(); } catch (IOException closeError) { error.addSuppressed(closeError); }
            throw error;
        }
    }

    public byte[] initialRecord() { return initialization.clone(); }

    /** Returned packets are immutable and shared with the writer; admission does not wait for disk I/O. */
    public byte[] offer(int type, byte[] payload) throws IOException {
        if (type != INPUT && type != CLIPBOARD) throw new IOException("Invalid VNC audit record type");
        return admit(type, List.of(payload), false).getFirst();
    }

    /** Reserve the entire RECT...FRAME transaction before publishing any of its records. */
    public List<byte[]> offerFrame(List<byte[]> rectangles) throws IOException {
        return admit(RECT, rectangles, true);
    }

    private List<byte[]> admit(int type, List<byte[]> payloads, boolean frame) throws IOException {
        synchronized (lock) {
            checkFailure();
            if (closing) throw new IOException("VNC audit journal is closing");
            long count = (long) payloads.size() + (frame ? 1 : 0);
            long bytes = count * HEADER_SIZE;
            for (byte[] payload : payloads) {
                if (payload.length > MAX_PAYLOAD || (frame && payload.length < 12))
                    throw fail(new IOException("Invalid VNC audit record size"));
                bytes += payload.length;
            }
            // Never spend the space reserved for the real END record.
            if (bytes > maxBytes - HEADER_SIZE - admittedBytes)
                throw fail(new IOException("VNC 审计记录达到容量上限，会话必须停止"));
            long charge = bytes + count * RECORD_OVERHEAD;
            if (count > recordLimit - outstanding || charge > queueLimit - queuedBytes || !reserveNodeBytes(charge))
                throw fail(new IOException("VNC 审计队列容量不足，会话必须停止"));
            boolean added = false;
            try {
                long timestamp = Math.max(lastTimestamp, elapsedMicros()), nextSequence = sequence;
                List<byte[]> packets = new ArrayList<>((int) count);
                for (byte[] payload : payloads) packets.add(packet(type, ++nextSequence, timestamp, payload));
                if (frame) packets.add(packet(FRAME, ++nextSequence, timestamp, EMPTY));
                queue.addAll(packets);
                sequence = nextSequence;
                lastTimestamp = timestamp;
                admittedBytes += bytes;
                queuedBytes += charge;
                outstanding += (int) count;
                added = true;
                lock.notifyAll();
                return packets;
            } finally {
                if (!added) NODE_BYTES.addAndGet(-charge);
            }
        }
    }

    private static boolean reserveNodeBytes(long charge) {
        long used;
        do {
            used = NODE_BYTES.get();
            if (charge > NODE_LIMIT - used) return false;
        } while (!NODE_BYTES.compareAndSet(used, used + charge));
        return true;
    }

    public static byte[] packet(int type, long sequence, long timestamp, byte[] payload) {
        ByteBuffer buffer = ByteBuffer.allocate(HEADER_SIZE + payload.length);
        buffer.putInt(MAGIC).put((byte) 1).put((byte) type).putShort((short) 0);
        buffer.putLong(sequence).putLong(timestamp).putInt(payload.length).putInt(0).put(payload);
        CRC32 crc = new CRC32();
        crc.update(buffer.array(), 0, 28);
        crc.update(payload);
        buffer.putInt(28, (int) crc.getValue());
        return buffer.array();
    }

    private long elapsedMicros() { return Math.max(0, (System.nanoTime() - origin) / 1000); }
    public void checkFailure() throws IOException { if (failure != null) throw failure; }

    private IOException fail(IOException error) {
        synchronized (lock) {
            if (failure == null) failure = error;
            beginClosing(true);
            return failure;
        }
    }

    private void beginClosing(boolean partial) {
        synchronized (lock) {
            incomplete |= partial;
            if (!closing) endTimestamp = Math.max(lastTimestamp, elapsedMicros());
            closing = true;
            lock.notifyAll();
        }
    }

    /** Drain what was admitted, but do not put an END on a known incomplete recording. */
    public void beginIncomplete() { beginClosing(true); }

    private void collect(List<byte[]> batch, long forceAt) throws InterruptedException {
        synchronized (lock) {
            while (queue.isEmpty() && !closing) {
                if (forceAt == 0) lock.wait();
                else {
                    long remaining = forceAt - System.nanoTime();
                    if (remaining <= 0) return;
                    TimeUnit.NANOSECONDS.timedWait(lock, remaining);
                }
            }
            if (queue.isEmpty()) return;
            long batchAt = System.nanoTime() + BATCH_NANOS;
            int bytes = 0;
            while (batch.size() < BATCH_RECORDS) {
                byte[] next = queue.peekFirst();
                if (next != null) {
                    if (!batch.isEmpty() && next.length > BATCH_BYTES - bytes) break;
                    batch.add(queue.removeFirst());
                    bytes += next.length;
                    if (bytes >= BATCH_BYTES) break;
                } else {
                    long remaining = batchAt - System.nanoTime();
                    if (forceAt != 0) remaining = Math.min(remaining, forceAt - System.nanoTime());
                    if (closing || remaining <= 0) break;
                    TimeUnit.NANOSECONDS.timedWait(lock, remaining);
                }
            }
        }
    }

    private void writeFully(ByteBuffer... buffers) throws IOException {
        int index = 0;
        while (index < buffers.length) {
            file.write(buffers, index, buffers.length - index);
            while (index < buffers.length && !buffers[index].hasRemaining()) index++;
        }
    }

    private void writeBatch(List<byte[]> batch) throws IOException {
        ByteBuffer[] buffers = new ByteBuffer[batch.size()];
        long charge = 0;
        for (int i = 0; i < buffers.length; i++) {
            byte[] record = batch.get(i);
            buffers[i] = ByteBuffer.wrap(record);
            charge += record.length + RECORD_OVERHEAD;
        }
        writeFully(buffers);
        synchronized (lock) {
            outstanding -= batch.size();
            queuedBytes -= charge;
            NODE_BYTES.addAndGet(-charge);
        }
        batch.clear();
    }

    private void run() {
        try (FileChannel ignored = file) {
            List<byte[]> batch = new ArrayList<>(BATCH_RECORDS);
            long forceAt = 0;
            for (;;) {
                collect(batch, forceAt);
                if (!batch.isEmpty()) {
                    if (forceAt == 0) checkQuota.run();
                    writeBatch(batch);
                    if (forceAt == 0) forceAt = System.nanoTime() + FORCE_NANOS;
                }
                synchronized (lock) { if (closing && queue.isEmpty()) break; }
                if (forceAt != 0 && System.nanoTime() - forceAt >= 0) {
                    checkQuota.run();
                    file.force(false);
                    forceAt = 0;
                }
            }
            checkQuota.run();
            boolean seal;
            long endSequence, timestamp;
            synchronized (lock) {
                seal = !incomplete && failure == null;
                endSequence = sequence + 1;
                timestamp = endTimestamp;
            }
            if (seal) writeFully(ByteBuffer.wrap(packet(END, endSequence, timestamp, EMPTY)));
            file.force(true);
        } catch (Throwable error) {
            IOException reported = fail(error instanceof IOException io ? io : new IOException("VNC audit writer failed", error));
            onFailure.accept(reported);
        } finally { releaseOutstanding(); }
    }

    private void releaseOutstanding() {
        synchronized (lock) {
            NODE_BYTES.addAndGet(-queuedBytes);
            queuedBytes = 0;
            outstanding = 0;
            queue.clear();
            closing = true;
            lock.notifyAll();
        }
    }

    @Override public void close() throws IOException {
        beginClosing(false);
        boolean interrupted = false;
        try {
            worker.join(30_000);
            if (worker.isAlive()) {
                fail(new IOException("VNC audit writer shutdown timed out"));
                worker.interrupt();
            }
        } catch (InterruptedException error) {
            interrupted = true;
            fail(new IOException("Interrupted closing VNC audit journal", error));
            worker.interrupt();
        }
        // Do not return the job lease or start recovery while any writer still owns the file.
        while (worker.isAlive()) {
            try { worker.join(); }
            catch (InterruptedException error) {
                interrupted = true;
                fail(new IOException("Interrupted closing VNC audit journal", error));
                worker.interrupt();
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
        if (failure != null) throw new IOException("VNC 审计录像写入未完成: " + failure.getMessage(), failure);
    }
}
