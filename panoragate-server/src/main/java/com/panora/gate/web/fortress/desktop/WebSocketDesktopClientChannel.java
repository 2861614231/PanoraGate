package com.panora.gate.web.fortress.desktop;

import com.panora.gate.fortress.spi.desktop.DesktopClientChannel;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;

import java.nio.ByteBuffer;

/** RDP 图形会话的文本控制和二进制脏矩形通道。 */
final class WebSocketDesktopClientChannel implements DesktopClientChannel {

    private final WebSocketSession session;
    private final int binaryChunkBytes;
    private final java.util.function.BooleanSupplier allowed;
    private final Runnable closeAction;
    private final Object sendLock = new Object();

    WebSocketDesktopClientChannel(WebSocketSession session, int sendTimeoutMillis, int bufferSizeBytes) {
        this(session, sendTimeoutMillis, bufferSizeBytes, Integer.MAX_VALUE);
    }

    WebSocketDesktopClientChannel(WebSocketSession session, int sendTimeoutMillis, int bufferSizeBytes,
                                  int binaryChunkBytes) {
        if (binaryChunkBytes <= 0) throw new IllegalArgumentException("Binary chunk size must be positive");
        this.session = new ConcurrentWebSocketSessionDecorator(session,
                Math.max(1_000, sendTimeoutMillis), Math.max(64 * 1024, bufferSizeBytes));
        this.binaryChunkBytes = binaryChunkBytes;
        this.allowed = () -> true;
        this.closeAction = null;
    }

    /** The application already decorates and owns this session and its lifecycle. */
    WebSocketDesktopClientChannel(WebSocketSession session, int binaryChunkBytes,
                                  java.util.function.BooleanSupplier allowed, Runnable closeAction) {
        if (binaryChunkBytes <= 0) throw new IllegalArgumentException("Binary chunk size must be positive");
        this.session = session;
        this.binaryChunkBytes = binaryChunkBytes;
        this.allowed = allowed;
        this.closeAction = closeAction;
    }
    @Override public boolean isOpen() { return allowed.getAsBoolean() && session.isOpen(); }
    private void requireOpen() throws java.io.IOException {
        if (!isOpen()) throw new java.io.IOException("Desktop closed");
    }
    @Override public void sendText(String payload) throws Exception {
        synchronized (sendLock) { requireOpen(); session.sendMessage(new TextMessage(payload)); }
    }
    @Override public void sendBinary(byte[] payload) throws Exception {
        synchronized (sendLock) {
            requireOpen();
            // Each chunk is a complete WebSocket message. A gateway can aggregate
            // RFC continuation frames before enforcing its message size limit.
            // The RDP viewer reconstructs the original SMRG graphics record.
            if (payload.length == 0) {
                session.sendMessage(new BinaryMessage(payload));
                return;
            }
            for (int offset = 0; offset < payload.length; ) {
                requireOpen();
                int length = Math.min(binaryChunkBytes, payload.length - offset);
                session.sendMessage(new BinaryMessage(ByteBuffer.wrap(payload, offset, length)));
                offset += length;
            }
        }
    }
    @Override public void closeNormally() throws Exception { if (closeAction != null) closeAction.run(); else session.close(CloseStatus.NORMAL); }
}
