package com.monitoring.fortress.audit.nativevideo;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.zip.CRC32;

/** Recovers only a checksum-valid prefix ending outside a framebuffer transaction. Never edits the source. */
public final class VncJournalRecovery {
    public static final class InvalidJournalException extends IOException {
        public InvalidJournalException(String message) { super(message); }
    }
    public record Result(long retainedBytes, long discardedBytes, long lastTimestampMicros, boolean complete) { }
    private record Scan(Result result, long safeSequence, boolean ended) { }
    private VncJournalRecovery() { }

    public static Result inspect(Path source) throws IOException {
        try (FileChannel input = FileChannel.open(source, StandardOpenOption.READ)) {
            return scan(input).result();
        }
    }

    public static Result recover(Path source, Path destination) throws IOException {
        if (source.toAbsolutePath().normalize().equals(destination.toAbsolutePath().normalize())) throw new IOException("Recovery must preserve source");
        try (FileChannel input = FileChannel.open(source, StandardOpenOption.READ)) {
            Scan scan = scan(input);
            Result result = scan.result();
            try (FileChannel output = FileChannel.open(destination, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                input.position(0); ByteBuffer copy = ByteBuffer.allocate(64 * 1024);
                long remaining = result.retainedBytes();
                while (remaining > 0) {
                    copy.clear().limit((int) Math.min(copy.capacity(), remaining));
                    if (!readFully(input, copy)) throw new IOException("Journal changed during recovery");
                    copy.flip(); while (copy.hasRemaining()) output.write(copy);
                    remaining -= copy.limit();
                }
                // A recovery-only closing marker is never added to the original source.
                if (!scan.ended()) {
                    ByteBuffer end = ByteBuffer.wrap(VncAuditJournal.packet(VncAuditJournal.END, scan.safeSequence() + 1,
                            result.lastTimestampMicros(), new byte[0]));
                    while (end.hasRemaining()) output.write(end);
                }
                output.force(true);
            }
            return result;
        }
    }

    private static Scan scan(FileChannel input) throws IOException {
        long sequence = 0, timestamp = 0, safeTime = 0, safeOffset = 0, safeSequence = 0;
        long sizeOnDisk = input.size();
        boolean initialized = false, dirty = false, ended = false;
        ByteBuffer header = ByteBuffer.allocate(VncAuditJournal.HEADER_SIZE);
        ByteBuffer chunk = ByteBuffer.allocate(64 * 1024);
        CRC32 crc = new CRC32();
        while (input.position() < sizeOnDisk) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("VNC journal verification interrupted");
            header.clear();
            if (!readFully(input, header)) break;
            header.flip();
            int magic = header.getInt(), version = Byte.toUnsignedInt(header.get()), type = Byte.toUnsignedInt(header.get());
            int flags = Short.toUnsignedInt(header.getShort());
            long seq = header.getLong(), time = header.getLong();
            int size = header.getInt(), checksum = header.getInt();
            if (magic != VncAuditJournal.MAGIC || version != 1 || flags != 0 || seq != sequence + 1 || time < timestamp || size < 0
                    || size > VncAuditJournal.MAX_PAYLOAD || ended || size > sizeOnDisk - input.position()) break;
            if (!initialized && (type != VncAuditJournal.INIT || size != 8)) break;
            if (initialized) {
                if (type == VncAuditJournal.RECT) { if (size < 12) break; }
                else if (type == VncAuditJournal.INPUT || type == VncAuditJournal.CLIPBOARD) { if (dirty) break; }
                else if (type == VncAuditJournal.FRAME) { if (size != 0) break; }
                else if (type == VncAuditJournal.END) { if (dirty || size != 0) break; }
                else break;
            }
            crc.reset(); crc.update(header.array(), 0, 28);
            for (int remaining = size; remaining > 0;) {
                int count = Math.min(remaining, chunk.capacity());
                chunk.clear().limit(count);
                if (!readFully(input, chunk)) throw new IOException("Journal changed during verification");
                crc.update(chunk.array(), 0, count);
                remaining -= count;
            }
            if ((int) crc.getValue() != checksum) break;
            if (!initialized) {
                int width = chunk.getInt(0), height = chunk.getInt(4);
                if (width < 1 || width > 7680 || height < 1 || height > 4320) break;
                initialized = true;
            } else if (type == VncAuditJournal.RECT) dirty = true;
            else if (type == VncAuditJournal.FRAME) dirty = false;
            else if (type == VncAuditJournal.END) ended = true;
            sequence = seq; timestamp = time;
            if (!dirty) { safeSequence = seq; safeTime = time; safeOffset = input.position(); }
            if (ended) break;
        }
        if (!initialized || safeOffset == 0) throw new InvalidJournalException("VNC journal has no valid INIT; original retained");
        return new Scan(new Result(safeOffset, sizeOnDisk - safeOffset, safeTime, ended && safeOffset == sizeOnDisk), safeSequence, ended);
    }

    private static boolean readFully(FileChannel input, ByteBuffer buffer) throws IOException {
        while (buffer.hasRemaining()) if (input.read(buffer) < 0) return false;
        return true;
    }
}
