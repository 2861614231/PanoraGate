package com.panora.gate.fortress.protocol.vnc;

/** Internal defaults for offline recording; live RFB updates are preserved without frame sampling. */
public final class VncRuntimeConstants {
    public static final int RECORDING_FRAMES_PER_SECOND = 30;
    public static final int RECORDING_BITRATE_KBPS = 12000;
    public static final String RECORDING_ENCODER = "libx264";
    public static final int RECORDING_RETRY_SECONDS = 30;

    private VncRuntimeConstants() { }
}
