package com.panora.gate.fortress.ssh;

import com.panora.gate.fortress.spi.*;
import com.panora.gate.fortress.ssh.vt.TerminalEmulationMode;
import com.panora.gate.fortress.ssh.vt.TerminalInputController;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class SshCliCompatibilityTest {
    @ParameterizedTest
    @EnumSource(value = TerminalEmulationMode.class, names = {"OFF", "SHADOW"})
    void devicePromptIsDisplayedAtEverySplitWithoutSendingBash(TerminalEmulationMode mode) throws Exception {
        String banner = "Device console\r\n<edge>";
        for (int split = 1; split < banner.length(); split++) {
            try (Fixture f = new Fixture(mode)) {
                assertEquals(0, f.target.bytes.size());
                f.feed(banner.substring(0, split));
                f.feed(banner.substring(split));
                assertTrue(f.auditor.isDeviceCli(), "split=" + split);
                assertEquals(banner, f.display.toString());
                assertEquals(0, f.target.bytes.size());
            }
        }
    }

    @Test
    void posixProbeWaitsForPromptAndBashStillUsesItsExistingMarkers() throws Exception {
        try (Fixture f = new Fixture(TerminalEmulationMode.SHADOW)) {
            f.target.echo = false;
            f.feed("Last login: today\r\n");
            assertEquals(0, f.target.bytes.size());
            f.feed("user@host:~$ ");
            assertTrue(f.target.bytes.toString(StandardCharsets.UTF_8).contains("$BASH_VERSION"));
            assertFalse(f.auditor.isReadyForInput());
            f.feed("LSPRB5.2LSPRE");
            f.feed("INIT_DONE_9527\r\n" + SshCommandAuditor.AUDIT_TOKEN + "rc=0|user@host:~$ ");
            assertTrue(f.auditor.isReadyForInput());
            assertFalse(f.auditor.isDeviceCli());
            assertTrue(f.auditor.isShellBash());
        }
    }

    @Test
    void nonBashProbeKeepsTheOriginalBannerWithoutInternalProbeEcho() throws Exception {
        try (Fixture f = new Fixture(TerminalEmulationMode.SHADOW)) {
            f.target.echo = false;
            f.feed("Original login banner\r\nuser@host:~$ ");
            f.feed("printf \"LSPRB%sLSPRE\" \"$BASH_VERSION\"\r\nLSPRBLSPREuser@host:~$ ");
            assertTrue(f.auditor.isDeviceCli());
            assertTrue(f.display.toString().contains("Original login banner"));
            assertTrue(f.display.toString().endsWith("user@host:~$ "));
            assertFalse(f.display.toString().contains("BASH_VERSION"));
            assertFalse(f.display.toString().contains("LSPRB"));
        }
    }

    @Test
    void timeoutRecoversWithoutAnotherOutputChunkOrAProbeResult() throws Exception {
        try (Fixture f = new Fixture(TerminalEmulationMode.SHADOW)) {
            f.target.echo = false;
            f.feed("user@host:~$ ");
            f.feed("printf \"LSPRB%sLSPRE\" \"$BASH_VERSION\"\r\n");
            var start = SshCommandAuditor.class.getDeclaredField("initStartTime");
            start.setAccessible(true);
            start.setLong(f.auditor, System.currentTimeMillis() - 120_000);
            f.auditor.timeSliceTick();
            assertTrue(f.auditor.isDeviceCli());
            assertTrue(f.auditor.isReadyForInput());
            assertFalse(f.display.isEmpty());
        }
    }

    @Test
    void silentInitializationAlsoHasABackendTimeout() throws Exception {
        try (Fixture f = new Fixture(TerminalEmulationMode.OFF)) {
            var start = SshCommandAuditor.class.getDeclaredField("initStartTime");
            start.setAccessible(true);
            start.setLong(f.auditor, 0);
            f.auditor.timeSliceTick();
            assertTrue(f.auditor.isReadyForInput());
            assertTrue(f.auditor.isDeviceCli());
            assertFalse(f.display.isEmpty());
            assertEquals(0, f.target.bytes.size());
        }
    }

    @Test
    void completedAndHistoryCommandsAreCheckedBeforeEnter() throws Exception {
        for (String keys : List.of("reb\t\rdisplay next\r", "\033[A\rdisplay next\r")) {
            try (Fixture f = new Fixture(TerminalEmulationMode.SHADOW)) {
                f.ready();
                f.input().accept(keys.getBytes(StandardCharsets.UTF_8));
                assertEquals(List.of("reboot"), f.checked);
                assertTrue(f.target.executed.isEmpty());
                assertFalse(f.target.bytes.toString(StandardCharsets.UTF_8).contains("display next"));
                assertFalse(f.target.bytes.toString(StandardCharsets.UTF_8).contains("\r"));
            }
        }
    }

    @Test
    void deniedLineIsClearedOnADeviceThatIgnoresCtrlCAndNextCommandStillWorks() throws Exception {
        try (Fixture f = new Fixture(TerminalEmulationMode.SHADOW)) {
            f.ready();
            var input = f.input();
            input.accept("reboot\r".getBytes(StandardCharsets.UTF_8));
            assertTrue(f.target.line.isEmpty());
            assertTrue(f.auditor.terminalBridge().currentLine().equals("<edge>"));
            assertTrue(f.target.bytes.toString(StandardCharsets.UTF_8).endsWith("\005\025"));
            input.accept("display version\r".getBytes(StandardCharsets.UTF_8));
            assertEquals(List.of("display version"), f.target.executed);
        }
    }

    @Test
    void plainAndBracketedPastesStopAtTheDeniedCommand() throws Exception {
        for (String keys : List.of("display version\rreboot\rdisplay next\r",
                "\033[200~display version\r\nreboot\rdisplay next\r\033[201~")) {
            try (Fixture f = new Fixture(TerminalEmulationMode.SHADOW)) {
                f.ready();
                f.input().accept(keys.getBytes(StandardCharsets.UTF_8));
                assertEquals(List.of("display version"), f.target.executed);
                assertEquals(List.of("display version", "reboot"), f.checked);
                assertFalse(f.target.bytes.toString(StandardCharsets.UTF_8).contains("display next"));
            }
        }
    }

    @Test
    void allowedPasteCanCrossDeviceConfigurationViews() throws Exception {
        try (Fixture f = new Fixture(TerminalEmulationMode.SHADOW)) {
            f.ready();
            f.input().accept("\033[200~system-view\r\ndisplay version\rquit\r\033[201~"
                    .getBytes(StandardCharsets.UTF_8));
            assertEquals(List.of("system-view", "display version", "quit"), f.target.executed);
            assertEquals(f.target.executed, f.checked);
            f.auditor.timeSliceTick();
            f.auditor.close();
            assertEquals(3, f.results.size());
            assertTrue(f.results.stream().allMatch(v -> v == AuditEventOutcome.UNKNOWN));
            assertFalse(f.target.bytes.toString(StandardCharsets.UTF_8).contains("printf"));
        }
    }

    @Test
    void missingEchoBlocksExecutionInsteadOfTrustingKeystrokes() throws Exception {
        try (Fixture f = new Fixture(TerminalEmulationMode.OFF)) {
            f.ready();
            f.target.echo = false;
            f.input().accept("reboot\r".getBytes(StandardCharsets.UTF_8));
            assertTrue(f.target.executed.isEmpty());
            assertFalse(f.target.bytes.toString(StandardCharsets.UTF_8).contains("\r"));
        }
    }

    @Test
    void approvalHoldsEnterAndReplayPersistsBeforeExecution() throws Exception {
        try (Fixture f = new Fixture(TerminalEmulationMode.SHADOW)) {
            f.ready();
            TerminalInputController input = f.input();
            input.accept("save\rdisplay next\r".getBytes(StandardCharsets.UTF_8));
            assertEquals(List.of("save"), f.approvals);
            assertTrue(f.target.executed.isEmpty());
            input.replayApproved("save", f.auditor::beginCommandAttempt);
            assertEquals(List.of("save"), f.target.executed);
            assertTrue(f.target.attemptBeforeEnter);
        }
    }

    @Test
    void pagerAllowsNavigationButCannotForwardAnUncheckedCommandOrReuseStaleOutput() throws Exception {
        try (Fixture f = new Fixture(TerminalEmulationMode.SHADOW)) {
            f.ready();
            var input = f.input();
            input.accept("display paged\r".getBytes(StandardCharsets.UTF_8));
            int before = f.target.bytes.size();
            input.accept("reboot\r".getBytes(StandardCharsets.UTF_8));
            assertEquals(before, f.target.bytes.size());
            input.accept(new byte[]{' '});
            assertEquals(" ", f.target.replies.toString());
            input.accept("reboot\r".getBytes(StandardCharsets.UTF_8));
            assertFalse(f.target.executed.contains("reboot"));
            input.accept("display paged\r".getBytes(StandardCharsets.UTF_8));
            f.target.echo = false;
            input.accept(new byte[]{' '});
            before = f.target.bytes.size();
            input.accept(new byte[]{'q'});
            assertEquals(before, f.target.bytes.size(), "A reply requires fresh device output");
        }
    }

    @Test
    void confirmationIsBoundToItsAllowedCommandAndBuffersOnlyOneYnAnswer() throws Exception {
        try (Fixture f = new Fixture(TerminalEmulationMode.SHADOW)) {
            f.ready();
            var input = f.input();
            input.accept("confirm\r".getBytes(StandardCharsets.UTF_8));
            int before = f.target.bytes.size();
            input.accept("yes\rreboot\r".getBytes(StandardCharsets.UTF_8));
            assertEquals(before, f.target.bytes.size());
            input.accept(new byte[]{'y'});
            assertEquals(before, f.target.bytes.size(), "Do not send a partial answer");
            input.accept(new byte[]{'\r', '\n'});
            assertEquals("y\r", f.target.replies.toString());
            assertEquals(List.of("confirm"), f.checked);
            input.accept("reboot\r".getBytes(StandardCharsets.UTF_8));
            assertFalse(f.target.executed.contains("reboot"));
        }
    }

    @Test
    void pagerAndConfirmationTextAloneDoNotAuthorizeInput() throws Exception {
        for (String screen : List.of("---- More ----", "Continue? [Y/N]:", "Enter Password:",
                "Info: The terminal is locked.")) {
            try (Fixture f = new Fixture(TerminalEmulationMode.SHADOW)) {
                f.ready();
                f.feed("\r\n" + screen);
                f.input().accept("y\r".getBytes(StandardCharsets.UTF_8));
                assertEquals(0, f.target.bytes.size());
            }
        }
    }

    @ParameterizedTest
    @EnumSource(value = TerminalEmulationMode.class, names = {"OFF", "SHADOW"})
    void lockPasswordsStayHiddenAndNormalCommandRulesResumeAfterUnlock(TerminalEmulationMode mode) throws Exception {
        String secret = "Synthetic-Only9";
        try (Fixture f = new Fixture(mode)) {
            f.ready();
            var input = f.input();
            input.accept("l\r".getBytes(StandardCharsets.UTF_8));
            assertTrue(f.display.toString().endsWith("Enter Password:"));
            assertTrue(f.target.secrets.isEmpty(), "Never reuse an SSH login password");
            input.accept((secret + "\r\n").getBytes(StandardCharsets.UTF_8));
            assertTrue(f.display.toString().endsWith("Confirm Password:"));
            input.accept((secret + "\r").getBytes(StandardCharsets.UTF_8));
            assertTrue(f.display.toString().contains("The terminal is locked."));
            int before = f.target.bytes.size();
            input.accept("reboot".getBytes(StandardCharsets.UTF_8));
            assertEquals(before, f.target.bytes.size(), "Only Enter can request the unlock prompt");
            input.accept(new byte[]{'\r'});
            input.accept((secret + "\r").getBytes(StandardCharsets.UTF_8));
            assertEquals(List.of(secret, secret, secret), f.target.secrets);
            input.accept("reboot\r".getBytes(StandardCharsets.UTF_8));
            input.accept("display version\r".getBytes(StandardCharsets.UTF_8));
            assertEquals(List.of("l", "display version"), f.target.executed);
            assertEquals(List.of("l", "reboot", "display version"), f.checked);
            f.auditor.close();
            assertTrue(f.auditStrings.stream().anyMatch(s -> s.contains("[hidden input]")));
            for (String text : f.auditStrings) assertFalse(text.contains(secret));
            assertFalse(f.display.toString().contains(secret));
            assertTrue(f.approvals.isEmpty());
        }
    }

    @Test
    void hiddenInputSupportsEditingAndMaskedEchoWithoutBecomingACommand() throws Exception {
        try (Fixture f = new Fixture(TerminalEmulationMode.SHADOW)) {
            f.ready();
            f.target.maskSecrets = true;
            var input = f.input();
            input.accept("l\r".getBytes(StandardCharsets.UTF_8));
            input.accept("Synthetic-OnlyX\1779\r".getBytes(StandardCharsets.UTF_8));
            assertEquals(List.of("Synthetic-Only9"), f.target.secrets);
            assertEquals(List.of("l"), f.checked);
            assertEquals(0, f.unconfirmedNotices);
            input.accept(new byte[]{3});
            input.accept("reboot\r".getBytes(StandardCharsets.UTF_8));
            input.accept("display version\r".getBytes(StandardCharsets.UTF_8));
            assertEquals(List.of("l", "display version"), f.target.executed);
            f.auditor.close();
            assertFalse(String.join("", f.auditStrings).contains("Synthetic-Only"));
        }
    }

    @Test
    void hiddenInputHonorsFreezeAndNeedsNewOutputAfterSubmission() throws Exception {
        try (Fixture f = new Fixture(TerminalEmulationMode.SHADOW)) {
            f.ready();
            var input = f.input();
            input.accept("l\r".getBytes(StandardCharsets.UTF_8));
            int before = f.target.bytes.size();
            f.frozen.set(true);
            input.accept("Synthetic-Only9\r".getBytes(StandardCharsets.UTF_8));
            assertEquals(before, f.target.bytes.size());
            f.frozen.set(false);
            f.target.silentSecretReply = true;
            input.accept("Synthetic-Only9\r".getBytes(StandardCharsets.UTF_8));
            before = f.target.bytes.size();
            input.accept("reboot\r".getBytes(StandardCharsets.UTF_8));
            input.accept("display version\r".getBytes(StandardCharsets.UTF_8));
            assertEquals(before, f.target.bytes.size());
            assertEquals(1, f.unconfirmedNotices);
            assertEquals(List.of("l"), f.checked);
        }
    }

    @Test
    void passwordPasteIsSingleLineAndCannotOriginateFromACommandPaste() throws Exception {
        try (Fixture f = new Fixture(TerminalEmulationMode.SHADOW)) {
            f.ready();
            var input = f.input();
            input.accept("\033[200~l\rSynthetic-Only9\r\033[201~".getBytes(StandardCharsets.UTF_8));
            assertTrue(f.target.secret.isEmpty());
            assertTrue(f.target.secrets.isEmpty());
            input.accept("\033[200~Synthetic-Only9\033[201~".getBytes(StandardCharsets.UTF_8));
            assertTrue(f.target.secrets.isEmpty(), "Pasting never submits the password automatically");
            input.accept(new byte[]{'\r'});
            assertEquals(List.of("Synthetic-Only9"), f.target.secrets);
            input.accept(new byte[]{3});
            input.accept("display version\r".getBytes(StandardCharsets.UTF_8));
            assertEquals(List.of("l", "display version"), f.target.executed);
        }
    }

    @Test
    void newlineInPasswordPasteCancelsPartialInputAndDiscardsRemainingCommands() throws Exception {
        try (Fixture f = new Fixture(TerminalEmulationMode.SHADOW)) {
            f.ready();
            var input = f.input();
            input.accept("l\r".getBytes(StandardCharsets.UTF_8));
            input.accept("\033[200~Synthetic-Only9\nreboot\r\033[201~display tail\r"
                    .getBytes(StandardCharsets.UTF_8));
            assertTrue(f.target.secret.isEmpty());
            assertTrue(f.target.secrets.isEmpty());
            assertEquals(List.of("l"), f.target.executed);
            input.accept("display version\r".getBytes(StandardCharsets.UTF_8));
            assertEquals(List.of("l", "display version"), f.target.executed);
        }
    }

    @Test
    void unrecognizedPromptReportsOnlyOnceUntilRemoteOutputChanges() throws Exception {
        try (Fixture f = new Fixture(TerminalEmulationMode.SHADOW)) {
            f.ready();
            f.feed("\r\nUnknown input:");
            var input = f.input();
            for (byte b : "arbitrary".getBytes(StandardCharsets.UTF_8)) input.accept(new byte[]{b});
            assertEquals(1, f.unconfirmedNotices);
            assertEquals(0, f.target.bytes.size());
            f.feed("\r\nAnother unknown input:");
            input.accept(new byte[]{'a'});
            assertEquals(2, f.unconfirmedNotices);
        }
    }

    private static final class Fixture implements AutoCloseable {
        final StringBuilder display = new StringBuilder();
        final List<String> checked = new ArrayList<>();
        final List<String> approvals = new ArrayList<>();
        final List<AuditEventOutcome> results = new ArrayList<>();
        final List<String> auditStrings = new ArrayList<>();
        final AtomicBoolean frozen = new AtomicBoolean();
        final DeviceOutput target = new DeviceOutput();
        final SshCommandAuditor auditor;
        int attempts;
        int unconfirmedNotices;

        Fixture(TerminalEmulationMode mode) throws Exception {
            AtomicLong ids = new AtomicLong();
            ProtocolAuditSink sink = (ProtocolAuditSink) Proxy.newProxyInstance(
                    ProtocolAuditSink.class.getClassLoader(), new Class<?>[]{ProtocolAuditSink.class},
                    (proxy, method, args) -> {
                        if (args != null) for (Object arg : args) if (arg instanceof String text) auditStrings.add(text);
                        AuditEventPhase phase = AuditEventPhase.RECORDED;
                        if (method.getName().startsWith("auditAttempt")) { attempts++; phase = AuditEventPhase.ATTEMPT; }
                        if (method.getName().startsWith("auditResult")) {
                            results.add((AuditEventOutcome) args[5]);
                            phase = AuditEventPhase.RESULT;
                        }
                        return method.getReturnType() == AuditReceipt.class
                                ? new AuditReceipt(ids.incrementAndGet(), "cli-test", "test", phase) : null;
                    });
            SessionRecorder recorder = (SessionRecorder) Proxy.newProxyInstance(
                    SessionRecorder.class.getClassLoader(), new Class<?>[]{SessionRecorder.class},
                    (proxy, method, args) -> {
                        if (args != null) for (Object arg : args) if (arg instanceof String text) auditStrings.add(text);
                        if (method.getReturnType() == long.class) return 0L;
                        if (method.getReturnType() == boolean.class) return true;
                        return null;
                    });
            auditor = new SshCommandAuditor("cli-test", 1L, sink, recorder,
                    (user, protocol, command) -> {
                        checked.add(command);
                        if ("reboot".equals(command)) return CommandRuleDecision.deny("blocked", "test");
                        if ("save".equals(command)) return CommandRuleDecision.approvalRequired("approval", "test", "{}");
                        return CommandRuleDecision.allow();
                    });
            auditor.enableTerminalEmulation(mode, target, 120, 30);
            auditor.setInitializationOutput(display::append);
            auditor.installAuditHijack(target);
        }

        void feed(String value) { auditor.handleChunk(value, display::append); }
        void ready() { feed("Device console\r\n" + target.prompt); }
        TerminalInputController input() {
            return new TerminalInputController(target, auditor.terminalBridge(), command -> {
                if (command == null) unconfirmedNotices++;
                var verdict = auditor.checkCommandLine(command);
                if (verdict.approval) approvals.add(command);
                if (verdict.denied || verdict.approval) { auditor.auditBlocked(command, "held"); return false; }
                auditor.beginCommandAttempt(command);
                return true;
            }, frozen::get, true);
        }
        @Override public void close() { auditor.close(); }

        final class DeviceOutput extends OutputStream {
            final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            final List<String> executed = new ArrayList<>();
            final StringBuilder line = new StringBuilder();
            final StringBuilder escape = new StringBuilder();
            final StringBuilder replies = new StringBuilder();
            final StringBuilder secret = new StringBuilder();
            final List<String> secrets = new ArrayList<>();
            String interaction;
            String prompt = "<edge>";
            boolean echo = true;
            boolean attemptBeforeEnter = true;
            boolean maskSecrets;
            boolean silentSecretReply;

            @Override public void write(int value) {
                bytes.write(value);
                if (!echo) return;
                char ch = (char) value;
                if (interaction != null && interaction.startsWith("secret-")) {
                    if (ch == 3) {
                        secret.setLength(0); interaction = null;
                        feed("\r\n" + prompt);
                    } else if (ch == 21) {
                        secret.setLength(0);
                    } else if (ch == 8 || ch == 127) {
                        if (!secret.isEmpty()) {
                            secret.setLength(secret.length() - 1);
                            if (maskSecrets) feed("\b \b");
                        }
                    } else if (ch == '\r' || ch == '\n') {
                        secrets.add(secret.toString()); secret.setLength(0);
                        if (silentSecretReply) return;
                        if (interaction.equals("secret-enter")) {
                            interaction = "secret-confirm"; feed("\r\nConfirm Password:");
                        } else if (interaction.equals("secret-confirm")) {
                            interaction = "locked"; feed("\r\nInfo: The terminal is locked.\r\n");
                        } else {
                            interaction = null; feed("\r\n" + prompt);
                        }
                    } else {
                        secret.append(ch);
                        if (maskSecrets) feed("*");
                    }
                    return;
                }
                if ("locked".equals(interaction)) {
                    if (ch == '\r' || ch == '\n') {
                        interaction = "secret-unlock"; feed("\r\nEnter Password:");
                    }
                    return;
                }
                if (ch == 27 || !escape.isEmpty()) {
                    escape.append(ch);
                    if (escape.toString().equals("\033[A")) {
                        line.setLength(0); line.append("reboot"); escape.setLength(0);
                        feed("\r\033[2K" + prompt + line);
                    }
                    return;
                }
                if (ch == 3 || ch == 5) return; // This device ignores Ctrl-C while editing; Ctrl-E moves to the end.
                if (ch == 21) {
                    interaction = null;
                    line.setLength(0);
                    feed("\r\033[2K" + prompt);
                } else if (interaction != null) {
                    replies.append(ch);
                    if (interaction.equals("pager") || ch == '\r' || ch == '\n') {
                        interaction = null;
                        feed("\r\nresult\r\n" + prompt);
                    } else feed(Character.toString(ch));
                } else if (ch == '\r' || ch == '\n') {
                    if (!line.isEmpty()) {
                        attemptBeforeEnter &= attempts > executed.size();
                        String command = line.toString();
                        executed.add(command);
                        if (command.equals("system-view")) prompt = "[edge]";
                        if (command.equals("quit")) prompt = "<edge>";
                        line.setLength(0);
                        if (command.equals("l")) {
                            interaction = "secret-enter";
                            feed("\r\nPlease configure the login password (8-16)\r\nEnter Password:");
                            return;
                        }
                        if (command.equals("display paged") || command.equals("confirm")) {
                            interaction = command.equals("confirm") ? "confirm" : "pager";
                            feed("\r\n" + (interaction.equals("pager") ? "---- More ----" : "Continue? [Y/N]:"));
                            return;
                        }
                    }
                    feed("\r\nresult\r\n" + prompt);
                } else if (ch == '\t') {
                    line.setLength(0); line.append("reboot");
                    feed("\r\033[2K" + prompt + line);
                } else {
                    line.append(ch);
                    feed(Character.toString(ch));
                }
            }
        }
    }
}
