package com.panora.gate.fortress.protocol.rdp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "fortress.audit.test-native", matches = "true")
class RdpProtocolReplayNativeTest {
    @TempDir Path directory;

    @Test void replaysCapturedPdusToVerifiedMp4AndKeepsTheOriginal() throws Exception {
        verifyReplay(false);
    }

    @Test void interruptedSmrpReplaysOnlyCompleteFramesWithoutSealingTheSource() throws Exception {
        verifyReplay(true);
    }

    private void verifyReplay(boolean incomplete) throws Exception {
        var archived = new AtomicReference<Path>();
        var service = new RdpNativeRecordingService(new RdpProperties(), new TestRecordingSink(directory) {
            @Override public boolean archiveFinalized(String protocol, String id, Long user, Path video,
                                                       LocalDateTime start, LocalDateTime end, List<String> events, String recordingId) {
                assertEquals("rdp", protocol);
                assertEquals(id, recordingId);
                assertTrue(end.isAfter(start));
                assertEquals(!incomplete, events.isEmpty());
                archived.set(video);
                return true;
            }
        });
        service.initialize();
        try {
            assertNull(service.readinessError());
            String id = UUID.randomUUID().toString();
            var job = service.beginProtocol(id, 1L);
            try (var audit = new RdpProtocolRecording(job.directory(), 64 * 1024, error -> fail(error))) {
                audit.offerStart(32, 16);
                audit.offer(RdpProtocolRecording.CONFIG, "{\"drdynvcStaticChannelId\":1007}".getBytes(StandardCharsets.UTF_8));
                audit.offer(RdpProtocolRecording.PDU, drdynvc(concat(new byte[]{0x10, 7},
                        "Microsoft::Windows::RDS::Graphics\0".getBytes(StandardCharsets.US_ASCII))));
                audit.offer(RdpProtocolRecording.PDU, graphics(
                        command(0x13, ints(0x00080105, 4, 0)), // CAPS_CONFIRM
                        command(9, concat(shorts(1, 32, 16), new byte[]{0x20})), // CREATE_SURFACE
                        command(15, concat(shorts(1, 0), ints(0, 0))), // MAP_SURFACE_TO_OUTPUT
                        command(11, ints(0, 1)), // START_FRAME
                        command(4, concat(shorts(1), new byte[]{0, 0, (byte) 255, (byte) 255}, shorts(1, 0, 0, 32, 16))),
                        command(12, ints(1))));
                Thread.sleep(80);
                audit.offer(RdpProtocolRecording.PDU, graphics(command(11, ints(80, 2)), command(12, ints(2))));
                audit.endNow();
                if (incomplete) audit.beginIncomplete();
            }
            byte[] original = Files.readAllBytes(job.source());
            service.finish(job, incomplete);
            long timeout = Long.getLong("fortress.audit.test-replay-timeout-seconds", 15);
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeout);
            var status = service.status(id);
            while (!"READY".equals(status.getString("state")) && System.nanoTime() < until) {
                if ("RETRYING".equals(status.getString("state")) || "AUDIT_ERROR".equals(status.getString("state"))) break;
                Thread.sleep(20);
                status = service.status(id);
            }
            assertEquals("READY", status.getString("state"), status::toJSONString);
            assertTrue(Files.size(archived.get()) > 0);
            assertEquals(incomplete, Files.exists(job.source()));
            var source = incomplete ? job.source() : job.directory().resolve(RdpProtocolRecording.SEALED);
            assertArrayEquals(original, Files.readAllBytes(source));
            assertEquals(incomplete ? "RECOVERED_PREFIX" : "COMPLETE", status.getString("integrity"));
            var result = status.getJSONArray("verification");
            assertEquals(32, result.getIntValue(2));
            assertEquals(16, result.getIntValue(3));
            assertTrue(result.getIntValue(0) >= 2);
        } finally { service.stop(); }
    }

    /** Minimal, valid RDPGFX fixture; never contacts an RDP endpoint. */
    private static byte[] graphics(byte[]... commands) {
        return drdynvc(concat(new byte[]{0x30, 7, (byte) 0xE0, 0x04}, concat(commands)));
    }
    private static byte[] drdynvc(byte[] data) {
        int length = data.length + 8;
        assertTrue(length < 128);
        return concat(new byte[]{3, 0, 0, (byte) (14 + length), 2, (byte) 0xf0, (byte) 0x80,
                0x68, 0, 0, 3, (byte) 0xef, 0x70, (byte) length}, ints(data.length, 3), data);
    }
    private static byte[] command(int type, byte[] body) {
        return concat(shorts(type, 0), ints(8 + body.length), body);
    }
    private static byte[] shorts(int... values) {
        var buffer = ByteBuffer.allocate(values.length * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (int value : values) buffer.putShort((short) value);
        return buffer.array();
    }
    private static byte[] ints(int... values) {
        var buffer = ByteBuffer.allocate(values.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int value : values) buffer.putInt(value);
        return buffer.array();
    }
    private static byte[] concat(byte[]... arrays) {
        var buffer = ByteBuffer.allocate(java.util.Arrays.stream(arrays).mapToInt(bytes -> bytes.length).sum());
        for (byte[] bytes : arrays) buffer.put(bytes);
        return buffer.array();
    }
}
