package com.panora.gate.fortress.protocol.vnc;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/** Frames RFB messages without decoding or allocating a framebuffer. Pixel format is BGRX32 LE. */
final class RfbStreamReader {
    static final int MAX_BYTES = 128 * 1024 * 1024;
    private final DataInputStream input;
    private int width, height;
    private long updateBytes;

    RfbStreamReader(InputStream input, int width, int height) {
        this.input = new DataInputStream(input); this.width = width; this.height = height;
    }
    int width() { return width; }
    int height() { return height; }

    List<byte[]> readUpdate() throws IOException {
        input.readUnsignedByte();
        int count = input.readUnsignedShort();
        List<byte[]> rectangles = new ArrayList<>(Math.min(count, 1024));
        updateBytes = 0;
        for (int i = 0; i < count; i++) {
            byte[] header = new byte[12]; input.readFully(header);
            ByteBuffer view = ByteBuffer.wrap(header);
            int x = Short.toUnsignedInt(view.getShort()), y = Short.toUnsignedInt(view.getShort());
            int w = Short.toUnsignedInt(view.getShort()), h = Short.toUnsignedInt(view.getShort());
            int encoding = view.getInt();
            if (encoding == -224) break;
            if (updateBytes > MAX_BYTES - 12) throw new IOException("RFB update exceeds memory limit");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            bytes.write(header);
            switch (encoding) {
                case 0 -> { bounds(x, y, w, h); copy(bytes, (long) w * h * 4); }
                case 1 -> { bounds(x, y, w, h); copy(bytes, 4); }
                case 2 -> {
                    bounds(x, y, w, h);
                    int subrectangles = input.readInt();
                    new DataOutputStream(bytes).writeInt(subrectangles);
                    if (subrectangles < 0) throw new IOException("Invalid RRE rectangle count");
                    copy(bytes, 4L + subrectangles * 12L);
                }
                case 5 -> {
                    bounds(x, y, w, h);
                    for (int ty = 0; ty < h; ty += 16) for (int tx = 0; tx < w; tx += 16) {
                        if (updateBytes + bytes.size() >= MAX_BYTES) throw new IOException("RFB update exceeds memory limit");
                        int flags = input.readUnsignedByte(); bytes.write(flags);
                        if ((flags & ~31) != 0) throw new IOException("Invalid Hextile flags");
                        if ((flags & 1) != 0) copy(bytes, (long) Math.min(16, w - tx) * Math.min(16, h - ty) * 4);
                        else {
                            if ((flags & 2) != 0) copy(bytes, 4);
                            if ((flags & 4) != 0) copy(bytes, 4);
                            if ((flags & 8) != 0) {
                                int subrectangles = input.readUnsignedByte(); bytes.write(subrectangles);
                                copy(bytes, (long) subrectangles * ((flags & 16) != 0 ? 6 : 2));
                            }
                        }
                    }
                }
                case 6 -> {
                    bounds(x, y, w, h);
                    int length = input.readInt(); new DataOutputStream(bytes).writeInt(length); copy(bytes, length);
                }
                case -223 -> { validateDimensions(w, h); width = w; height = h; }
                case -239 -> {
                    if (w > 512 || h > 512 || (w > 0 && x >= w) || (h > 0 && y >= h)) throw new IOException("Invalid RFB cursor");
                    copy(bytes, (long) w * h * 4 + (long) ((w + 7) / 8) * h);
                }
                case -232 -> { /* PointerPos */ }
                default -> throw new IOException("Unnegotiated RFB encoding: " + encoding);
            }
            updateBytes += bytes.size();
            if (updateBytes > MAX_BYTES) throw new IOException("RFB update exceeds memory limit");
            rectangles.add(bytes.toByteArray());
        }
        return rectangles;
    }

    private void copy(ByteArrayOutputStream output, long length) throws IOException {
        if (length < 0 || length > MAX_BYTES - updateBytes - output.size()) throw new IOException("RFB payload exceeds memory limit");
        byte[] buffer = new byte[(int) Math.min(64 * 1024, length)];
        while (length > 0) { int count = (int) Math.min(buffer.length, length); input.readFully(buffer, 0, count); output.write(buffer, 0, count); length -= count; }
    }
    private void bounds(int x, int y, int w, int h) throws IOException {
        if (w <= 0 || h <= 0 || x > width - w || y > height - h) throw new IOException("RFB rectangle outside desktop");
    }
    static void validateDimensions(int width, int height) throws IOException {
        if (width < 1 || height < 1 || width > 7680 || height > 4320) throw new IOException("Unsupported VNC desktop: " + width + "x" + height);
    }
}
