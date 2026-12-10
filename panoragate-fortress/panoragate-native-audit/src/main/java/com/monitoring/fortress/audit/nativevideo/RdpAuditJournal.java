package com.monitoring.fortress.audit.nativevideo;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;

/** 编码 SMRG 记录，区分已暂存记录和已持久化记录。 */
public final class RdpAuditJournal implements AutoCloseable {
    public static final int MAGIC = 0x534d5247, HEADER_SIZE = 32;
    public static final int INIT = 1, COMMAND = 2, FRAME = 3, INPUT = 4, END = 5, CLIPBOARD = 6;
    public static final int MAX_PAYLOAD = 128 * 1024 * 1024;
    private final FileChannel file;
    private final boolean buffered;
    private final long origin = System.nanoTime();
    private final List<byte[]> pending = new ArrayList<>();
    private final byte[] initialization;
    private long sequence, pendingBytes, timestamp;
    private boolean closed, failed, frameOpen;
    private int frameId;

    public RdpAuditJournal(Path path, int width, int height) throws IOException {
        this(path, width, height, false);
    }

    /** 缓冲模式中，实时路径只编码，独立写线程提交已编码的记录。 */
    public RdpAuditJournal(Path path, int width, int height, boolean buffered) throws IOException {
        this(path, width, height, buffered, false);
    }

    public static RdpAuditJournal inMemory(int width, int height) throws IOException {
        return new RdpAuditJournal(null, width, height, true, true);
    }

    private RdpAuditJournal(Path path, int width, int height, boolean buffered, boolean memory) throws IOException {
        if (width < 1 || width > 7680 || height < 1 || height > 4320) throw new IOException("Invalid RDP desktop size");
        file = memory ? null : FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        this.buffered = buffered;
        try {
            initialization = append(INIT, ByteBuffer.allocate(8).putInt(width).putInt(height).array());
            if (file != null) file.force(true);
        } catch (Throwable error) { if (file != null) file.close(); throw error; }
    }

    public byte[] initialRecord() { return initialization.clone(); }

    /** Ordinary commands batch until FRAME; standalone updates are durable immediately. */
    public synchronized List<byte[]> command(byte[] command) throws IOException {
        stageCommand(command, System.nanoTime());
        return frameOpen ? List.of() : commit();
    }

    /** 暂存图形命令，提交时才允许转发。 */
    public synchronized void stageCommand(byte[] command, long receivedAt) throws IOException {
        requireOpen();
        try {
            int opcode = validateCommand(command);
            if (opcode == 14) {
                if (command.length != 12 || frameOpen) throw new IOException("Invalid or nested RDP START_FRAME");
                frameOpen = true;
                frameId = ByteBuffer.wrap(command).getInt(4);
            }
            stage(COMMAND, command, receivedAt);
        } catch (IOException error) { failed = true; throw error; }
    }

    public synchronized List<byte[]> frame(int id) throws IOException {
        stageFrame(id, System.nanoTime());
        return commit();
    }

    /** 暂存帧结束记录。 */
    public synchronized void stageFrame(int id, long receivedAt) throws IOException {
        requireOpen();
        try {
            if (!frameOpen || frameId != id) throw new IOException("RDP frame boundary does not match START_FRAME");
            stage(FRAME, ByteBuffer.allocate(4).putInt(id).array(), receivedAt);
            frameOpen = false;
        } catch (IOException error) { failed = true; throw error; }
    }

    /** Accepted inputs are forced before dispatch, including any preceding graphics prefix. */
    public synchronized List<byte[]> metadata(int type, byte[] payload) throws IOException {
        stageMetadata(type, payload, System.nanoTime());
        return commit();
    }

    /** 暂存键鼠或剪贴板记录。 */
    public synchronized void stageMetadata(int type, byte[] payload, long receivedAt) throws IOException {
        requireOpen();
        try {
            if ((type != INPUT && type != CLIPBOARD) || payload == null || payload.length == 0 || payload.length > 256 * 1024)
                throw new IOException("Invalid RDP audit metadata");
            stage(type, payload, receivedAt);
        } catch (IOException error) { failed = true; throw error; }
    }

    /** 异步路径检查是否已到完整图形事务的边界。 */
    public synchronized boolean hasOpenFrame() { return frameOpen; }

    private void stage(int type, byte[] payload, long receivedAt) throws IOException {
        if (pendingBytes + HEADER_SIZE + (long) payload.length > MAX_PAYLOAD)
            throw new IOException("RDP graphics transaction exceeds memory limit");
        byte[] record = encode(type, payload, receivedAt);
        if (!buffered) write(record);
        pending.add(record);
        pendingBytes += record.length;
    }

    /** 批量持久化暂存记录；返回值可按序转发。 */
    public synchronized List<byte[]> commit() throws IOException {
        requireOpen();
        if (buffered) throw new IOException("Buffered RDP audit requires a background commit");
        try {
            file.force(true);
        } catch (IOException error) { failed = true; throw error; }
        return takePending();
    }

    /** 仅移交内存中的完整图形事务，不表示已持久化。 */
    public synchronized List<byte[]> takeBufferedRecords() throws IOException {
        requireOpen();
        if (!buffered || frameOpen) throw new IOException("Invalid buffered RDP transaction boundary");
        return takePending();
    }

    /** 仅由独立写线程调用；关闭日志前必须先等待写线程退出。 */
    public void persistBufferedRecords(List<byte[]> batch) throws IOException {
        if (!buffered || file == null) throw new IOException("RDP journal has no buffered file sink");
        for (byte[] record : batch) write(record);
        file.force(true);
    }

    private List<byte[]> takePending() {
        List<byte[]> result = List.copyOf(pending);
        pending.clear();
        pendingBytes = 0;
        return result;
    }

    private byte[] append(int type, byte[] payload) throws IOException {
        byte[] record = encode(type, payload, System.nanoTime());
        write(record);
        return record;
    }

    private byte[] encode(int type, byte[] payload, long receivedAt) throws IOException {
        if (payload.length > MAX_PAYLOAD)
            throw new IOException("RDP audit payload exceeds memory limit");
        timestamp = Math.max(timestamp, (receivedAt - origin) / 1000);
        return packet(type, ++sequence, timestamp, payload);
    }

    private void write(byte[] record) throws IOException {
        if (file == null) return;
        ByteBuffer buffer = ByteBuffer.wrap(record);
        while (buffer.hasRemaining()) file.write(buffer);
    }

    public static byte[] packet(int type, long sequence, long timestamp, byte[] payload) {
        ByteBuffer buffer = ByteBuffer.allocate(HEADER_SIZE + payload.length);
        buffer.putInt(MAGIC).put((byte) 1).put((byte) type).putShort((short) 0)
                .putLong(sequence).putLong(timestamp).putInt(payload.length).putInt(0).put(payload);
        CRC32 crc = new CRC32();
        crc.update(buffer.array(), 0, 28);
        crc.update(payload);
        buffer.putInt(28, (int) crc.getValue());
        return buffer.array();
    }

    public static int validateCommand(byte[] command) throws IOException {
        if (command == null || command.length < 4 || command.length > MAX_PAYLOAD) throw new IOException("Invalid RDP graphics command size");
        ByteBuffer b = ByteBuffer.wrap(command);
        int opcode = b.getInt(), size = command.length;
        switch (opcode) {
            case 1 -> { require(size == 12); dimensions(b.getInt(), b.getInt()); }
            case 2 -> { require(size == 20); id(b.getInt()); dimensions(b.getInt(), b.getInt()); format(b.getInt()); }
            case 3, 10 -> { require(size == 8); id(b.getInt()); }
            case 4 -> { require(size == 24); id(b.getInt()); require(b.getInt() >= 0 && b.getInt() >= 0); int w=b.getInt(), h=b.getInt(); require((w==0&&h==0)||(w>0&&w<=7680&&h>0&&h<=4320)); }
            case 5 -> {
                require(size >= 48); id(b.getInt()); int codec=b.getInt(); require(codec==0||codec==10||codec==11);
                b.getInt(); format(b.getInt()); int l=b.getInt(), t=b.getInt(), r=b.getInt(), bottom=b.getInt(), w=b.getInt(), h=b.getInt(), length=b.getInt();
                dimensions(w,h); require(l>=0&&t>=0&&r<=7680&&bottom<=4320&&r-l==w&&bottom-t==h&&length>0&&length==size-48);
                if(codec==0)require((long)w*h*4==length);
            }
            case 6 -> { require(size>=16); id(b.getInt()); b.getInt(); counted(b.getInt(), size, 16, 16); }
            case 7 -> { require(size>=32); id(b.getInt()); id(b.getInt()); b.position(28); counted(b.getInt(), size, 32, 8); }
            case 8 -> { require(size==28); id(b.getInt()); id(b.getInt()); }
            case 9 -> { require(size>=16); id(b.getInt()); id(b.getInt()); counted(b.getInt(), size, 16, 8); }
            case 11 -> { require(size==12); id(b.getInt()); }
            case 12 -> {
                require(size>=24); int w=b.getInt(),h=b.getInt(),x=b.getInt(),y=b.getInt(),length=b.getInt();
                require(w>=0&&w<=512&&h>=0&&h<=512&&((w==0)==(h==0))&&length==(long)w*h*4&&length==size-24);
                require(w==0||(x>=0&&x<w&&y>=0&&y<h));
            }
            case 13 -> { require(size==12); require(b.getInt()>=0&&b.getInt()>=0); }
            case 14 -> require(size==12);
            default -> throw new IOException("Unsupported RDP graphics command");
        }
        return opcode;
    }
    private static void dimensions(int w,int h) throws IOException { require(w>0&&w<=7680&&h>0&&h<=4320); }
    private static void id(int value) throws IOException { require(value>=0&&value<=65535); }
    private static void format(int value) throws IOException { require(value==0x20||value==0x21); }
    private static void counted(int count,int size,int base,int stride) throws IOException { require(count>0&&count<=65536&&base+(long)count*stride==size); }
    private static void require(boolean valid) throws IOException { if(!valid)throw new IOException("Malformed RDP graphics command"); }

    private void requireOpen() throws IOException {
        if (closed || failed) throw new IOException("RDP audit journal is closed or failed");
    }

    /** 异常时不写 END，保留源文件供故障恢复。 */
    public synchronized void abort() throws IOException {
        failed = true;
        close();
    }

    public synchronized byte[] finishInMemory() throws IOException {
        return finishInMemory(System.nanoTime());
    }

    public synchronized byte[] finishInMemory(long receivedAt) throws IOException {
        requireOpen();
        if (file != null || frameOpen || !pending.isEmpty()) throw new IOException("Incomplete in-memory RDP journal");
        byte[] record = encode(END, new byte[0], receivedAt);
        closed = true;
        return record;
    }

    @Override public synchronized void close() throws IOException {
        if (closed) return;
        try {
            if (!failed) {
                if (frameOpen || (buffered && !pending.isEmpty()))
                    throw new IOException("RDP session ended inside a graphics transaction; recover committed prefix");
                append(END, new byte[0]);
                if (file != null) file.force(true);
            }
        } finally { closed = true; pending.clear(); if (file != null) file.close(); }
    }
}
