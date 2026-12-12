package com.panora.gate.fortress.protocol.rdp;
import com.monitoring.fortress.protocol.rdp.FreeRdpNative;

import com.monitoring.fortress.audit.nativevideo.NativeRdpRecorder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Loads the actual packaged FFmpeg and FreeRDP libraries into the same JVM. */
@EnabledIfSystemProperty(named = "fortress.audit.test-native", matches = "true")
class FreeRdpGraphicsNativeTest {
    @Test
    void loadsGraphicsAfterAuditLibrariesAndCreatesNativeSession() throws Exception {
        NativeRdpRecorder.load();
        assertNull(FreeRdpNativeLibrary.readinessError(null));
        assertTrue(FreeRdpNative.nativeVersion().startsWith("3."));
        assertEquals(2, FreeRdpNative.nativeGraphicsAbi(), "Current RDPGFX JNI interface is required");
        assertEquals(FreeRdpNative.PROTOCOL_AUDIT_ABI, FreeRdpNative.nativeProtocolReplayAbi());

        long handle = FreeRdpNative.nativeCreate(new FreeRdpNative.Callback() {
            @Override public boolean onNativeReady(int width, int height) { return true; }
            @Override public boolean onNativeGraphics(byte[] command, int frameId,
                    boolean endFrame) { return true; }
            @Override public void onNativeClipboard(String text) { }
            @Override public void onNativeStatus(String message) { }
            @Override public void onNativeError(String message) { }
        });
        assertNotEquals(0L, handle);
        FreeRdpNative.nativeDestroy(handle);
    }
}
