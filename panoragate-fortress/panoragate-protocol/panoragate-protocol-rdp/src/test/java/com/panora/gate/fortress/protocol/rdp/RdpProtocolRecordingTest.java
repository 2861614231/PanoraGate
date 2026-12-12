package com.panora.gate.fortress.protocol.rdp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class RdpProtocolRecordingTest {
    @TempDir Path directory;

    @Test void sealsOrderedServerPdusAndFindsAValidPrefixAfterCorruption() throws Exception {
        Path source = directory.resolve(RdpProtocolRecording.PART);
        try (var audit = new RdpProtocolRecording(directory, 4096, error -> fail(error))) {
            audit.offerStart(32, 16);
            audit.offer(RdpProtocolRecording.PDU, new byte[]{3, 0, 0, 4});
            audit.offer(RdpProtocolRecording.CONFIG, "{\"drdynvcStaticChannelId\":1007}".getBytes(StandardCharsets.UTF_8));
            audit.offer(RdpProtocolRecording.INPUT, "{\"type\":\"key\"}".getBytes(StandardCharsets.UTF_8));
            audit.endNow();
        }
        var complete = RdpProtocolRecording.inspect(source);
        assertTrue(complete.complete());
        assertEquals(4, complete.records());
        assertEquals(4, complete.pduBytes());
        assertEquals(1007, complete.graphicsChannel());
        assertEquals(32, complete.width());
        byte[] damaged = Files.readAllBytes(source);
        damaged[damaged.length - 1] ^= 1;
        Files.write(source, damaged);
        var incomplete = RdpProtocolRecording.inspect(source);
        assertFalse(incomplete.complete());
        assertEquals(complete.contentSha256(), incomplete.contentSha256());
        assertEquals(80, incomplete.discardedBytes());
        assertArrayEquals(damaged, Files.readAllBytes(source));
    }

    @Test void aSourceQuotaFailureCannotSealTheRecordingOrExecuteNewInput() throws Exception {
        var failure = new CountDownLatch(1);
        try (var audit = new RdpProtocolRecording(directory, 256, error -> failure.countDown());
             var inputs = new RdpInputQueue(audit, error -> failure.countDown())) {
            audit.offerStart(32, 16);
            audit.offer(RdpProtocolRecording.PDU, new byte[]{3, 0, 0, 4});
            assertThrows(IOException.class, () -> audit.offer(RdpProtocolRecording.PDU, new byte[256]));
            assertThrows(IOException.class, () -> inputs.offer(new byte[]{1}, 0, () -> fail("Unaudited input executed")));
            assertTrue(failure.await(2, TimeUnit.SECONDS));
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("quota"));
        }
        Path source = directory.resolve(RdpProtocolRecording.PART);
        assertTrue(Files.size(source) <= 256);
        assertFalse(RdpProtocolRecording.inspect(source).complete());
    }

    @Test void inputCallbacksAreOrderedAndOnlyRunAfterAuditAdmission() throws Exception {
        var done = new CountDownLatch(1);
        var order = new java.util.concurrent.CopyOnWriteArrayList<Integer>();
        try (var audit = new RdpProtocolRecording(directory, 4096, error -> fail(error))) {
            audit.offerStart(32, 16);
            audit.offer(RdpProtocolRecording.PDU, new byte[]{3, 0, 0, 4});
            try (var inputs = new RdpInputQueue(audit, error -> fail(error))) {
                inputs.offer(new byte[]{1}, 0, () -> order.add(1));
                inputs.offer(new byte[]{2}, 0, () -> { order.add(2); done.countDown(); });
                assertTrue(done.await(2, TimeUnit.SECONDS));
            }
        }
        assertEquals(java.util.List.of(1, 2), order);
        assertEquals(4, RdpProtocolRecording.inspect(directory.resolve(RdpProtocolRecording.PART)).records());
    }
}
