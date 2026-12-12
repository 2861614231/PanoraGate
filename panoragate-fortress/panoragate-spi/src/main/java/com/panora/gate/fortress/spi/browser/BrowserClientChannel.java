package com.panora.gate.fortress.spi.browser;

/**
 * 云浏览器运行时到客户端的双向通道抽象。
 *
 * 协议模块只处理文本消息，不依赖 Spring WebSocket；后续可由 WebRTC DataChannel
 * 或其他传输实现同一契约。
 */
public interface BrowserClientChannel {

    boolean isOpen();

    void sendText(String payload) throws Exception;

    void closeNormally() throws Exception;
}
