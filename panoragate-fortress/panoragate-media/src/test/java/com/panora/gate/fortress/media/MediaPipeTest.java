package com.panora.gate.fortress.media;

import com.alibaba.fastjson2.JSONObject;
import dev.onvoid.webrtc.internal.NativeLoader;
import dev.onvoid.webrtc.media.FourCC;
import dev.onvoid.webrtc.media.video.NativeI420Buffer;
import dev.onvoid.webrtc.media.video.VideoBufferConverter;
import org.junit.jupiter.api.Test;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class MediaPipeTest {
    @Test
    void roundTripsCommandsAndFull1080pFrame() throws Exception {
        int[] pixels = new int[1920 * 1080];
        Arrays.fill(pixels, 0xff123456);
        pixels[pixels.length - 1] = 0xffaabbcc;
        var frame = MediaPipe.fromRgb(1920, 1080, 123456789L, pixels);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        var output = new DataOutputStream(bytes);
        JSONObject command = new JSONObject();
        command.put("type", "send");
        command.put("payload", "中文输入");
        MediaPipe.writeCommand(output, command);
        MediaPipe.writeFrame(output, frame);
        var input = new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()));
        assertEquals(command, MediaPipe.read(input).command());
        var actual = MediaPipe.read(input).frame();
        assertEquals(1920, actual.width());
        assertEquals(1080, actual.height());
        assertEquals(123456789L, actual.timestampNs());
        assertArrayEquals(frame.bgra(), actual.bgra());
        assertEquals(0x56, Byte.toUnsignedInt(actual.bgra()[0]));
        assertEquals(0x12, Byte.toUnsignedInt(actual.bgra()[2]));
        assertEquals(0xffaabbcc, ByteBuffer.wrap(actual.bgra()).order(ByteOrder.LITTLE_ENDIAN)
                .getInt(actual.bgra().length - 4));
        assertNull(MediaPipe.read(input));
    }

    @Test
    void padsOddEdgesByRepeatingPixelsWithoutDownscaling() {
        var frame = MediaPipe.fromRgb(3, 1, 0, new int[]{0xff0000, 0x00ff00, 0x0000ff});
        assertEquals(4, frame.width());
        assertEquals(2, frame.height());
        int[] actual = new int[8];
        ByteBuffer.wrap(frame.bgra()).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(actual);
        assertArrayEquals(new int[]{0xff0000, 0x00ff00, 0x0000ff, 0x0000ff,
                0xff0000, 0x00ff00, 0x0000ff, 0x0000ff}, actual);
    }

    @Test
    void rejectsUnboundedMalformedAndTruncatedPackets() throws Exception {
        assertThrows(IOException.class, () -> read(99, 10, new byte[10]));
        assertThrows(IOException.class, () -> read(MediaPipe.COMMAND, MediaPipe.MAX_COMMAND + 1, new byte[0]));
        assertThrows(EOFException.class, () -> read(MediaPipe.COMMAND, 100, new byte[2]));
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        var output = new DataOutputStream(body);
        output.writeInt(1920);
        output.writeInt(1080);
        output.writeLong(0);
        assertThrows(IOException.class, () -> read(MediaPipe.FRAME, 20, body.toByteArray()));
        assertThrows(EOFException.class, () -> read(MediaPipe.FRAME, 1920 * 1080 * 4 + 16, body.toByteArray()));
        assertThrows(IllegalArgumentException.class, () -> MediaPipe.fromRgb(0, 1080, 0, new int[0]));
        assertThrows(IllegalArgumentException.class, () -> MediaPipe.fromRgb(1920, 1080, 0, new int[3]));
    }

    @Test
    void nativeRgbConversionPreservesRedGreenAndBlue() throws Exception {
        NativeLoader.loadLibrary("webrtc-java");
        var frame = MediaPipe.fromRgb(6, 2, 0, new int[]{
                0xff0000, 0xff0000, 0x00ff00, 0x00ff00, 0x0000ff, 0x0000ff,
                0xff0000, 0xff0000, 0x00ff00, 0x00ff00, 0x0000ff, 0x0000ff});
        NativeI420Buffer converted = NativeI420Buffer.allocate(6, 2);
        try {
            VideoBufferConverter.convertToI420(frame.bgra(), converted, FourCC.ARGB);
            assertEquals(82, Byte.toUnsignedInt(converted.getDataY().get(0)), 3);
            assertEquals(144, Byte.toUnsignedInt(converted.getDataY().get(2)), 3);
            assertEquals(41, Byte.toUnsignedInt(converted.getDataY().get(4)), 3);
            assertEquals(90, Byte.toUnsignedInt(converted.getDataU().get(0)), 3);
            assertEquals(54, Byte.toUnsignedInt(converted.getDataU().get(1)), 3);
            assertEquals(240, Byte.toUnsignedInt(converted.getDataU().get(2)), 3);
            assertEquals(240, Byte.toUnsignedInt(converted.getDataV().get(0)), 3);
            assertEquals(34, Byte.toUnsignedInt(converted.getDataV().get(1)), 3);
            assertEquals(110, Byte.toUnsignedInt(converted.getDataV().get(2)), 3);
        } finally { converted.release(); }
    }

    private static MediaPipe.Message read(int type, int size, byte[] body) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        var output = new DataOutputStream(bytes);
        output.writeInt(type);
        output.writeInt(size);
        output.write(body);
        return MediaPipe.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
    }
}
