package com.panora.gate.fortress.ssh.vt;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.function.Predicate;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Serial input gate; policies run before the execution delimiter reaches the target. */
public final class TerminalInputController {
    private final OutputStream target;
    private final TerminalAuditBridge bridge;
    private final Predicate<String> submit;
    private final BooleanSupplier frozen;
    private final boolean cli;
    private boolean awaitingPrompt;
    private boolean cliPaste;
    private boolean secretPaste;
    private long unconfirmedNoticeRevision = -1;
    /** Keep a Y/N answer local until Enter; it can never become an unchecked command line. */
    private int confirmationAnswer = -1;
    private final ByteArrayOutputStream escape = new ByteArrayOutputStream();
    private boolean paste;
    /** A multiline paste cannot be mapped to one confirmed screen line. */
    private boolean pasteNeedsConfirmation;
    /** Consume a bracketed paste when the target did not advertise paste support. */
    private boolean discardPaste;
    private int discardEndMatch;
    private boolean previousCr;

    public TerminalInputController(OutputStream target, TerminalAuditBridge bridge, Predicate<String> submit) {
        this(target, bridge, submit, () -> false);
    }

    public TerminalInputController(OutputStream target, TerminalAuditBridge bridge, Predicate<String> submit,
                                   BooleanSupplier frozen) {
        this(target, bridge, submit, frozen, false);
    }

    public TerminalInputController(OutputStream target, TerminalAuditBridge bridge, Predicate<String> submit,
                                   BooleanSupplier frozen, boolean cli) {
        this.target = target;
        this.bridge = bridge;
        this.submit = submit;
        this.frozen = frozen;
        this.cli = cli;
        this.awaitingPrompt = cli;
    }

    public synchronized void accept(byte[] data) throws IOException {
        for (int index = 0; index < data.length; index++) {
            byte value = data[index];
            if (frozen.getAsBoolean()) return;
            int b = value & 255;
            if (discardPaste) {
                consumeDiscardedPasteByte(b);
                if (cli && !discardPaste) return; // A denied CLI paste never releases a trailing command in this frame.
                continue;
            }
            if (escape.size() == 0 && b == '\n' && previousCr && !paste) {
                previousCr = false;
                continue;
            }
            if (cli && awaitingPrompt && escape.size() == 0 && b != 27) {
                if (b == 3) {
                    confirmationAnswer = -1;
                    bridge.input((char) b);
                    bridge.cliReplySent();
                    write(new byte[]{value});
                    continue;
                }
                var state = bridge.awaitCliInput();
                if (state == TerminalAuditBridge.CliInputState.SECRET && (!cliPaste || secretPaste)) {
                    if (b == '\r' || b == '\n') {
                        if (cliPaste) {
                            rejectCliInput();
                            // A password paste must be one line; cancel any partial, unsubmitted input.
                            bridge.input((char) 3);
                            bridge.cliReplySent();
                            write(new byte[]{3});
                            discardRemainingPaste(data, index + 1);
                            return;
                        }
                        // Retain only a marker under the already allowed command, never the password text.
                        bridge.submit(TerminalAuditBridge.HIDDEN_INPUT);
                        bridge.cliReplySent();
                        write(new byte[]{value});
                        previousCr = b == '\r';
                        continue;
                    }
                    if (b >= 32 || b == 8 || b == 21 || b == 23) {
                        // Secret bytes never enter the command editor, policy callback or audit text.
                        write(new byte[]{value});
                        previousCr = false;
                        continue;
                    }
                }
                if (!cliPaste && state == TerminalAuditBridge.CliInputState.LOCKED
                        && (b == '\r' || b == '\n')) {
                    bridge.cliReplySent();
                    write(new byte[]{value});
                    previousCr = b == '\r';
                    continue;
                }
                if (!cliPaste && state == TerminalAuditBridge.CliInputState.PAGER
                        && (b == ' ' || b == '\r' || b == '\n' || b == 'q' || b == 'Q')) {
                    bridge.cliReplySent();
                    write(new byte[]{value});
                    previousCr = b == '\r';
                    continue;
                }
                if (!cliPaste && state == TerminalAuditBridge.CliInputState.CONFIRMATION) {
                    if (b == 8 || b == 127) { confirmationAnswer = -1; continue; }
                    if (confirmationAnswer < 0 && (b == 'y' || b == 'Y' || b == 'n' || b == 'N')) {
                        confirmationAnswer = b;
                        continue;
                    }
                    if (b == '\r' || b == '\n') {
                        bridge.cliReplySent();
                        write(confirmationAnswer < 0 ? new byte[]{value} : new byte[]{(byte) confirmationAnswer, value});
                        confirmationAnswer = -1;
                        previousCr = b == '\r';
                        continue;
                    }
                }
                confirmationAnswer = -1;
                if (state != TerminalAuditBridge.CliInputState.COMMAND) {
                    rejectCliInput();
                    discardRemainingPaste(data, index + 1);
                    return;
                }
                unconfirmedNoticeRevision = -1;
                awaitingPrompt = false;
            }
            if (escape.size() != 0 || b == 27) {
                escape.write(b);
                byte[] sequence = escape.toByteArray();
                if (sequence.length == 1) continue;
                if (b == '\r' || b == '\n' || b == 15 || sequence.length >= 64) {
                    escape.reset();
                    submit.test(null);
                    cancel();
                    return;
                }
                boolean csi = sequence[1] == '[' || sequence[1] == 'O';
                boolean complete = csi ? sequence.length >= 3 && b >= 0x40 && b <= 0x7e : true;
                if (!complete && sequence.length < 64) continue;
                escape.reset();
                String text = new String(sequence, StandardCharsets.US_ASCII);
                if (text.matches("\u001b\\[(?:[?>]?[0-9;]+[Rc]|[0-9;]+n)")) continue;
                if (text.equals("\033[200~")) {
                    if (cli) {
                        cliPaste = true;
                        secretPaste = awaitingPrompt && bridge.awaitCliInput() == TerminalAuditBridge.CliInputState.SECRET;
                        continue;
                    }
                    if (!bridge.bracketedPaste()) {
                        discardPaste = true;
                        paste = true;
                        pasteNeedsConfirmation = true;
                        cancel();
                        continue;
                    }
                    paste = true;
                } else if (text.equals("\033[201~")) {
                    if (cli) { cliPaste = false; secretPaste = false; continue; }
                    paste = false;
                }
                if (cli && awaitingPrompt) {
                    if (!bridge.awaitPrompt()) { submit.test(null); return; }
                    awaitingPrompt = false;
                }
                bridge.input((char) 27);
                write(sequence);
                continue;
            }
            if (cli && awaitingPrompt) {
                if (!bridge.awaitPrompt()) {
                    submit.test(null);
                    discardRemainingPaste(data, index + 1);
                    return;
                }
                awaitingPrompt = false;
            }
            if (paste && (b == '\r' || b == '\n')) pasteNeedsConfirmation = true;
            if (!paste && (b == '\r' || b == '\n' || b == 15) && !bridge.interactive()) {
                if (b == '\n' && previousCr) { previousCr = false; continue; }
                if (pasteNeedsConfirmation) {
                    pasteNeedsConfirmation = false;
                    submit.test(null);
                    cancel();
                    discardRemainingPaste(data, index + 1);
                    previousCr = b == '\r';
                    return;
                }
                String line = bridge.commandLine(true);
                if (submit.test(line)) {
                    bridge.submit(line);
                    bridge.input((char) b);
                    write(new byte[]{value});
                    awaitingPrompt = cli;
                } else {
                    cancel();
                    discardRemainingPaste(data, index + 1);
                    return;
                }
                previousCr = b == '\r';
            } else {
                previousCr = false;
                bridge.input((char) b);
                write(new byte[]{value});
            }
        }
    }

    /** Serialize approved replay with normal input and persist before the execution delimiter. */
    public synchronized void replayApproved(String command, Consumer<String> persistAttempt) throws IOException {
        if (command == null || command.isBlank() || command.codePoints().anyMatch(Character::isISOControl))
            throw new IOException("Only a confirmed single line can be replayed automatically");
        if (!bridge.awaitPrompt()) throw new IOException("The terminal is not at a confirmed prompt");
        bridge.resetInput();
        bridge.input(' ');
        write(command.getBytes(StandardCharsets.UTF_8));
        String echoed = bridge.commandLine(true);
        if (!command.equals(echoed)) {
            cancel();
            throw new IOException("Approved command echo could not be confirmed");
        }
        persistAttempt.accept(echoed);
        bridge.submit(echoed);
        bridge.input('\r');
        write(new byte[]{'\r'});
        awaitingPrompt = cli;
    }

    private void consumeDiscardedPasteByte(int b) {
        String terminator = "\033[201~";
        discardEndMatch = b == terminator.charAt(discardEndMatch)
                ? discardEndMatch + 1 : b == 27 ? 1 : 0;
        if (discardEndMatch == terminator.length()) {
            discardEndMatch = 0;
            discardPaste = false;
            paste = false;
            cliPaste = false;
            secretPaste = false;
        }
    }

    private void discardRemainingPaste(byte[] data, int from) {
        if (!cliPaste) return;
        discardPaste = true;
        for (int i = from; i < data.length && discardPaste; i++) consumeDiscardedPasteByte(data[i] & 255);
    }

    private void rejectCliInput() {
        long revision = bridge.outputRevision();
        if (revision != unconfirmedNoticeRevision) {
            unconfirmedNoticeRevision = revision;
            submit.test(null);
        }
    }

    private void cancel() throws IOException {
        // Some device CLIs ignore Ctrl-C while editing. Move to the end, then clear the full line.
        write(cli ? new byte[]{5, 21} : new byte[]{3});
        bridge.resetInput();
        awaitingPrompt = cli;
    }

    private void write(byte[] data) throws IOException {
        synchronized (target) { target.write(data); target.flush(); }
    }
}
