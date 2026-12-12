package com.panora.gate.fortress.protocol.rdp;

/** RDP 内部队列、原生桥接和离线录像参数。 */
public final class RdpRuntimeConstants {
    public static final int NATIVE_RECORDING_RETRY_SECONDS = 30;
    public static final int GRAPHICS_ACK_TIMEOUT_SECONDS = 30;
    public static final int WEB_PACED_FRAME_RATE = 30;
    public static final int MAX_UPDATE_BYTES = 8 * 1024 * 1024;
    public static final int GRAPHICS_MAX_PENDING_FRAMES = 8;
    public static final int INPUT_QUEUE_CAPACITY = 1024;
    public static final long FILE_TRANSFER_SCAN_INTERVAL_MILLIS = 1000;

    private RdpRuntimeConstants() { }
}
