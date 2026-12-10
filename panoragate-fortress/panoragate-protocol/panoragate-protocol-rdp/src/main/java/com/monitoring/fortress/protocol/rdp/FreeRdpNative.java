package com.monitoring.fortress.protocol.rdp;

public final class FreeRdpNative {

    public static final int PROTOCOL_AUDIT_ABI = 2;

    public interface Callback {
        boolean onNativeReady(int width, int height);

        boolean onNativeGraphics(byte[] command, int frameId, boolean endFrame);

        default boolean onNativeProtocolPdu(byte[] packet) { return false; }

        default boolean onNativeProtocolConfig(String json) { return false; }

        void onNativeClipboard(String text);

        void onNativeStatus(String message);

        void onNativeError(String message);
    }

    private FreeRdpNative() {
    }

    public static native String nativeVersion();

    public static native int nativeGraphicsAbi();

    public static native int nativeProtocolReplayAbi();

    public static native void nativeProtocolAudit(long handle, boolean enabled);

    public static native void nativeGraphicsAck(long handle, int frameId, int totalFramesDecoded);

    public static native int nativeVerifyCredentials(String host, int port, String username, String password,
                                               String domain, int timeoutMillis,
                                               boolean acceptUntrustedCertificates);

    public static native long nativeCreate(Callback callback);

    public static native int nativeRun(long handle, String host, int port, String username, String password,
                                String domain, int width, int height, boolean acceptUntrustedCertificates,
                                boolean clipboardEnabled, int clipboardMaxChars, int inputQueueCapacity,
                                String transferDirectory, String transferDriveName);

    public static native void nativeStop(long handle);

    public static native void nativeDestroy(long handle);

    public static native void nativeMouse(long handle, int action, int x, int y, int button);

    public static native void nativeWheel(long handle, int x, int y, double deltaX, double deltaY);

    public static native void nativeKey(long handle, boolean down, boolean repeat, String code);

    public static native void nativeText(long handle, String text);

    public static native void nativeClipboard(long handle, String text, boolean paste);

    public static native void nativeResize(long handle, int width, int height);
}
