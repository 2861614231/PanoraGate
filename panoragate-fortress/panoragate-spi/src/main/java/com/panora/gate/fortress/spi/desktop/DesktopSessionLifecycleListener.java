package com.panora.gate.fortress.spi.desktop;

/** 桌面运行时首帧就绪与终止通知。 */
public interface DesktopSessionLifecycleListener {

    void onStarted(DesktopSessionRuntime session);

    void onTerminated(DesktopSessionRuntime session, Throwable failure);
}
