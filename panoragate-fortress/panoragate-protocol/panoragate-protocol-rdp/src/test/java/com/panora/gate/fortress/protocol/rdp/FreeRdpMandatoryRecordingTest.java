package com.panora.gate.fortress.protocol.rdp;

import com.panora.gate.fortress.spi.desktop.DesktopClientChannel;
import com.panora.gate.fortress.spi.desktop.DesktopLaunchRequest;
import com.panora.gate.fortress.spi.desktop.DesktopSessionLifecycleListener;
import com.panora.gate.fortress.spi.desktop.DesktopSessionRuntime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class FreeRdpMandatoryRecordingTest {
    @TempDir Path directory;

    @Test void readyIsNotSentWithoutProtocolAudit() {
        var fixture = new Fixture();
        assertFalse(fixture.session.onNativeReady(32, 16));
        assertTrue(fixture.controls.isEmpty());
    }

    @Test void sourceFailurePreventsFurtherGraphicsAndIsNotSealedAsComplete() throws Exception {
        var fixture = new Fixture();
        var job = fixture.recordings.beginProtocol(fixture.id, 1L);
        // The quota allows INIT and one synthetic PDU, but not the later 256-byte PDU.
        var audit = new RdpProtocolRecording(job.directory(), 256, error -> { });
        set(fixture.session, "graphicsJob", job);
        set(fixture.session, "protocolRecording", audit);
        try {
            audit.offerStart(32, 16);
            assertTrue(fixture.session.onNativeProtocolPdu(new byte[]{3, 0, 0, 4}));
            assertTrue(fixture.session.onNativeReady(32, 16));
            assertTrue(fixture.session.onNativeGraphics(words(13, 1, 2), 0, false));
            assertTrue(fixture.firstCommand.await(2, TimeUnit.SECONDS));
            assertFalse(fixture.session.onNativeProtocolPdu(new byte[256]));
            assertFalse(fixture.session.onNativeGraphics(words(13, 2, 3), 0, false));
        } finally {
            fixture.session.stop();
            var close = FreeRdpJniSession.class.getDeclaredMethod("closeGraphicsRecording", boolean.class);
            close.setAccessible(true);
            close.invoke(fixture.session, false);
        }
        assertEquals(2, fixture.binary.size()); // INIT plus the first graphics record; no SMRP records on the wire.
        assertTrue(fixture.recordings.status(fixture.id).getBooleanValue("auditError"));
        assertFalse(Files.exists(job.directory().resolve(RdpProtocolRecording.SEALED)));
        assertFalse(RdpProtocolRecording.inspect(job.source()).complete());
    }

    private final class Fixture {
        final String id = UUID.randomUUID().toString();
        final CountDownLatch firstCommand = new CountDownLatch(1);
        final CopyOnWriteArrayList<byte[]> binary = new CopyOnWriteArrayList<>();
        final CopyOnWriteArrayList<String> controls = new CopyOnWriteArrayList<>();
        final RdpNativeRecordingService recordings = new RdpNativeRecordingService(new RdpProperties(), new TestRecordingSink(directory) { });
        final FreeRdpJniSession session = new FreeRdpJniSession(id, 1L, 1L,
                new DesktopLaunchRequest("127.0.0.1", 3389, "test", "", "", 32, 16), new DesktopClientChannel() {
            @Override public boolean isOpen() { return true; }
            @Override public void sendText(String payload) { controls.add(payload); }
            @Override public void sendBinary(byte[] payload) { if (binary.add(payload) && binary.size() == 2) firstCommand.countDown(); }
            @Override public void closeNormally() { }
        }, new DesktopSessionLifecycleListener() {
            @Override public void onStarted(DesktopSessionRuntime session) { }
            @Override public void onTerminated(DesktopSessionRuntime session, Throwable failure) { }
        }, new RdpProperties(), new RdpRuntimeMetrics(), null, recordings);
    }

    private static void set(Object target, String name, Object value) throws Exception {
        var field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static byte[] words(int... values) {
        var bytes = ByteBuffer.allocate(values.length * 4);
        for (int value : values) bytes.putInt(value);
        return bytes.array();
    }
}
