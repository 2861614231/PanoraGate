package com.panora.gate.fortress.ssh.vt;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;

/** Terminal replies share the same write lock as user input. */
public final class ChannelTerminalOutput extends TerminalOutput {
    private final OutputStream stream;
    private final boolean enabled;

    public ChannelTerminalOutput(OutputStream stream, boolean enabled) {
        this.stream = stream;
        this.enabled = enabled;
    }

    @Override public void write(byte[] data, int offset, int count) {
        if (!enabled) return;
        try {
            synchronized (stream) {
                stream.write(data, offset, count);
                stream.flush();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override public void titleChanged(String oldTitle, String newTitle) { }
    @Override public void onCopyTextToClipboard(String text) { }
    @Override public void onPasteTextFromClipboard() { }
    @Override public void onBell() { }
    @Override public void onColorsChanged() { }
}
