package com.panora.gate.fortress.protocol.rdp;

import com.alibaba.fastjson2.JSON;
import com.panora.gate.fortress.spi.desktop.DesktopClientChannel;
import com.panora.gate.fortress.spi.desktop.DesktopLaunchRequest;
import com.panora.gate.fortress.spi.desktop.DesktopSessionLifecycleListener;
import com.panora.gate.fortress.spi.desktop.DesktopSessionRuntime;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class FreeRdpSessionFailureTest {
    @Test
    void nativeErrorRemainsFailedWhenTheViewerImmediatelyStops() {
        Fixture fixture = new Fixture(true);

        fixture.session.onNativeError("Unsupported RDP graphics codec: 3");
        assertTrue(fixture.session.isStopped(), "The viewer closes in response to the error");
        fixture.session.run();

        assertEquals(1, fixture.terminations.size());
        Throwable failure = fixture.terminations.getFirst();
        assertInstanceOf(IOException.class, failure);
        assertEquals("Unsupported RDP graphics codec: 3", failure.getMessage());
        assertEquals(1, fixture.controls.size(), "Cleanup does not send the same error again");
    }

    @Test
    void laterNativeErrorsDoNotReplaceOrRepeatTheFirstFailure() {
        Fixture fixture = new Fixture(true);

        fixture.session.onNativeError("first graphics failure");
        fixture.session.onNativeError("disconnect after graphics failure");
        fixture.session.run();

        assertEquals(1, fixture.terminations.size());
        assertEquals("first graphics failure", fixture.terminations.getFirst().getMessage());
        assertEquals(1, fixture.controls.size());
        assertEquals("first graphics failure", JSON.parseObject(fixture.controls.getFirst()).getString("message"));
    }

    @Test
    void ordinaryStopBeforeExecutionEndsNormallyWithoutLoadingNativeLibraries() {
        Fixture fixture = new Fixture(false);

        fixture.session.stop();
        fixture.session.run();

        assertEquals(1, fixture.terminations.size());
        assertNull(fixture.terminations.getFirst());
        assertTrue(fixture.controls.isEmpty());
    }

    private static final class Fixture {
        final List<String> controls = new ArrayList<>();
        final List<Throwable> terminations = new ArrayList<>();
        final FreeRdpJniSession session;

        Fixture(boolean closeOnError) {
            AtomicReference<FreeRdpJniSession> current = new AtomicReference<>();
            DesktopClientChannel channel = new DesktopClientChannel() {
                @Override public boolean isOpen() { return true; }
                @Override public void sendText(String payload) {
                    controls.add(payload);
                    if (closeOnError && "error".equals(JSON.parseObject(payload).getString("type")))
                        current.get().stop();
                }
                @Override public void sendBinary(byte[] payload) { fail("No graphics expected"); }
                @Override public void closeNormally() { }
            };
            DesktopSessionLifecycleListener lifecycle = new DesktopSessionLifecycleListener() {
                @Override public void onStarted(DesktopSessionRuntime session) { fail("No native connection expected"); }
                @Override public void onTerminated(DesktopSessionRuntime session, Throwable failure) {
                    terminations.add(failure);
                }
            };
            session = new FreeRdpJniSession(UUID.randomUUID().toString(), 1L, 1L,
                    new DesktopLaunchRequest("127.0.0.1", 3389, "test", "", "", 32, 16),
                    channel, lifecycle, new RdpProperties(), new RdpRuntimeMetrics(), null, null);
            current.set(session);
        }
    }
}
