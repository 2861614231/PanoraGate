package com.monitoring.fortress.audit.nativevideo;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Commit-driven VFR regressions. Optional independent FFmpeg verifies actual displayed colors. */
@EnabledIfSystemProperty(named = "fortress.audit.test-native", matches = "true")
class NativeAuditTimelineTest {
    @TempDir Path directory;

    @Test void lastCommitAndItsShortTailRemainVisibleInBothProtocols() throws Exception {
        for (boolean rdp : new boolean[]{false, true}) {
            Journal journal = new Journal(rdp);
            journal.color(0, 255, 0, 0); journal.color(100_000, 0, 0, 255);
            Video video = encode(journal, journal.end(110_000), "final", 2, 100_000, 110_000);
            video.pixel(0, 8, 8, 255, 0, 0); video.pixel(1, 8, 8, 0, 0, 255);
        }
    }

    @Test void transientCommitsBetweenNominalFpsTicksArePreserved() throws Exception {
        for (boolean rdp : new boolean[]{false, true}) {
            Journal journal = new Journal(rdp);
            journal.color(0, 255, 0, 0); journal.color(10_000, 0, 0, 255); journal.color(20_000, 0, 255, 0);
            Video video = encode(journal, journal.end(110_000), "transient", 3, 20_000, 110_000);
            video.pixel(0, 8, 8, 255, 0, 0); video.pixel(1, 8, 8, 0, 0, 255); video.pixel(2, 8, 8, 0, 255, 0);
        }
    }

    @Test void separateCommitsWithEqualTimestampsKeepOrderAndPositiveDurations() throws Exception {
        for (boolean rdp : new boolean[]{false, true}) {
            Journal journal = new Journal(rdp);
            journal.color(0, 255, 0, 0); journal.color(0, 0, 0, 255); journal.color(0, 0, 255, 0);
            Video video = encode(journal, journal.end(0), "same-time", 3, 2, 3);
            video.pixel(0, 8, 8, 255, 0, 0); video.pixel(1, 8, 8, 0, 0, 255); video.pixel(2, 8, 8, 0, 255, 0);
        }
    }

    @Test void rectangleAndGraphicsTransactionsNeverPublishPartialPictures() throws Exception {
        for (boolean rdp : new boolean[]{false, true}) {
            Journal journal = new Journal(rdp); journal.color(0, 255, 0, 0);
            journal.start(10_000);
            journal.area(10_000, 0, 0, 8, 16, 0, 0, 255);
            journal.area(20_000, 8, 0, 8, 16, 0, 0, 255);
            journal.commit(30_000);
            Video video = encode(journal, journal.end(40_000), "transaction", 2, 30_000, 40_000);
            video.pixel(0, 4, 8, 255, 0, 0); video.pixel(0, 12, 8, 255, 0, 0);
            video.pixel(1, 4, 8, 0, 0, 255); video.pixel(1, 12, 8, 0, 0, 255);
        }
    }

    @Test void standaloneRdpAndLocalVncCursorMovesRemainVisible() throws Exception {
        for (boolean rdp : new boolean[]{false, true}) {
            Journal journal = new Journal(rdp);
            journal.start(0); journal.area(0, 0, 0, 16, 16, 255, 0, 0);
            journal.cursor(0); journal.commit(0);
            journal.pointer(10_000, 6, 6); journal.pointer(20_000, 12, 12);
            Video video = encode(journal, journal.end(25_000), "cursor", 3, 20_000, 25_000);
            video.pixel(0, 0, 0, 255, 255, 255); video.pixel(0, 6, 6, 255, 0, 0);
            video.pixel(1, 6, 6, 255, 255, 255); video.pixel(1, 12, 12, 255, 0, 0);
            video.pixel(2, 12, 12, 255, 255, 255); video.pixel(2, 6, 6, 255, 0, 0);
        }
    }

    @Test void initOnlyJournalAndLongStaticTailHaveContinuousExactDuration() throws Exception {
        for (boolean rdp : new boolean[]{false, true}) {
            Journal journal = new Journal(rdp);
            Video video = encode(journal, journal.end(3_250_000), "init-only", 4, 3_000_000, 3_250_000);
            video.pixel(0, 8, 8, 0, 0, 0); video.pixel(3, 8, 8, 0, 0, 0);
        }
    }

    @Test void recoveredPrefixKeepsItsFinalCommitAndPreservesOriginalJournal() throws Exception {
        for (boolean rdp : new boolean[]{false, true}) {
            Journal journal = new Journal(rdp); journal.color(0, 255, 0, 0); journal.color(10_000, 0, 0, 255);
            journal.start(20_000); journal.area(20_000, 0, 0, 16, 16, 0, 255, 0);
            byte[] original = journal.output.toByteArray();
            Path source = directory.resolve((rdp ? "rdp" : "vnc") + "-crash.journal"), recovered = source.resolveSibling(source.getFileName() + ".recovered");
            Files.write(source, original);
            if (rdp) assertFalse(RdpJournalRecovery.recover(source, recovered).complete());
            else assertFalse(VncJournalRecovery.recover(source, recovered).complete());
            assertArrayEquals(original, Files.readAllBytes(source));
            Video video = encode(journal, Files.readAllBytes(recovered), "recovered", 2, 10_000, 10_001);
            video.pixel(1, 8, 8, 0, 0, 255);
        }
    }

    @Test void planarAlphaUsesDestinationSurfaceFormatAsFreeRdpDoes() throws Exception {
        Journal journal = new Journal(true); journal.start(0);
        journal.area(0, 0, 0, 16, 16, 255, 0, 0);
        journal.command(0, ints(2, 2, 16, 16, 0x21)); journal.command(0, ints(4, 2, 0, 0, 0, 0));
        ByteArrayOutputStream planar = new ByteArrayOutputStream(); planar.write(0);
        for (int value : new int[]{128, 0, 0, 255}) for (int i = 0; i < 256; i++) planar.write(value);
        journal.command(0, concat(ints(5, 2, 10, 0, 0x20, 0, 0, 16, 16, 16, 16, planar.size()), planar.toByteArray()));
        journal.commit(0);
        Video video = encode(journal, journal.end(10_000), "planar-alpha", 1, 0, 10_000);
        video.pixel(0, 8, 8, 127, 0, 128);
    }

    private Video encode(Journal journal, byte[] bytes, String label, long frames, long lastPts, long duration) throws Exception {
        Path source = directory.resolve((journal.rdp ? "rdp-" : "vnc-") + label + ".journal"), video = source.resolveSibling(source.getFileName() + ".mp4");
        Files.write(source, bytes);
        try (NativeVncRecorder task = new NativeVncRecorder(source, video, 15, 1000, "libx264")) {
            task.run(); assertEquals(2, task.getProgress()[3]); assertEquals(frames, task.getProgress()[2]);
        }
        long[] verified = NativeVncRecorder.verify(video, frames);
        assertEquals(lastPts, verified[1], label); assertEquals(duration, verified[4], label);
        String ffmpeg = System.getProperty("fortress.audit.test-ffmpeg", ""); byte[] rgb = null;
        if (!ffmpeg.isBlank()) {
            Path decoded = video.resolveSibling(video.getFileName() + ".rgb");
            Process process = new ProcessBuilder(ffmpeg, "-v", "error", "-i", video.toString(), "-vsync", "0", "-f", "rawvideo", "-pix_fmt", "rgb24", "-y", decoded.toString()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
            assertTrue(process.waitFor(15, TimeUnit.SECONDS)); assertEquals(0, process.exitValue());
            rgb = Files.readAllBytes(decoded); assertEquals(frames * 16 * 16 * 3, rgb.length);
            Path probe = Path.of(ffmpeg).resolveSibling("ffprobe" + (ffmpeg.endsWith(".exe") ? ".exe" : ""));
            if (Files.isRegularFile(probe)) {
                Process inspect = new ProcessBuilder(probe.toString(), "-v", "error", "-select_streams", "v:0", "-show_entries", "stream=duration", "-of", "default=noprint_wrappers=1:nokey=1", video.toString()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
                String seconds = new String(inspect.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).trim();
                assertTrue(inspect.waitFor(15, TimeUnit.SECONDS)); assertEquals(0, inspect.exitValue());
                assertEquals(duration, Math.round(Double.parseDouble(seconds) * 1_000_000), label + " independent stream duration");
            }
        }
        return new Video(rgb);
    }
    private record Video(byte[] rgb) {
        void pixel(int frame, int x, int y, int r, int g, int b) {
            if (rgb == null) return;
            int offset = ((frame * 16 + y) * 16 + x) * 3; int[] expected = {r, g, b};
            for (int channel = 0; channel < 3; channel++) assertTrue(Math.abs(Byte.toUnsignedInt(rgb[offset + channel]) - expected[channel]) < 35,
                    "frame=" + frame + " pixel=" + x + "," + y + " actual=" + Arrays.toString(Arrays.copyOfRange(rgb, offset, offset + 3)));
        }
    }
    private static final class Journal {
        final boolean rdp; final ByteArrayOutputStream output = new ByteArrayOutputStream(); long sequence; int frame; boolean created;
        Journal(boolean rdp) { this.rdp = rdp; record(1, 0, ints(16, 16)); }
        void record(int type, long time, byte[] payload) { output.writeBytes(rdp ? RdpAuditJournal.packet(type, ++sequence, time, payload) : VncAuditJournal.packet(type, ++sequence, time, payload)); }
        void command(long time, byte[] payload) { record(2, time, payload); }
        void start(long time) {
            if (rdp) {
                command(time, ints(14, ++frame, 0));
                if (!created) { command(time, ints(2, 1, 16, 16, 0x20)); command(time, ints(4, 1, 0, 0, 0, 0)); created = true; }
            }
        }
        void commit(long time) { record(3, time, rdp ? ints(frame) : new byte[0]); }
        void color(long time, int r, int g, int b) { start(time); area(time, 0, 0, 16, 16, r, g, b); commit(time); }
        void area(long time, int x, int y, int w, int h, int r, int g, int b) {
            if (rdp) command(time, ints(6, 1, (b << 24) | (g << 16) | (r << 8) | 255, 1, x, y, x + w, y + h));
            else command(time, rect(x, y, w, h, 0, pixels(w, h, r, g, b)));
        }
        void cursor(long time) {
            if (rdp) command(time, concat(ints(12, 2, 2, 0, 0, 16), pixels(2, 2, 255, 255, 255)));
            else command(time, rect(0, 0, 2, 2, -239, concat(pixels(2, 2, 255, 255, 255), new byte[]{(byte) 0xc0, (byte) 0xc0})));
        }
        void pointer(long time, int x, int y) {
            if (rdp) command(time, ints(13, x, y));
            else record(4, time, new byte[]{5, 0, (byte) (x >> 8), (byte) x, (byte) (y >> 8), (byte) y});
        }
        byte[] end(long time) { record(5, time, new byte[0]); return output.toByteArray(); }
    }
    private static byte[] ints(int... values) { ByteBuffer b = ByteBuffer.allocate(values.length * 4); for (int v : values) b.putInt(v); return b.array(); }
    private static byte[] concat(byte[] a, byte[] b) { byte[] result = Arrays.copyOf(a, a.length + b.length); System.arraycopy(b, 0, result, a.length, b.length); return result; }
    private static byte[] rect(int x, int y, int w, int h, int encoding, byte[] pixels) { return ByteBuffer.allocate(12 + pixels.length).putShort((short) x).putShort((short) y).putShort((short) w).putShort((short) h).putInt(encoding).put(pixels).array(); }
    private static byte[] pixels(int w, int h, int r, int g, int b) { byte[] data = new byte[w * h * 4]; for (int i = 0; i < data.length; i += 4) { data[i] = (byte) b; data[i + 1] = (byte) g; data[i + 2] = (byte) r; data[i + 3] = (byte) 255; } return data; }
}
