package com.panora.gate.fortress.protocol.rdp;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.zip.CRC32;

/** 保留解密后、图形解码前的服务端 PDU，不解压其中的图形载荷。 */
final class RdpProtocolRecording implements AutoCloseable {
    static final String FORMAT = "SMRP0001";
    static final String PART = "session.smrp.part";
    static final String SEALED = "session.smrp";
    static final byte[] MAGIC = FORMAT.getBytes(StandardCharsets.US_ASCII);
    static final int PDU = 1, INPUT = 2, CONFIG = 3, END = 255;
    static final int MAX_RECORD = 16 * 1024 * 1024;
    private static final int HEADER_BYTES = 32, FOOTER_PAYLOAD_BYTES = 48;
    private static final int FOOTER_BYTES = HEADER_BYTES + FOOTER_PAYLOAD_BYTES;
    private static final long SESSION_BYTES = 32L * 1024 * 1024, NODE_LIMIT = 128L * 1024 * 1024;
    private static final int BATCH_RECORDS = 128, BATCH_BYTES = 1024 * 1024;
    private static final long BATCH_NANOS = TimeUnit.MILLISECONDS.toNanos(2);
    private static final long FORCE_NANOS = TimeUnit.SECONDS.toNanos(1);
    private static final AtomicLong NODE_BYTES = new AtomicLong();

    static final class InvalidProtocolException extends IOException {
        InvalidProtocolException(String message) { super(message); }
    }

    record Verification(boolean complete, long records, long pduBytes, long durationNanos,
                        long retainedBytes, long discardedBytes, String contentSha256,
                        int width, int height, int graphicsChannel) {
        Map<String, Object> status() {
            return Map.of("complete", complete, "records", records, "pduBytes", pduBytes,
                    "durationNanos", durationNanos, "retainedBytes", retainedBytes,
                    "discardedBytes", discardedBytes, "contentSha256", contentSha256);
        }
    }

    private record Entry(long time, long enqueuedAt, long sequence, int type, byte[] payload) {
        int size() { return HEADER_BYTES + payload.length; }
        long charge() { return 128L + payload.length; }
    }

    private final Object lock = new Object();
    private final ArrayDeque<Entry> queue = new ArrayDeque<>();
    private final FileChannel channel;
    private final Consumer<Throwable> onFailure;
    private final long maximumBytes;
    private long admittedBytes = MAGIC.length;
    private final long start = System.nanoTime();
    private final Thread worker;
    private long queued, sequence, lastCaptureNanos;
    private long capturedEndNanos = -1;
    private int outstanding;
    private long records, pduBytes;
    private boolean closing;
    private volatile boolean incomplete;
    private volatile IOException failure;

    RdpProtocolRecording(Path directory, long maximumBytes, Consumer<Throwable> onFailure) throws IOException {
        if (maximumBytes < MAGIC.length + FOOTER_BYTES) throw new IOException("Insufficient RDP source recording quota");
        this.maximumBytes = maximumBytes;
        this.onFailure = onFailure;
        channel = FileChannel.open(directory.resolve(PART), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        try {
            writeFully(ByteBuffer.wrap(MAGIC));
            worker = Thread.ofPlatform().daemon().name("rdp-protocol-writer").start(this::run);
        } catch (IOException | RuntimeException error) {
            try { channel.close(); } catch (IOException closeError) { error.addSuppressed(closeError); }
            throw error;
        }
    }

    /** 两种入口使用相同的初始 CONFIG，协商出的目标通道另写一条 CONFIG。 */
    void offerStart(int width, int height) throws IOException {
        offer(CONFIG, ("{\"width\":" + width + ",\"height\":" + height
                + ",\"transport\":\"TLS_RDP_SERVER_PDU\"}").getBytes(StandardCharsets.UTF_8));
    }

    void offer(int type, byte[] payload) throws IOException { enqueue(type, payload); }

    private long elapsedNanos() { return System.nanoTime() - start; }

    private void enqueue(int type, byte[] payload) throws IOException {
        if (type != PDU && type != INPUT && type != CONFIG) throw new IOException("Invalid protocol record type");
        if (payload.length == 0 || payload.length > MAX_RECORD) throw new IOException("Invalid protocol record size");
        long charge = 128L + payload.length;
        synchronized (lock) {
            checkFailure();
            if (closing) throw new IOException("RDP protocol audit is closed");
            long recordBytes = HEADER_BYTES + (long) payload.length;
            if (recordBytes > maximumBytes - FOOTER_BYTES - admittedBytes)
                throw fail(new IOException("RDP source recording quota exceeded"));
            if (outstanding >= 8192 || charge > SESSION_BYTES - queued || !reserveNodeBytes(charge))
                throw fail(new IOException("RDP protocol audit queue capacity exceeded"));
            admittedBytes += recordBytes;
            long now = System.nanoTime();
            long time = Math.max(lastCaptureNanos, now - start);
            queue.addLast(new Entry(time, now, ++sequence, type, payload));
            lastCaptureNanos = time;
            outstanding++;
            queued += charge;
            lock.notifyAll();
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

    private IOException fail(IOException error) {
        synchronized (lock) {
            if (failure == null) failure = error;
            closing = true;
            lock.notifyAll();
            return failure;
        }
    }

    void checkFailure() throws IOException { if (failure != null) throw failure; }

    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }

    static byte[] header(long time, long sequence, int type, byte[] payload) {
        CRC32 crc = new CRC32();
        crc.update(payload);
        return ByteBuffer.allocate(HEADER_BYTES).putLong(time).putLong(sequence).putInt(type)
                .putInt(payload.length).putInt((int) crc.getValue()).putInt(0).array();
    }

    private void writeFully(ByteBuffer... buffers) throws IOException {
        int index = 0;
        while (index < buffers.length) {
            channel.write(buffers, index, buffers.length - index);
            while (index < buffers.length && !buffers[index].hasRemaining()) index++;
        }
    }

    private void collect(List<Entry> batch, long forceAt) throws InterruptedException {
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
            long batchAt = queue.peekFirst().enqueuedAt() + BATCH_NANOS;
            int size = 0;
            while (batch.size() < BATCH_RECORDS) {
                Entry next = queue.peekFirst();
                if (next != null) {
                    if (!batch.isEmpty() && next.size() > BATCH_BYTES - size) break;
                    batch.add(queue.removeFirst());
                    size += next.size();
                    if (size >= BATCH_BYTES) break;
                } else {
                    long now = System.nanoTime();
                    long remaining = batchAt - now;
                    if (forceAt != 0) remaining = Math.min(remaining, forceAt - now);
                    if (closing || remaining <= 0) break;
                    TimeUnit.NANOSECONDS.timedWait(lock, remaining);
                }
            }
        }
    }

    private void writeBatch(List<Entry> batch, MessageDigest sha) throws IOException {
        ByteBuffer[] buffers = new ByteBuffer[batch.size() * 2];
        long charge = 0, pdus = 0;
        int index = 0;
        for (Entry entry : batch) {
            byte[] header = header(entry.time(), entry.sequence(), entry.type(), entry.payload());
            buffers[index++] = ByteBuffer.wrap(header);
            buffers[index++] = ByteBuffer.wrap(entry.payload());
            sha.update(header);
            sha.update(entry.payload());
            charge += entry.charge();
            if (entry.type() == PDU) pdus += entry.payload().length;
        }
        writeFully(buffers);
        pduBytes += pdus;
        records += batch.size();
        synchronized (lock) {
            outstanding -= batch.size();
            queued -= charge;
            NODE_BYTES.addAndGet(-charge);
        }
        batch.clear();
    }

    private void run() {
        try (FileChannel ignored = channel) {
            MessageDigest sha = digest();
            List<Entry> batch = new ArrayList<>(BATCH_RECORDS);
            long forceAt = 0, end = 0;
            for (;;) {
                collect(batch, forceAt);
                if (!batch.isEmpty()) {
                    writeBatch(batch, sha);
                    if (forceAt == 0) forceAt = System.nanoTime() + FORCE_NANOS;
                }
                boolean drained;
                synchronized (lock) {
                    drained = closing && queue.isEmpty();
                    if (drained) end = Math.max(lastCaptureNanos, capturedEndNanos < 0 ? elapsedNanos() : capturedEndNanos);
                }
                if (drained) break;
                if (forceAt != 0 && System.nanoTime() - forceAt >= 0) {
                    channel.force(false);
                    forceAt = 0;
                }
            }
            if (failure != null || pduBytes == 0) {
                channel.force(true);
                checkFailure();
                if (incomplete) return;
                throw new IOException("RDP protocol recording has no server PDU");
            }
            // 上游没交接 END 时仍刷出已接收记录，但不能为缺失的尾段制造完整性封口。
            if (incomplete) {
                channel.force(true);
                return;
            }
            byte[] footer = ByteBuffer.allocate(FOOTER_PAYLOAD_BYTES)
                    .putLong(records).putLong(pduBytes).put(sha.digest()).array();
            byte[] endHeader = header(end, records + 1, END, footer);
            writeFully(ByteBuffer.wrap(endHeader), ByteBuffer.wrap(footer));
            channel.force(true);
        } catch (Throwable error) {
            onFailure.accept(fail(error instanceof IOException e ? e : new IOException("RDP protocol writer failed", error)));
        } finally {
            synchronized (lock) {
                NODE_BYTES.addAndGet(-queued);
                queued = 0;
                outstanding = 0;
                queue.clear();
                closing = true;
                lock.notifyAll();
            }
        }
    }

    void endNow() {
        long timestampNanos = elapsedNanos();
        synchronized (lock) { if (!closing) capturedEndNanos = timestampNanos; }
    }

    void beginIncomplete() {
        synchronized (lock) {
            incomplete = true;
            closing = true;
            lock.notifyAll();
        }
    }

    void beginFinalizing() { synchronized (lock) { closing = true; lock.notifyAll(); } }

    @Override
    public void close() throws IOException {
        beginFinalizing();
        try {
            worker.join(30_000);
            if (worker.isAlive()) {
                fail(new IOException("RDP protocol writer shutdown timed out"));
                channel.close();
                worker.interrupt();
                worker.join(1000);
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted closing RDP protocol recording", error);
        }
        checkFailure();
    }

    /** END 缺失或损坏时只返回已校验前缀；绝不修改原始文件或补造 SMRP END。 */
    static Verification inspect(Path path) throws IOException {
        long count = 0, pdu = 0, last = 0, retained = MAGIC.length;
        boolean complete = false;
        MessageDigest sha = digest();
        byte[] contentDigest = null;
        byte[] rawHeader = new byte[HEADER_BYTES];
        ByteBuffer header = ByteBuffer.wrap(rawHeader);
        byte[] payload = new byte[64 * 1024];
        CRC32 crc = new CRC32();
        int width = 0, height = 0, channel = 0;
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(Files.newInputStream(path), 64 * 1024))) {
            if (!Arrays.equals(input.readNBytes(MAGIC.length), MAGIC))
                throw new InvalidProtocolException("Invalid RDP protocol magic");
            while (input.readNBytes(rawHeader, 0, HEADER_BYTES) == HEADER_BYTES) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("SMRP verification interrupted");
                header.rewind();
                long time = header.getLong(), sequence = header.getLong();
                int type = header.getInt(), size = header.getInt(), checksum = header.getInt();
                if (time < last || sequence != count + 1 || size < 1 || size > MAX_RECORD || header.getInt() != 0
                        || (type != PDU && type != INPUT && type != CONFIG && type != END)) break;
                if (type == END && size != FOOTER_PAYLOAD_BYTES) break;
                if (size > payload.length) payload = new byte[size];
                if (input.readNBytes(payload, 0, size) != size) break;
                crc.reset();
                crc.update(payload, 0, size);
                if ((int) crc.getValue() != checksum) break;
                if (type == END) {
                    ByteBuffer footer = ByteBuffer.wrap(payload, 0, size);
                    long footerCount = footer.getLong(), footerPduBytes = footer.getLong();
                    byte[] footerDigest = new byte[32];
                    footer.get(footerDigest);
                    contentDigest = sha.digest();
                    complete = footerCount == count && footerPduBytes == pdu
                            && MessageDigest.isEqual(footerDigest, contentDigest) && input.read() == -1;
                    if (complete) { retained += FOOTER_BYTES; last = time; }
                    break;
                }
                if (type == CONFIG && size <= 4096) {
                    JSONObject config = parseConfig(payload, size);
                    if (config != null) {
                        int requestedWidth = number(config, "width", 7680);
                        int requestedHeight = number(config, "height", 4320);
                        if (count == 0) { width = requestedWidth; height = requestedHeight; }
                        int backend = number(config, "drdynvcStaticChannelId", 65534);
                        if (backend > 0) {
                            if (channel > 0 && backend != channel)
                                throw new InvalidProtocolException("Conflicting RDP graphics channel configuration");
                            channel = backend;
                        }
                    }
                }
                sha.update(rawHeader);
                sha.update(payload, 0, size);
                count++;
                if (type == PDU) pdu += size;
                last = time;
                retained += HEADER_BYTES + size;
            }
        }
        if (pdu == 0) throw new InvalidProtocolException("RDP protocol record contains no valid server PDU");
        if (contentDigest == null) contentDigest = sha.digest();
        return new Verification(complete, count, pdu, last, retained, Files.size(path) - retained,
                HexFormat.of().formatHex(contentDigest), width, height, channel);
    }

    private static JSONObject parseConfig(byte[] data, int length) {
        try { return JSON.parseObject(new String(data, 0, length, StandardCharsets.UTF_8)); }
        catch (RuntimeException malformed) { return null; }
    }

    private static int number(JSONObject data, String name, int max) {
        return data.get(name) instanceof Integer value && value >= 1 && value <= max ? value : 0;
    }
}
