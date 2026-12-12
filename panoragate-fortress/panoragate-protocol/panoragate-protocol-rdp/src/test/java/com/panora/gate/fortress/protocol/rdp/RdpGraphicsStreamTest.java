package com.panora.gate.fortress.protocol.rdp;

import com.monitoring.fortress.audit.nativevideo.RdpAuditJournal;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class RdpGraphicsStreamTest {
    @Test void viewerReceivesOnlyGraphicsAndAcksInOrder() throws Exception {
        var received = new ArrayList<byte[]>();
        try (var journal = RdpAuditJournal.inMemory(16, 16);
             var stream = new RdpGraphicsStream(journal, received::add, 2, 30)) {
            stream.start();
            journal.stageCommand(words(14, 1, 0), System.nanoTime());
            journal.stageCommand(words(6, 0, 0xff0000ff, 1, 0, 0, 16, 16), System.nanoTime());
            assertEquals(1, received.size());
            journal.stageFrame(1, System.nanoTime());
            for (byte[] packet : journal.takeBufferedRecords()) stream.publish(packet);
            assertEquals(4, received.size());
            assertEquals(RdpAuditJournal.FRAME, received.getLast()[5]);
            assertThrows(IOException.class, () -> stream.acknowledge(2, 1));
            assertTrue(stream.acknowledge(1, 1));
            assertFalse(stream.acknowledge(1, 1));
        }
    }

    @Test void slowViewerNeverSilentlyDropsDependentCommands() throws Exception {
        var delivered = new CopyOnWriteArrayList<byte[]>();
        var completed = new CountDownLatch(1);
        try (var journal = RdpAuditJournal.inMemory(16, 16);
             var stream = new RdpGraphicsStream(journal, delivered::add, 1, 5);
             var display = new RdpDisplayStream(packet -> {
                 stream.publish(packet);
                 if (delivered.size() == 5) completed.countDown();
             }, error -> fail(error))) {
            stream.start();
            stageFrame(journal, 1);
            for (byte[] packet : journal.takeBufferedRecords()) stream.publish(packet);
            stageFrame(journal, 2);
            for (byte[] packet : journal.takeBufferedRecords()) display.offer(packet);
            assertFalse(completed.await(100, TimeUnit.MILLISECONDS));
            assertEquals(3, delivered.size());
            assertTrue(stream.acknowledge(1, 1));
            assertTrue(completed.await(1, TimeUnit.SECONDS));
            assertTrue(stream.acknowledge(2, 2));
        }
    }

    @Test void malformedCommandDoesNotReachTheViewer() throws Exception {
        var delivered = new ArrayList<byte[]>();
        try (var journal = RdpAuditJournal.inMemory(16, 16);
             var stream = new RdpGraphicsStream(journal, delivered::add, 1, 30)) {
            stream.start();
            assertThrows(IOException.class, () -> journal.stageCommand(words(13, -1, 3), System.nanoTime()));
            assertThrows(IOException.class, journal::takeBufferedRecords);
            assertEquals(1, delivered.size());
        }
    }

    private static void stageFrame(RdpAuditJournal journal, int id) throws IOException {
        journal.stageCommand(words(14, id, 0), System.nanoTime());
        journal.stageFrame(id, System.nanoTime());
    }

    private static byte[] words(int... values) {
        var bytes = ByteBuffer.allocate(values.length * 4);
        for (int n : values) bytes.putInt(n);
        return bytes.array();
    }
}
