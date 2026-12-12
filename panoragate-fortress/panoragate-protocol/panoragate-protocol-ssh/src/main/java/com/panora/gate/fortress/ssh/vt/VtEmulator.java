package com.panora.gate.fortress.ssh.vt;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Serialized headless VT facade with bounded screen and scrollback allocation. */
public final class VtEmulator {
    public static final int MAX_COLUMNS = 500;
    public static final int MAX_ROWS = 200;
    private final TerminalEmulator terminal;
    private char pendingSurrogate;

    public VtEmulator(int columns, int rows, TerminalOutput output) {
        validateSize(columns, rows);
        terminal = new TerminalEmulator(output, columns, rows, 0, 0, 2000,
                new TerminalSessionClient() { });
    }

    public static void validateSize(int columns, int rows) {
        if (columns < 2 || columns > MAX_COLUMNS || rows < 2 || rows > MAX_ROWS)
            throw new IllegalArgumentException("Invalid terminal size");
    }

    public synchronized void append(byte[] bytes) {
        terminal.append(bytes, bytes.length);
    }

    public synchronized void append(String text) {
        if (pendingSurrogate != 0) {
            text = pendingSurrogate + text;
            pendingSurrogate = 0;
        }
        if (!text.isEmpty() && Character.isHighSurrogate(text.charAt(text.length() - 1))) {
            pendingSurrogate = text.charAt(text.length() - 1);
            text = text.substring(0, text.length() - 1);
        }
        append(text.getBytes(StandardCharsets.UTF_8));
    }

    public synchronized void resize(int columns, int rows) {
        validateSize(columns, rows);
        terminal.resize(columns, rows, 0, 0);
    }

    public synchronized Snapshot snapshot() {
        List<String> lines = new ArrayList<>(terminal.getRows());
        List<Boolean> wraps = new ArrayList<>(terminal.getRows());
        for (int row = 0; row < terminal.getRows(); row++) {
            lines.add(terminal.getScreen().getSelectedText(0, row, terminal.getColumns() - 1, row));
            wraps.add(terminal.getScreen().getLineWrap(row));
        }
        return new Snapshot(terminal.getColumns(), terminal.getRows(), terminal.getCursorCol(),
                terminal.getCursorRow(), terminal.getScrollCounter(), terminal.isAlternateBufferActive(),
                List.copyOf(lines), List.copyOf(wraps));
    }

    public synchronized String text(int row, int startColumn, int endColumn) {
        if (endColumn <= startColumn) return "";
        return terminal.getScreen().getSelectedText(startColumn, row, endColumn - 1, row);
    }

    public synchronized boolean wrapped(int row) { return terminal.getScreen().getLineWrap(row); }

    public synchronized int transcriptRows() { return terminal.getScreen().getActiveTranscriptRows(); }

    public synchronized boolean bracketedPaste() { return terminal.isBracketedPasteEnabled(); }

    public record Snapshot(int columns, int rows, int cursorColumn, int cursorRow, int scrollCount,
                           boolean alternateScreen, List<String> lines, List<Boolean> wrapped) { }
}
