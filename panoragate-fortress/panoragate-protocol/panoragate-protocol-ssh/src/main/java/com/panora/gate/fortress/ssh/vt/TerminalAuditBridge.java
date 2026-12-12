package com.panora.gate.fortress.ssh.vt;

import com.panora.gate.fortress.ssh.ShellPrompt;
import com.panora.gate.fortress.spi.AuditContentType;
import java.util.Objects;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * Observes screen echo and submission intent without retaining keystroke text.
 * Prompt return is an inference, so completion never asserts an exit status.
 */
public final class TerminalAuditBridge {
    public static final String HIDDEN_INPUT = "[hidden input]";
    private static final int MAX_COMMAND = 16384;
    private static final int MAX_EVIDENCE = 32768;
    private static final Pattern SECRET_PROMPT = Pattern.compile(
            "(?i).*(?:password|passphrase|\\u5bc6\\u7801|\\u53e3\\u4ee4)[^\\r\\n]*[:\\uff1a]\\s*[*\\u2022\\u25cf]*\\s*$");
    private static final Pattern CLI_PAGER = Pattern.compile(
            "(?i).*?-{2,}\\s*(?:more|\\(more\\))\\s*-{2,}(?:\\s*\\([^\\r\\n]*\\))?\\s*$");
    private static final Pattern CLI_CONFIRMATION = Pattern.compile(
            "(?i).*?(?:\\[\\s*[yn]\\s*/\\s*[yn]\\s*\\]|\\(\\s*[yn]\\s*/\\s*[yn]\\s*\\))\\s*[:?]?\\s*$");
    private static final Pattern CLI_LOCKED = Pattern.compile(
            "(?i)(?:Info:\\s*)?(?:The\\s+)?(?:terminal|user interface|screen)\\s+is\\s+locked\\.?");
    private final VtEmulator vt;
    private final Consumer<Completion> completed;
    private final LongSupplier clock;
    private boolean cliPrompts;
    private Anchor anchor;
    private String prompt;
    private String command;
    private boolean editing;
    private boolean submitted;
    private boolean confirmed;
    private boolean interrupted;
    private long interactiveAuthorizedUntil;
    private boolean interactiveActive;
    private long lastOutputNanos;
    private long revision;
    private long inputRevision;
    private long cliReplyRevision = -1;
    private VtEmulator.Snapshot beforeSubmit;
    private VtEmulator.Snapshot previous;
    private final Map<Integer, EvidenceLine> evidence = new TreeMap<>();
    private final List<Output> outputParts = new ArrayList<>();
    private int evidenceSize;
    private int outputSize;
    private boolean evidenceTruncated;
    private String interactiveEvidence;
    private final ArrayDeque<Observation> observations = new ArrayDeque<>();

    public TerminalAuditBridge(VtEmulator vt, Consumer<Completion> completed) {
        this(vt, completed, System::nanoTime);
    }

    TerminalAuditBridge(VtEmulator vt, Consumer<Completion> completed, LongSupplier clock) {
        this.vt = Objects.requireNonNull(vt);
        this.completed = Objects.requireNonNull(completed);
        this.clock = Objects.requireNonNull(clock);
        previous = vt.snapshot();
    }

    public synchronized void output(String data) {
        if (evidenceTruncated || command == null && !editing && observations.isEmpty()) {
            vt.append(data);
            observeScreen();
            notifyAll();
            return;
        }
        // Observe each physical line before a large chunk scrolls it out of the screen.
        int start = 0;
        for (int end; (end = data.indexOf('\n', start)) >= 0; start = end + 1) {
            vt.append(data.substring(start, end + 1));
            observeScreen();
        }
        if (start < data.length()) {
            vt.append(data.substring(start));
            observeScreen();
        }
        notifyAll();
    }

    private void observeScreen() {
        revision++;
        lastOutputNanos = clock.getAsLong();
        VtEmulator.Snapshot screen = vt.snapshot();
        if (!previous.alternateScreen() && screen.alternateScreen()) {
            flushEvidence(false);
            interactiveActive = command != null && interactiveAuthorizedUntil != 0
                    && clock.getAsLong() < interactiveAuthorizedUntil;
            interactiveAuthorizedUntil = 0;
        }
        if (previous.alternateScreen() && !screen.alternateScreen()) {
            flushInteractiveEvidence();
            interactiveActive = false;
            interactiveAuthorizedUntil = 0;
        }
        if (screen.alternateScreen() && interactiveActive) {
            String text = String.join("\n", screen.lines());
            interactiveEvidence = text.substring(0, Math.min(text.length(), MAX_EVIDENCE));
            if (text.length() > MAX_EVIDENCE) evidenceTruncated = true;
        }
        if (submitted && beforeSubmit != null
                && (screen.cursorRow() != beforeSubmit.cursorRow()
                || screen.scrollCount() != beforeSubmit.scrollCount() || screen.alternateScreen())) {
            confirmed = true;
            submitted = false;
        }
        if (editing && anchor != null && !screen.alternateScreen()) relocateAnchor(screen);
        if (command != null && !screen.alternateScreen() && !previous.alternateScreen()) {
            int scrollDelta = screen.scrollCount() - previous.scrollCount();
            int scrolled = Math.min(1900, Math.max(0, scrollDelta));
            for (int row = -scrolled; row < 0; row++) {
                int oldRow = row + scrollDelta;
                if (oldRow >= previous.rows()
                        || !vt.text(row, 0, screen.columns()).equals(previous.lines().get(oldRow))
                        || vt.wrapped(row) != previous.wrapped().get(oldRow)) {
                    captureLine(row, screen);
                }
            }
            for (int row = 0; row < screen.rows(); row++) {
                String line = screen.lines().get(row);
                int oldRow = row + scrollDelta;
                if (oldRow < 0 || oldRow >= previous.rows() || !line.equals(previous.lines().get(oldRow)))
                    captureLine(row, screen);
            }
        }
        previous = screen;
    }

    public synchronized void input(char ch) {
        if (ch == 3) {
            interrupted = true;
            editing = false;
            anchor = null;
            return;
        }
        if (ch == '\r' || ch == '\n') {
            editing = false;
            anchor = null;
            return;
        }
        if (!editing && !vt.snapshot().alternateScreen()) {
            tick();
            VtEmulator.Snapshot screen = vt.snapshot();
            updatePrompt(screen);
            anchor = new Anchor(screen.cursorRow(), screen.cursorColumn(), screen.scrollCount(),
                    vt.text(screen.cursorRow(), 0, screen.cursorColumn()).stripTrailing());
            if (prompt == null) prompt = anchor.prefix();
            editing = true;
        }
        inputRevision = revision;
    }

    /** Null means the screen cannot confirm a command and the caller must block. */
    public synchronized String commandLine(boolean awaitEcho) {
        if (vt.snapshot().alternateScreen()) return interactive() ? "" : null;
        if (!editing) return "";
        if (anchor == null) return null;
        if (awaitEcho) {
            long deadline = System.nanoTime() + 500_000_000L;
            while (System.nanoTime() < deadline && (revision <= inputRevision
                    || clock.getAsLong() - lastOutputNanos < 20_000_000L)) {
                try { wait(20); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); return null; }
            }
        }
        String line = echoedLine();
        if (line == null) return null;
        // Absence of echo alone is also caused by delayed output. Only a running
        // command at a visible secret prompt may submit without an echo.
        if (revision <= inputRevision) return line.isEmpty() && command != null && confirmed
                && SECRET_PROMPT.matcher(anchor.prefix()).matches() ? HIDDEN_INPUT : null;
        if (command == null) return line;
        if (cliPrompts) return Objects.equals(anchor.prefix(), prompt) ? line : command + "\n" + line;
        return confirmed && ">".equals(anchor.prefix()) ? command + "\n" + line : null;
    }

    private String echoedLine() {
        if (!relocateAnchor(vt.snapshot())) return null;
        return echoedLine(anchor);
    }

    private boolean relocateAnchor(VtEmulator.Snapshot screen) {
        if (anchor == null) return false;
        int row = screen.cursorRow();
        while (row > -Math.min(1900, vt.transcriptRows()) && vt.wrapped(row - 1)) row--;
        if (row + screen.scrollCount() < anchor.row() + anchor.scrollCount()
                || !vt.text(row, 0, anchor.column()).stripTrailing().equals(anchor.prefix())) return false;
        anchor = new Anchor(row, anchor.column(), screen.scrollCount(), anchor.prefix());
        return true;
    }

    private String echoedLine(Anchor from) {
        if (from == null) return null;
        VtEmulator.Snapshot screen = vt.snapshot();
        int row = from.row() - (screen.scrollCount() - from.scrollCount());
        if (row < -1900 || row >= screen.rows()) return null;
        if (!vt.text(row, 0, from.column()).stripTrailing().equals(from.prefix())) return null;
        StringBuilder line = new StringBuilder(vt.text(row, from.column(), screen.columns()));
        while (vt.wrapped(row) && ++row < screen.rows()) {
            if (line.length() >= MAX_COMMAND) return null;
            line.append(vt.text(row, 0, screen.columns()));
        }
        if (line.length() >= MAX_COMMAND) return null;
        return line.toString().stripTrailing();
    }

    /** Shadow waits for output asynchronously; input forwarding never waits for an echo. */
    public synchronized void observeSubmission(Consumer<String> observed) {
        if (anchor == null || vt.snapshot().alternateScreen()) return;
        if (observations.size() == 128) observations.removeFirst();
        observations.addLast(new Observation(anchor, observed, revision, clock.getAsLong()));
    }

    public synchronized void submit(String line) {
        if (line == null || line.isBlank() || HIDDEN_INPUT.equals(line) || vt.snapshot().alternateScreen()) {
            if (HIDDEN_INPUT.equals(line)) {
                flushEvidence(false);
                appendOutput(HIDDEN_INPUT + "\n", AuditContentType.INPUT_ECHO);
            }
            return;
        }
        if (command != null && !line.startsWith(command + "\n")) finish("next submission");
        command = line;
        beforeSubmit = vt.snapshot();
        // Store echo as its own category; identical text printed later is still output.
        if (anchor != null) {
            int row = anchor.row() - (beforeSubmit.scrollCount() - anchor.scrollCount());
            int lastRow = row;
            while (lastRow < beforeSubmit.rows() - 1 && vt.wrapped(lastRow)) lastRow++;
            for (; row <= lastRow; row++) {
                putEvidence(row + beforeSubmit.scrollCount(), vt.text(row, 0, beforeSubmit.columns()),
                        vt.wrapped(row), AuditContentType.INPUT_ECHO);
            }
        }
        submitted = true;
        confirmed = false;
    }

    public synchronized void beforeSubmission(String line) {
        if (command != null && !line.startsWith(command + "\n")) finish("next submission");
    }

    public synchronized void tick() {
        if (clock.getAsLong() - lastOutputNanos >= 100_000_000L) {
            while (!observations.isEmpty()) {
                Observation next = observations.getFirst();
                if (revision <= next.revision() && clock.getAsLong() - next.createdNanos() < 2_000_000_000L)
                    break;
                Observation observation = observations.removeFirst();
                String line = echoedLine(observation.anchor());
                if (line != null && !line.isBlank()) observation.observed().accept(line);
            }
        }
        if (command == null || editing || !confirmed || vt.snapshot().alternateScreen()) return;
        if (clock.getAsLong() - lastOutputNanos < 100_000_000L) return;
        VtEmulator.Snapshot screen = vt.snapshot();
        updatePrompt(screen);
        if (!cliPrompts || command == null) return;
        String prefix = vt.text(screen.cursorRow(), 0, screen.cursorColumn()).stripTrailing();
        if (prompt != null && prefix.equals(prompt)) finish(interrupted ? "interrupt" : "prompt return");
    }

    public synchronized void resetInput() { editing = false; anchor = null; }

    public synchronized boolean awaitPrompt() {
        long deadline = System.nanoTime() + 500_000_000L;
        while (System.nanoTime() < deadline) {
            VtEmulator.Snapshot screen = vt.snapshot();
            updatePrompt(screen);
            if (!screen.alternateScreen() && prompt != null
                    && prompt.equals(vt.text(screen.cursorRow(), 0, screen.cursorColumn()).stripTrailing())
                    && clock.getAsLong() - lastOutputNanos >= 100_000_000L) return true;
            try { wait(20); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
        }
        return false;
    }

    /** Replies are available only within a confirmed command, never as a raw input bypass. */
    public synchronized CliInputState awaitCliInput() {
        long deadline = System.nanoTime() + 500_000_000L;
        while (System.nanoTime() < deadline) {
            VtEmulator.Snapshot screen = vt.snapshot();
            if (!screen.alternateScreen() && revision > cliReplyRevision
                    && clock.getAsLong() - lastOutputNanos >= 100_000_000L) {
                updatePrompt(screen);
                String line = currentLine();
                if (prompt != null && prompt.equals(line)) return CliInputState.COMMAND;
                if (command != null && confirmed && !editing) {
                    if (SECRET_PROMPT.matcher(line).matches()) return CliInputState.SECRET;
                    if (CLI_PAGER.matcher(line).matches()) return CliInputState.PAGER;
                    if (CLI_CONFIRMATION.matcher(line).matches()) return CliInputState.CONFIRMATION;
                    String status = line.isEmpty() ? vt.text(screen.cursorRow() - 1, 0, screen.columns()).strip() : line;
                    if (CLI_LOCKED.matcher(status).matches()) return CliInputState.LOCKED;
                }
            }
            try { wait(20); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); return CliInputState.NONE; }
        }
        return CliInputState.NONE;
    }

    /** A second reply must wait for fresh target output after the preceding reply. */
    public synchronized void cliReplySent() { cliReplyRevision = revision; }

    public synchronized long outputRevision() { return revision; }

    public enum CliInputState { COMMAND, PAGER, CONFIRMATION, SECRET, LOCKED, NONE }

    /** Device configuration views have different prompts; each return still ends a command. */
    public synchronized void enableCliPrompts() { cliPrompts = true; }

    public synchronized String currentLine() {
        VtEmulator.Snapshot screen = vt.snapshot();
        return vt.text(screen.cursorRow(), 0, screen.cursorColumn()).stripTrailing();
    }

    private void updatePrompt(VtEmulator.Snapshot screen) {
        if (editing || screen.alternateScreen()) return;
        String candidate = vt.text(screen.cursorRow(), 0, screen.cursorColumn()).stripTrailing();
        if (cliPrompts) {
            if (!ShellPrompt.isCommandPrompt(candidate)) return;
        } else if (command == null || !confirmed
                || !candidate.equals(vt.text(screen.cursorRow(), 0, screen.columns()).stripTrailing())
                || !(candidate.equals(prompt) || ShellPrompt.isShellPrimary(candidate))) {
            return;
        }
        prompt = candidate;
        if (command != null && confirmed) finish(interrupted ? "interrupt" : "prompt return");
    }

    public synchronized void resize(int columns, int rows) {
        flushEvidence(false);
        vt.resize(columns, rows);
        // Reflow invalidates an in-progress command anchor; refuse an uncertain submission.
        if (editing) anchor = null;
        previous = vt.snapshot();
    }

    public synchronized boolean interactive() {
        return vt.snapshot().alternateScreen() && interactiveActive;
    }

    public synchronized void authorizeInteractiveLaunch() {
        interactiveAuthorizedUntil = clock.getAsLong() + 10_000_000_000L;
    }

    public synchronized boolean bracketedPaste() { return vt.bracketedPaste(); }

    public synchronized void close() {
        tick();
        observations.clear();
        if (command != null) finish("session close");
    }

    private void captureLine(int row, VtEmulator.Snapshot screen) {
        int absoluteRow = row + screen.scrollCount();
        String line = vt.text(row, 0, screen.columns());
        EvidenceLine existing = evidence.get(absoluteRow);
        if (existing != null && existing.type() == AuditContentType.INPUT_ECHO && existing.text().equals(line)) return;
        AuditContentType type = editing && anchor != null
                && absoluteRow >= anchor.row() + anchor.scrollCount()
                ? AuditContentType.INPUT_ECHO : AuditContentType.COMMAND_OUTPUT;
        putEvidence(absoluteRow, line, vt.wrapped(row), type);
    }

    private void putEvidence(int row, String text, boolean wrapped, AuditContentType type) {
        EvidenceLine old = evidence.get(row);
        int oldSize = old == null ? 0 : old.text().length() + 1;
        int available = MAX_EVIDENCE - evidenceSize + oldSize;
        if (available <= 1) { evidenceTruncated = true; return; }
        if (text.length() + 1 > available) {
            text = text.substring(0, available - 1);
            evidenceTruncated = true;
        }
        evidence.put(row, new EvidenceLine(text, wrapped, type));
        evidenceSize += text.length() + 1 - oldSize;
    }

    private void flushEvidence(boolean promptReturned) {
        VtEmulator.Snapshot screen = vt.snapshot();
        int promptRow = screen.cursorRow() + screen.scrollCount();
        for (var entry : evidence.entrySet()) {
            EvidenceLine line = entry.getValue();
            AuditContentType type = line.type();
            if (promptReturned && entry.getKey() == promptRow && prompt != null
                    && line.text().stripTrailing().equals(prompt)) type = AuditContentType.PROMPT;
            else if (!promptReturned && entry.getKey() == promptRow && type == AuditContentType.COMMAND_OUTPUT)
                type = AuditContentType.UNCLASSIFIED;
            appendOutput(line.text() + (line.wrapped() ? "" : "\n"), type);
        }
        evidence.clear();
    }

    private void appendOutput(String text, AuditContentType type) {
        int available = MAX_EVIDENCE - outputSize;
        if (text.length() > available) {
            text = text.substring(0, available);
            evidenceTruncated = true;
        }
        if (text.isEmpty()) return;
        outputSize += text.length();
        if (!outputParts.isEmpty() && outputParts.getLast().type() == type) {
            Output last = outputParts.removeLast();
            outputParts.add(new Output(last.text() + text, type));
        } else outputParts.add(new Output(text, type));
    }

    private void finish(String reason) {
        VtEmulator.Snapshot screen = vt.snapshot();
        boolean returned = !editing && !screen.alternateScreen() && confirmed && prompt != null
                && vt.text(screen.cursorRow(), 0, screen.columns()).stripTrailing().equals(prompt);
        flushEvidence(returned);
        flushInteractiveEvidence();
        Completion event = new Completion(command, List.copyOf(outputParts), reason, confirmed, null, evidenceTruncated);
        command = null;
        outputParts.clear();
        evidenceSize = 0;
        outputSize = 0;
        evidenceTruncated = false;
        confirmed = false;
        interrupted = false;
        interactiveActive = false;
        interactiveAuthorizedUntil = 0;
        completed.accept(event);
    }

    private void flushInteractiveEvidence() {
        if (interactiveEvidence == null) return;
        appendOutput(interactiveEvidence, AuditContentType.INTERACTIVE_SCREEN);
        interactiveEvidence = null;
    }

    private record Anchor(int row, int column, int scrollCount, String prefix) { }
    private record Observation(Anchor anchor, Consumer<String> observed, long revision, long createdNanos) { }
    private record EvidenceLine(String text, boolean wrapped, AuditContentType type) { }
    public record Output(String text, AuditContentType type) { }
    public record Completion(String command, List<Output> outputs, String reason,
                             boolean executionConfirmed, Long exitCode, boolean truncated) {
        public String screenEvidence() {
            StringBuilder result = new StringBuilder();
            for (Output output : outputs) {
                if (output.type() != AuditContentType.INPUT_ECHO && output.type() != AuditContentType.PROMPT)
                    result.append(output.text());
            }
            return result.toString();
        }
    }
}
