package com.monitoring.fortress.audit.nativevideo;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.zip.CRC32;

/** Copies a valid, complete-transaction prefix while preserving the original SMRG source. */
public final class RdpJournalRecovery {
    public static final class InvalidJournalException extends IOException {
        public InvalidJournalException(String message) { super(message); }
    }
    public record Result(long retainedBytes, long discardedBytes, long lastTimestampMicros, boolean complete) { }
    private RdpJournalRecovery() { }

    public static Result recover(Path source, Path destination) throws IOException {
        if (source.toAbsolutePath().normalize().equals(destination.toAbsolutePath().normalize()))
            throw new IOException("Recovery must preserve source");
        try (FileChannel input = FileChannel.open(source, StandardOpenOption.READ)) {
            if (java.nio.file.Files.exists(destination) && java.nio.file.Files.isSameFile(source, destination))
                throw new IOException("Recovery must preserve source");
            long sequence = 0, timestamp = 0, safeSequence = 0, safeTime = 0, safeOffset = 0;
            boolean initialized = false, inFrame = false, ended = false;
            int frameId = 0;
            ByteBuffer header = ByteBuffer.allocate(RdpAuditJournal.HEADER_SIZE);
            while (input.position() < input.size()) {
                header.clear();
                if (!readFully(input, header)) break;
                header.flip();
                int magic = header.getInt(), version = Byte.toUnsignedInt(header.get()), type = Byte.toUnsignedInt(header.get());
                int flags = Short.toUnsignedInt(header.getShort());
                long seq = header.getLong(), time = header.getLong();
                int size = header.getInt(), checksum = header.getInt();
                if (magic != RdpAuditJournal.MAGIC || version != 1 || flags != 0 || seq != sequence + 1 || time < timestamp
                        || size < 0 || size > RdpAuditJournal.MAX_PAYLOAD || ended) break;
                ByteBuffer payload = ByteBuffer.allocate(size);
                if (!readFully(input, payload)) break;
                CRC32 crc = new CRC32(); crc.update(header.array(), 0, 28); crc.update(payload.array());
                if ((int) crc.getValue() != checksum) break;
                if (!initialized) {
                    if (type != RdpAuditJournal.INIT || size != 8) break;
                    int width = payload.getInt(0), height = payload.getInt(4);
                    if (width < 1 || width > 7680 || height < 1 || height > 4320) break;
                    initialized = true;
                } else if (type == RdpAuditJournal.COMMAND) {
                    int opcode;
                    try { opcode = RdpAuditJournal.validateCommand(payload.array()); }
                    catch (IOException error) { break; }
                    if (opcode == 14) {
                        if (inFrame || size != 12) break;
                        frameId = payload.getInt(4); inFrame = true;
                    }
                } else if (type == RdpAuditJournal.FRAME) {
                    if (size != 4 || !inFrame || payload.getInt(0) != frameId) break;
                    inFrame = false;
                } else if (type == RdpAuditJournal.INPUT || type == RdpAuditJournal.CLIPBOARD) {
                    if (size == 0 || size > 256 * 1024) break;
                } else if (type == RdpAuditJournal.END) {
                    if (inFrame || size != 0) break;
                    ended = true;
                } else break;
                sequence = seq; timestamp = time;
                if (!inFrame) { safeSequence = seq; safeTime = time; safeOffset = input.position(); }
            }
            if (!initialized || safeOffset == 0) throw new InvalidJournalException("RDP journal has no valid INIT; original retained");
            boolean complete = ended && safeOffset == input.size();
            try (FileChannel output = FileChannel.open(destination, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                input.position(0); ByteBuffer copy = ByteBuffer.allocate(64 * 1024);
                long remaining = safeOffset;
                while (remaining > 0) {
                    copy.clear().limit((int) Math.min(copy.capacity(), remaining));
                    if (!readFully(input, copy)) throw new IOException("Journal changed during recovery");
                    copy.flip(); while (copy.hasRemaining()) output.write(copy);
                    remaining -= copy.limit();
                }
                if (!ended) {
                    ByteBuffer end = ByteBuffer.wrap(RdpAuditJournal.packet(RdpAuditJournal.END, safeSequence + 1, safeTime, new byte[0]));
                    while (end.hasRemaining()) output.write(end);
                }
                output.force(true);
            }
            return new Result(safeOffset, input.size() - safeOffset, safeTime, complete);
        }
    }

    private static boolean readFully(FileChannel input, ByteBuffer buffer) throws IOException {
        while (buffer.hasRemaining()) if (input.read(buffer) < 0) return false;
        return true;
    }
}
