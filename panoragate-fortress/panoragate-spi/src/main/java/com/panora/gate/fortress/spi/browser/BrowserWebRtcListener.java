package com.panora.gate.fortress.spi.browser;

/** WebRTC 控制通道生命周期回调，由 core 负责挂载业务会话。 */
public interface BrowserWebRtcListener {

    void onOpen(BrowserClientChannel channel);

    void onMessage(String payload);

    void onClosed();
}
