package com.panora.gate.fortress.ssh;

import java.io.IOException;

/** Display transport only. The server coordinator owns identity, limits, policy and audit. */
public interface SshTransport {
    String id();
    String entryType();
    boolean isOpen();
    void ready(String sessionId) throws IOException;
    void output(String text) throws IOException;
    void check() throws IOException;
    void close(String reason);

    interface Control {
        void input(byte[] data);
        void resize(int columns,int rows);
        void disconnected();
    }
}
