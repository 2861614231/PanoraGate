package com.panora.gate.fortress.spi.browser;

/** 单个 HTTP/HTTPS 云浏览器会话的运行时契约。 */
public interface BrowserSessionRuntime extends Runnable {

    String getSessionId();

    Long getLogId();

    Long getUserId();

    boolean isStopped();

    boolean isChannelAlive();

    void dispatch(String messageJson);

    void stop();
}
