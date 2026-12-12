package com.panora.gate.fortress.protocol.vnc;

import com.monitoring.fortress.audit.nativevideo.VncAuditJournal;
import com.panora.gate.fortress.spi.desktop.DesktopClientChannel;
import com.shinyhut.vernacular.protocol.messages.Encoder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

class RfbPointerInputTest {
    @TempDir Path directory;

    @Test void browserButtonsSynchronizeReleasesAndMapMiddleAndRightCorrectly() throws Exception {
        ByteArrayOutputStream target = new ByteArrayOutputStream();
        DesktopClientChannel channel = new DesktopClientChannel() {
            public boolean isOpen() { return true; }
            public void closeNormally() { }
            public void sendText(String text) { }
            public void sendBinary(byte[] bytes) { }
        };
        var runtime = new RfbSessionRuntime("pointer-test", 1L, 1L, null, channel, null,
                new VncProperties(), new VncRuntimeMetrics(), null, new VncNativeRecordingService(new VncProperties(),new TestRecordingSink(directory) {} ));
        try (var journal = new VncAuditJournal(directory.resolve("pointer.smvj"), 4096, 16, 16)) {
            set(runtime, "journal", journal);
            set(runtime, "target", Encoder.raw(target));
            set(runtime, "width", 16);
            set(runtime, "height", 16);
            set(runtime, "ready", true);
            runtime.dispatch("{\"type\":\"mouse\",\"action\":\"down\",\"button\":0,\"buttons\":1,\"x\":8,\"y\":7}");
            runtime.dispatch("{\"type\":\"mouse\",\"action\":\"down\",\"button\":2,\"buttons\":3,\"x\":8,\"y\":7}");
            runtime.dispatch("{\"type\":\"mouse\",\"action\":\"down\",\"button\":1,\"buttons\":7,\"x\":8,\"y\":7}");
            runtime.dispatch("{\"type\":\"mouse\",\"action\":\"up\",\"button\":2,\"buttons\":5,\"x\":8,\"y\":7}");
            // The missing release may only be observed when movement resumes inside the viewer.
            runtime.dispatch("{\"type\":\"mouse\",\"action\":\"move\",\"buttons\":0,\"x\":9,\"y\":7}");
            assertArrayEquals(new byte[] {
                    5, 1, 0, 8, 0, 7, 5, 5, 0, 8, 0, 7,
                    5, 7, 0, 8, 0, 7, 5, 3, 0, 8, 0, 7,
                    5, 0, 0, 9, 0, 7
            }, target.toByteArray());
            target.reset();
            // Older clients without the DOM buttons field retain action-based input support.
            runtime.dispatch("{\"type\":\"mouse\",\"action\":\"down\",\"button\":2,\"x\":8,\"y\":7}");
            runtime.dispatch("{\"type\":\"mouse\",\"action\":\"up\",\"button\":2,\"x\":8,\"y\":7}");
            assertArrayEquals(new byte[] {5, 4, 0, 8, 0, 7, 5, 0, 0, 8, 0, 7}, target.toByteArray());
        }
    }

    private static void set(Object object, String name, Object value) throws Exception {
        Field field = object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(object, value);
    }
}
