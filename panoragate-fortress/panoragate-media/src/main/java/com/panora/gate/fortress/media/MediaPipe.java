package com.panora.gate.fortress.media;

import com.alibaba.fastjson2.JSONObject;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Length-delimited commands and raw BGRA pixels on the owned child process's stdin. */
public final class MediaPipe {
    static final int COMMAND = 1;
    static final int FRAME = 2;
    static final int MAX_COMMAND = 2 * 1024 * 1024;
    static final int MAX_WIDTH = 7680;
    static final int MAX_HEIGHT = 4320;

    private MediaPipe() { }

    public record RawFrame(int width, int height, long timestampNs, byte[] bgra) { }
    record Message(JSONObject command, RawFrame frame) { }

    /** Padding an odd desktop edge preserves every source pixel; no resolution reduction. */
    public static RawFrame fromRgb(int width, int height, long timestampNs, int[] pixels) {
        validateDimensions(width, height);
        if (pixels.length < Math.multiplyExact(width, height)) throw new IllegalArgumentException("Incomplete VNC frame");
        int codedWidth = (width + 1) & ~1;
        int codedHeight = (height + 1) & ~1;
        byte[] bytes = new byte[Math.multiplyExact(Math.multiplyExact(codedWidth, codedHeight), 4)];
        var target = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
        if (codedWidth == width && codedHeight == height) {
            target.put(pixels, 0, width * height);
        } else {
            for (int y = 0; y < codedHeight; y++) {
                int offset = Math.min(y, height - 1) * width;
                target.put(pixels, offset, width);
                if (codedWidth != width) target.put(pixels[offset + width - 1]);
            }
        }
        return new RawFrame(codedWidth, codedHeight, timestampNs, bytes);
    }

    static void writeCommand(DataOutputStream output, JSONObject command) throws IOException {
        byte[] bytes = command.toJSONString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length == 0 || bytes.length > MAX_COMMAND) throw new IOException("Media command too large");
        output.writeInt(COMMAND);
        output.writeInt(bytes.length);
        output.write(bytes);
        output.flush();
    }

    static void writeFrame(DataOutputStream output, RawFrame frame) throws IOException {
        validateFrame(frame);
        output.writeInt(FRAME);
        output.writeInt(16 + frame.bgra.length);
        output.writeInt(frame.width);
        output.writeInt(frame.height);
        output.writeLong(frame.timestampNs);
        output.write(frame.bgra);
        output.flush();
    }

    static Message read(DataInputStream input) throws IOException {
        int first = input.read();
        if (first == -1) return null;
        int type = (first << 24) | (input.readUnsignedByte() << 16) | (input.readUnsignedByte() << 8) | input.readUnsignedByte();
        int size = input.readInt();
        if (type == COMMAND) {
            if (size <= 0 || size > MAX_COMMAND) throw new IOException("Invalid media command size");
            byte[] bytes = new byte[size];
            input.readFully(bytes);
            return new Message(JSONObject.parseObject(new String(bytes, StandardCharsets.UTF_8)), null);
        }
        if (type != FRAME || size < 20 || size > MAX_WIDTH * MAX_HEIGHT * 4 + 16) {
            throw new IOException("Invalid media pipe packet");
        }
        int width = input.readInt();
        int height = input.readInt();
        long timestamp = input.readLong();
        validateDimensions(width, height);
        int expected = Math.multiplyExact(Math.multiplyExact(width, height), 4);
        if ((width & 1) != 0 || (height & 1) != 0 || size != expected + 16) throw new IOException("Invalid raw frame dimensions/size");
        byte[] pixels = new byte[expected];
        input.readFully(pixels);
        return new Message(null, new RawFrame(width, height, timestamp, pixels));
    }

    private static void validateFrame(RawFrame frame) {
        validateDimensions(frame.width, frame.height);
        if ((frame.width & 1) != 0 || (frame.height & 1) != 0
                || frame.bgra.length != Math.multiplyExact(Math.multiplyExact(frame.width, frame.height), 4)) {
            throw new IllegalArgumentException("Invalid BGRA frame");
        }
    }

    private static void validateDimensions(int width, int height) {
        if (width < 1 || height < 1 || width > MAX_WIDTH || height > MAX_HEIGHT) {
            throw new IllegalArgumentException("Invalid desktop dimensions: " + width + "x" + height);
        }
    }
}
