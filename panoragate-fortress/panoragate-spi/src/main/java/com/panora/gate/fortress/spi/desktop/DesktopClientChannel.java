package com.panora.gate.fortress.spi.desktop;

/** 桌面运行时到 Web 客户端的传输抽象。 */
public interface DesktopClientChannel {

    boolean isOpen();

    void sendText(String payload) throws Exception;

    void sendBinary(byte[] payload) throws Exception;

    void closeNormally() throws Exception;
}
