package com.panora.gate.fortress.spi.desktop;

/** 单个桌面协议会话的运行时契约。 */
public interface DesktopSessionRuntime extends Runnable {

    String getSessionId();

    Long getLogId();

    Long getUserId();

    boolean isStopped();

    void dispatch(String messageJson);

    void stop();
}
