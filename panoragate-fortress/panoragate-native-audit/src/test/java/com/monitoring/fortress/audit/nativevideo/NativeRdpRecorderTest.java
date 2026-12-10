package com.monitoring.fortress.audit.nativevideo;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.zip.CRC32;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "fortress.audit.test-native", matches = "true")
class NativeRdpRecorderTest {
    @TempDir Path directory;
    // Three low-delay H.264 access units (red, green, blue); only the first is
    // IDR. Generated from 16x16 RGB frames using x264 baseline, no B frames.
    private static final byte[] AVC = Base64.getDecoder().decode(
            "AAAAAQkQAAAAAWdCwAraehAAAAMAEAAAAwFI8SJqAAAAAWjOD8gAAAFliIQ6EYoAAhjxwABA9jgACHlgAAAAAQkwAAABQZogLqEcUAAQuI4AAjdxwABI3pptt/AAAAABCTAAAAFBmkAuo3FAAFDmOAAJVEcAAQUc");

    @Test void restoresSurfacesPlanarCachesCursorAndResize() throws Exception {
        Path source = directory.resolve("RDP-审计源-🖥.smrg"), video = directory.resolve("RDP-录像.mp4");
        Journal journal = new Journal(16, 16);
        journal.start(1, 0);
        journal.command(0, ints(2, 1, 16, 16, 0x20));
        journal.command(0, ints(4, 1, 0, 0, 0, 0));
        journal.command(0, surface(1, 0, 0, 0, 0, 16, 16, pixels(16, 16, 255, 0, 0)));
        journal.frame(1, 0);
        journal.start(2, 100_000);
        journal.command(100_000, fill(1, 0xFF0000FF, 0, 0, 16, 16));
        journal.command(100_000, fill(1, 0x0000FFFF, 0, 0, 8, 16));
        journal.command(100_000, ints(7, 1, 1, 0, 0, 8, 16, 1, 4, 0));
        journal.command(100_000, ints(8, 1, 7, 0, 0, 8, 8));
        journal.command(100_000, fill(1, 0x00FF00FF, 0, 0, 16, 16));
        journal.command(100_000, ints(9, 7, 1, 1, 8, 8));
        journal.command(100_000, surface(1, 10, 0, 0, 0, 8, 8, planar(8, 8, 0, 0, 255, false)));
        journal.command(100_000, surface(1, 10, 0, 8, 0, 8, 8, planar(8, 8, 255, 255, 0, true)));
        journal.metadata(4, 100_000, "{\"type\":\"key\",\"code\":\"KeyA\"}");
        journal.frame(2, 100_000);
        journal.start(3, 200_000);
        journal.command(200_000, concat(ints(12, 4, 4, 0, 0, 64), pixels(4, 4, 255, 255, 255)));
        journal.command(200_000, ints(13, 12, 12));
        journal.frame(3, 200_000);
        journal.start(4, 300_000);
        journal.command(300_000, ints(1, 18, 14));
        journal.command(300_000, ints(2, 2, 2, 2, 0x20));
        journal.command(300_000, surface(2, 0, 0, 0, 0, 2, 2, pixels(2, 2, 255, 0, 255)));
        journal.command(300_000, ints(4, 2, 16, 0, 0, 0));
        journal.frame(4, 300_000);
        journal.start(5, 400_000);
        journal.command(400_000, ints(3, 2));
        journal.command(400_000, ints(10, 7));
        journal.command(400_000, ints(11, 1, 0));
        journal.command(400_000, ints(12, 0, 0, 0, 0, 0));
        journal.frame(5, 400_000);
        Files.write(source, journal.end(500_000));
        encode(source, video, 5);
        long[] verified = NativeRdpRecorder.verify(video, 5);
        assertEquals(18, verified[2]); assertEquals(16, verified[3]);
        byte[] decoded = decode(video);
        if (decoded != null) {
            rgb(decoded, 18, 16, 0, 3, 3, 255, 0, 0);
            rgb(decoded, 18, 16, 1, 3, 3, 0, 0, 255);
            rgb(decoded, 18, 16, 1, 11, 3, 255, 255, 0);
            rgb(decoded, 18, 16, 1, 3, 11, 0, 255, 0);
            rgb(decoded, 18, 16, 1, 11, 11, 255, 0, 0);
            rgb(decoded, 18, 16, 2, 13, 13, 255, 255, 255);
            rgb(decoded, 18, 16, 3, 3, 3, 255, 255, 255);
            rgb(decoded, 18, 16, 3, 17, 0, 255, 0, 255);
            rgb(decoded, 18, 16, 4, 17, 0, 0, 0, 0);
            rgb(decoded, 18, 16, 4, 3, 15, 0, 0, 0);
        }
    }

    @Test void decodesAvc420ReferenceFramesAndCopiesOnlyChangedRegions() throws Exception {
        List<byte[]> units = accessUnits(AVC); assertEquals(3, units.size());
        Path source = directory.resolve("avc420.smrg"), video = directory.resolve("avc420.mp4");
        Journal journal = new Journal(16, 16);
        for (int i = 0; i < 3; i++) {
            long time = i * 100_000L; journal.start(i + 1, time);
            if (i == 0) {
                journal.command(time, ints(2, 3, 16, 16, 0x20));
                journal.command(time, ints(4, 3, 0, 0, 0, 0));
            }
            int left = i == 2 ? 8 : 0, right = i == 1 ? 8 : 16;
            journal.command(time, surface(3, 11, 0, 0, 0, 16, 16, avc(units.get(i), left, 0, right, 16)));
            journal.frame(i + 1, time);
        }
        Files.write(source, journal.end(300_000)); encode(source, video, 3);
        byte[] decoded = decode(video);
        if (decoded != null) {
            rgb(decoded, 16, 16, 0, 4, 8, 255, 0, 0);
            rgb(decoded, 16, 16, 1, 4, 8, 0, 255, 0);
            rgb(decoded, 16, 16, 1, 12, 8, 255, 0, 0);
            rgb(decoded, 16, 16, 2, 4, 8, 0, 255, 0);
            rgb(decoded, 16, 16, 2, 12, 8, 0, 0, 255);
        }
    }

    @Test void incompleteFrameNeverAppearsInEarlierVideoSamples() throws Exception {
        Path source = directory.resolve("atomic.smrg"), video = directory.resolve("atomic.mp4");
        Journal journal = new Journal(16, 16);
        journal.start(1, 0);journal.command(0, ints(2, 1, 16, 16, 0x20));journal.command(0, ints(4, 1, 0, 0, 0, 0));
        journal.command(0, fill(1, 0x0000FFFF, 0, 0, 16, 16));journal.frame(1, 0);
        journal.start(2, 50_000);journal.command(50_000, fill(1, 0xFF0000FF, 0, 0, 16, 16));
        journal.metadata(4, 100_000, "{\"type\":\"mouse\",\"x\":0,\"y\":0}");
        journal.command(150_000, fill(1, 0x00FF00FF, 0, 0, 16, 16));journal.frame(2, 200_000);
        Files.write(source, journal.end(300_000));encode(source, video, 2);
        assertEquals(200_000, NativeRdpRecorder.verify(video, 2)[1]);
        byte[] decoded = decode(video);
        if (decoded != null) {
            rgb(decoded, 16, 16, 0, 8, 8, 255, 0, 0);
            rgb(decoded, 16, 16, 1, 8, 8, 0, 255, 0);
        }
    }

    @Test void compositesAlphaAndConvertsCopiesIntoOpaqueSurfaces() throws Exception {
        Path source = directory.resolve("alpha.smrg"), video = directory.resolve("alpha.mp4");
        Journal journal = new Journal(16, 16);journal.start(1, 0);
        journal.command(0, ints(2, 1, 16, 16, 0x20));journal.command(0, ints(4, 1, 0, 0, 0, 0));
        journal.command(0, fill(1, 0x0000FFFF, 0, 0, 16, 16));
        journal.command(0, ints(2, 2, 16, 16, 0x21));journal.command(0, ints(4, 2, 0, 0, 0, 0));
        byte[] halfBlue = pixels(16, 16, 0, 0, 255);
        for (int i = 3; i < halfBlue.length; i += 4) halfBlue[i] = (byte) 128;
        journal.command(0, concat(ints(5, 2, 0, 0, 0x21, 0, 0, 16, 16, 16, 16, halfBlue.length), halfBlue));journal.frame(1, 0);
        journal.start(2, 100_000);journal.command(100_000, ints(8, 2, 9, 0, 0, 16, 16));
        journal.command(100_000, ints(9, 9, 1, 1, 0, 0));journal.command(100_000, ints(3, 2));journal.frame(2, 100_000);
        journal.start(3, 200_000);journal.command(200_000, ints(2, 3, 16, 16, 0x21));
        journal.command(200_000, fill(3, 0x00FF0080, 0, 0, 16, 16));
        journal.command(200_000, ints(7, 3, 1, 0, 0, 16, 16, 1, 0, 0));journal.command(200_000, ints(3, 3));journal.frame(3, 200_000);
        journal.start(4, 300_000);journal.command(300_000, ints(2, 4, 16, 16, 0x20));journal.command(300_000, ints(4, 4, 0, 0, 0, 0));journal.frame(4, 300_000);
        Files.write(source, journal.end(400_000));encode(source, video, 4);
        byte[] decoded = decode(video);
        if (decoded != null) {
            rgb(decoded, 16, 16, 0, 8, 8, 127, 0, 128);
            rgb(decoded, 16, 16, 1, 8, 8, 0, 0, 255);
            rgb(decoded, 16, 16, 2, 8, 8, 0, 255, 0);
            rgb(decoded, 16, 16, 3, 8, 8, 255, 255, 255);
        }
    }

    @Test void rejectsCorruptionUnsupportedCodecsInvalidBoundsAndIncompleteFrames() throws Exception {
        List<byte[]> invalidCommands = List.of(ints(99), ints(2, 1, 9000, 16, 0x20),
                surface(1, 14, 0, 0, 0, 16, 16, new byte[]{1}),
                surface(1, 10, 0, 0, 0, 16, 16, new byte[]{0x30, 0}),
                surface(1, 11, 0, 0, 0, 16, 16, avc(accessUnits(AVC).get(0), 0, 0, 17, 16)));
        for (int i = 0; i < invalidCommands.size(); i++) {
            Journal journal = new Journal(16, 16);journal.start(1, 0);
            journal.command(0, ints(2, 1, 16, 16, 0x20));journal.command(0, invalidCommands.get(i));journal.frame(1, 0);
            Path source = directory.resolve("bad-" + i + ".smrg");Files.write(source, journal.end(100_000));
            try (NativeRdpRecorder task = new NativeRdpRecorder(source, directory.resolve("bad-" + i + ".mp4"), 10, 1000, "libx264")) {
                assertThrows(IOException.class, task::run);
            }
        }
        Journal unfinished = new Journal(16, 16); unfinished.start(1, 0);
        Path source = directory.resolve("incomplete.smrg");Files.write(source, unfinished.end(100_000));
        try (NativeRdpRecorder task = new NativeRdpRecorder(source, directory.resolve("incomplete.mp4"), 10, 1000, "libx264")) {
            assertThrows(IOException.class, task::run);
        }
        Journal valid = new Journal(16, 16);valid.start(1, 0);valid.frame(1, 0);
        byte[] corrupt = valid.end(100_000);corrupt[corrupt.length - 1] ^= 1;Files.write(source, corrupt);
        try (NativeRdpRecorder task = new NativeRdpRecorder(source, directory.resolve("corrupt.mp4"), 10, 1000, "libx264")) {
            assertThrows(IOException.class, task::run);
        }
    }

    private static byte[] avc(byte[] unit, int l, int t, int r, int b) {
        ByteBuffer meta = ByteBuffer.allocate(14).order(ByteOrder.LITTLE_ENDIAN);
        meta.putInt(1).putShort((short) l).putShort((short) t).putShort((short) r).putShort((short) b).put((byte) 20).put((byte) 100);
        return concat(meta.array(), unit);
    }
    private static List<byte[]> accessUnits(byte[] stream) {
        List<Integer> starts = new ArrayList<>();
        for (int i = 0; i < stream.length - 4; i++) {
            if (stream[i] == 0 && stream[i + 1] == 0 && stream[i + 2] == 0 && stream[i + 3] == 1 && (stream[i + 4] & 31) == 9) starts.add(i);
        }
        List<byte[]> units = new ArrayList<>();
        for (int i = 0; i < starts.size(); i++) units.add(Arrays.copyOfRange(stream, starts.get(i), i + 1 < starts.size() ? starts.get(i + 1) : stream.length));
        return units;
    }
    private static byte[] surface(int id, int codec, int context, int x, int y, int w, int h, byte[] data) {
        return concat(ints(5, id, codec, context, 0x20, x, y, x + w, y + h, w, h, data.length), data);
    }
    private static byte[] fill(int id, int bgra, int l, int t, int r, int b) { return ints(6, id, bgra, 1, l, t, r, b); }
    private static byte[] pixels(int width, int height, int red, int green, int blue) {
        byte[] data = new byte[width * height * 4];
        for (int i = 0; i < width * height; i++) { data[i * 4] = (byte) blue;data[i * 4 + 1] = (byte) green;data[i * 4 + 2] = (byte) red;data[i * 4 + 3] = (byte) 255; }
        return data;
    }
    private static byte[] planar(int width, int height, int red, int green, int blue, boolean rle) {
        ByteArrayOutputStream data = new ByteArrayOutputStream();data.write(rle ? 0x30 : 0x20);
        for (int color : new int[]{red, green, blue}) {
            if (!rle) { for (int i = 0; i < width * height; i++) data.write(color); }
            else {
                data.write(width << 4);for (int i = 0; i < width; i++) data.write(color);
                for (int y = 1; y < height; y++) data.write(width);
            }
        }
        return data.toByteArray();
    }
    private static byte[] ints(int... values) { ByteBuffer result = ByteBuffer.allocate(values.length * 4);for (int value : values) result.putInt(value);return result.array(); }
    private static byte[] concat(byte[]... values) { ByteArrayOutputStream result = new ByteArrayOutputStream();for (byte[] value : values) result.writeBytes(value);return result.toByteArray(); }
    private static void encode(Path source, Path video, long frames) throws Exception {
        try (NativeRdpRecorder task = new NativeRdpRecorder(source, video, 10, 1000, "libx264")) { task.run();assertEquals(2, task.getProgress()[3]);assertEquals(frames, task.getProgress()[2]); }
        assertEquals(frames, NativeRdpRecorder.verify(video, frames)[0]);
    }
    private byte[] decode(Path video) throws Exception {
        String ffmpeg = System.getProperty("fortress.audit.test-ffmpeg", "");if (ffmpeg.isBlank()) return null;
        Path rgb = video.resolveSibling(video.getFileName() + ".rgb");
        Process process = new ProcessBuilder(ffmpeg, "-v", "error", "-i", video.toString(), "-vsync", "0", "-f", "rawvideo", "-pix_fmt", "rgb24", "-y", rgb.toString()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        assertTrue(process.waitFor(15, TimeUnit.SECONDS));assertEquals(0, process.exitValue());return Files.readAllBytes(rgb);
    }
    private static void rgb(byte[] pixels, int width, int height, int frame, int x, int y, int r, int g, int b) {
        int position = ((frame * height + y) * width + x) * 3;int[] wanted = {r, g, b};
        for (int channel = 0; channel < 3; channel++) assertTrue(Math.abs(Byte.toUnsignedInt(pixels[position + channel]) - wanted[channel]) < 35,
                "Pixel mismatch at frame=" + frame + " x=" + x + " y=" + y + " channel=" + channel + " actual=" + Byte.toUnsignedInt(pixels[position + channel]));
    }
    private static final class Journal {
        final ByteArrayOutputStream output = new ByteArrayOutputStream();long sequence;
        Journal(int width, int height) { record(1, 0, ints(width, height)); }
        void start(int id, long time) { command(time, ints(14, id, 0)); }
        void command(long time, byte[] command) { record(2, time, command); }
        void frame(int id, long time) { record(3, time, ints(id)); }
        void metadata(int type, long time, String json) { record(type, time, json.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
        byte[] end(long time) { record(5, time, new byte[0]);return output.toByteArray(); }
        void record(int type, long time, byte[] payload) {
            ByteBuffer record = ByteBuffer.allocate(32 + payload.length);
            record.putInt(0x534D5247).put((byte) 1).put((byte) type).putShort((short) 0).putLong(++sequence).putLong(time).putInt(payload.length).putInt(0).put(payload);
            CRC32 checksum = new CRC32();checksum.update(record.array(), 0, 28);checksum.update(payload);record.putInt(28, (int) checksum.getValue());output.writeBytes(record.array());
        }
    }
}
