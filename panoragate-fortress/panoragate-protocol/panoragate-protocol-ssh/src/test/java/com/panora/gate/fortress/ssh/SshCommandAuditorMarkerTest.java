package com.panora.gate.fortress.ssh;

import com.panora.gate.fortress.spi.AuditEventOutcome;
import com.panora.gate.fortress.spi.AuditEventPhase;
import com.panora.gate.fortress.spi.AuditReceipt;
import com.panora.gate.fortress.spi.AuditCommandSource;
import com.panora.gate.fortress.spi.AuditContentType;
import com.panora.gate.fortress.spi.AuditMetadata;
import com.panora.gate.fortress.spi.CommandRuleDecision;
import com.panora.gate.fortress.spi.ProtocolAuditSink;
import com.panora.gate.fortress.spi.SessionRecorder;
import com.panora.gate.fortress.ssh.vt.TerminalEmulationMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class SshCommandAuditorMarkerTest {
    @ParameterizedTest
    @EnumSource(value = TerminalEmulationMode.class, names = {"OFF", "SHADOW"})
    void fullHistoryReportCorrectsIncompleteTabInputOnlyOnce(TerminalEmulationMode mode) {
        Fixture fixture = new Fixture(mode);
        fixture.initialize();
        fixture.auditor.beginCommandAttempt("cat /tm/a");
        fixture.feed("cat /tmp/alpha/a.txt\r\n" + SshAuditBootstrap.CMD_BEGIN + "cat /tmp/alpha/a.txt"
                + SshAuditBootstrap.CMD_END + "FILE\r\n"
                + SshCommandAuditor.AUDIT_CMD_TOKEN + "cat]\r\n");
        fixture.feed(SshCommandAuditor.AUDIT_TOKEN + "rc=0|" + PROMPT);
        assertEquals("cat /tmp/alpha/a.txt", fixture.resultCommands.getFirst());
        assertEquals(AuditCommandSource.SHELL_REPORT, fixture.resultMetadata.getFirst().commandSource());
        assertEquals(AuditContentType.COMMAND_OUTPUT, fixture.resultMetadata.getFirst().contentType());
        assertTrue(fixture.contentTypes.contains(AuditContentType.INPUT_ECHO));
        fixture.auditor.close();
    }

    @ParameterizedTest
    @EnumSource(value = TerminalEmulationMode.class, names = {"OFF", "SHADOW"})
    void individualTrapReportsCannotReplaceCompoundSubmission(TerminalEmulationMode mode) {
        Fixture fixture = new Fixture(mode);
        fixture.initialize();
        fixture.auditor.beginCommandAttempt("echo first && echo second");
        fixture.feed(SshCommandAuditor.AUDIT_CMD_TOKEN + "echo first]first\r\n"
                + SshCommandAuditor.AUDIT_CMD_TOKEN + "echo second]second\r\n"
                + SshCommandAuditor.AUDIT_TOKEN + "rc=0|" + PROMPT);
        assertEquals("echo first && echo second", fixture.resultCommands.getFirst());
        fixture.auditor.close();
    }
    private static final String PROMPT = "user@host:~$ ";
    private static final String INITIAL = "INIT_DONE_9527\r\n" + SshCommandAuditor.AUDIT_TOKEN + "rc=0|" + PROMPT;

    @Test void repeatedHistorySubmissionsUseDistinctReceiptsAndLeaveUnboundOutputUnlinked() {
        Fixture fixture = new Fixture(TerminalEmulationMode.SHADOW);
        fixture.initialize();
        fixture.auditor.beginCommandAttempt("ll");
        fixture.feed(SshAuditBootstrap.CMD_BEGIN + "ll" + SshAuditBootstrap.CMD_END
                + "file.txt\r\n" + SshCommandAuditor.AUDIT_TOKEN + "rc=0|" + PROMPT);
        fixture.feed("\r\n" + SshCommandAuditor.AUDIT_TOKEN + "rc=0|" + PROMPT);

        for (int submission = 0; submission < 2; submission++) {
            fixture.auditor.expectBashPrompt();
            fixture.feed("cd /\r\n" + SshAuditBootstrap.CMD_BEGIN + "cd /" + SshAuditBootstrap.CMD_END);
            fixture.feed(SshCommandAuditor.AUDIT_TOKEN + "rc=0|user@host:/$ ");
        }
        fixture.auditor.close();

        assertEquals(List.of("ll", "cd /", "cd /"), fixture.resultCommands);
        assertEquals(fixture.attemptIds, fixture.resultIds);
        assertEquals(3, fixture.resultIds.stream().distinct().count());
        assertTrue(fixture.recordedIds.stream().allMatch(id -> id == null || fixture.attemptIds.contains(id)));
        assertTrue(fixture.recordedIds.stream().anyMatch(id -> id == null));
    }

    @ParameterizedTest
    @EnumSource(value = TerminalEmulationMode.class, names = {"OFF", "SHADOW"})
    void initialPromptIsCleanAtEveryChunkBoundary(TerminalEmulationMode mode) {
        for (int split = 1; split < INITIAL.length(); split++) {
            Fixture fixture = new Fixture(mode);
            fixture.feed(INITIAL.substring(0, split));
            fixture.feed(INITIAL.substring(split));
            assertEquals("\u001b[2J\u001b[H" + PROMPT, fixture.display.toString(), "split=" + split);
            fixture.auditor.close();
        }
    }

    @ParameterizedTest
    @EnumSource(value = TerminalEmulationMode.class, names = {"OFF", "SHADOW"})
    void emptyLoginBannerDoesNotRecordHookInitialization(TerminalEmulationMode mode) throws Exception {
        Fixture fixture = new Fixture(mode);
        fixture.auditor.installAuditHijack(new ByteArrayOutputStream());
        fixture.feed("bash-5.2$ ");
        fixture.feed("LSPRB5.2LSPRE");
        fixture.feed("hook setup echo\r\n" + INITIAL);
        assertEquals("\u001b[2J\u001b[H" + PROMPT, fixture.display.toString());
        assertTrue(fixture.replies.stream().noneMatch(reply -> reply.contains("hook setup")
                || reply.contains("$BASH_VERSION") || reply.contains("INIT_DONE_9527")));
        fixture.auditor.close();
    }

    @ParameterizedTest
    @EnumSource(value = TerminalEmulationMode.class, names = {"OFF", "SHADOW"})
    void promptMetadataIsConsumedButLiteralOutputSurvivesEverySplit(TerminalEmulationMode mode) {
        String output = "literal rc=0| stays\r\n";
        String stream = SshAuditBootstrap.CMD_BEGIN + "echo marker" + SshAuditBootstrap.CMD_END
                + output + SshCommandAuditor.AUDIT_TOKEN + "rc=9|" + PROMPT;
        for (int split = 1; split < stream.length(); split++) {
            Fixture fixture = new Fixture(mode);
            fixture.initialize();
            fixture.auditor.beginCommandAttempt("echo marker");
            fixture.feed(stream.substring(0, split));
            fixture.feed(stream.substring(split));
            fixture.auditor.close();
            assertEquals(output + PROMPT, fixture.display.toString(), "split=" + split);
            assertEquals(1, fixture.results.size(), "split=" + split);
            assertEquals(AuditEventOutcome.FAILED, fixture.results.getFirst().outcome());
            assertEquals(output, fixture.results.getFirst().reply());
            assertTrue(fixture.replies.stream().noneMatch(reply -> reply.contains("rc=9|")));
            assertTrue(fixture.replies.stream().noneMatch(reply -> reply.contains(SshCommandAuditor.AUDIT_TOKEN)));
        }
    }

    @ParameterizedTest
    @EnumSource(value = TerminalEmulationMode.class, names = {"OFF", "SHADOW"})
    void partialExitCodeSurvivesSizeAndTimeFlushes(TerminalEmulationMode mode) throws Exception {
        Fixture fixture = new Fixture(mode);
        fixture.initialize();
        fixture.auditor.beginCommandAttempt("echo large");
        fixture.feed(SshAuditBootstrap.CMD_BEGIN + "echo large" + SshAuditBootstrap.CMD_END
                + "x".repeat(5000) + SshCommandAuditor.AUDIT_TOKEN + "rc=-");
        var lastFlush = SshCommandAuditor.class.getDeclaredField("lastFlushTime");
        lastFlush.setAccessible(true);
        lastFlush.setLong(fixture.auditor, 0);
        fixture.auditor.timeSliceTick();
        assertTrue(fixture.results.isEmpty());
        assertEquals("x".repeat(5000), fixture.display.toString());
        fixture.feed("1|" + PROMPT);
        fixture.auditor.close();
        assertEquals(AuditEventOutcome.FAILED, fixture.results.getFirst().outcome());
        assertTrue(fixture.replies.stream().noneMatch(reply -> reply.contains("rc=-")));
        assertEquals("x".repeat(5000) + PROMPT, fixture.display.toString());
    }

    @ParameterizedTest
    @EnumSource(value = TerminalEmulationMode.class, names = {"OFF", "SHADOW"})
    void incompleteMarkerIsNotStoredOnDisconnect(TerminalEmulationMode mode) {
        for (String tail : List.of(SshCommandAuditor.AUDIT_TOKEN + "rc=", "[AUDIT_EOF_95")) {
            Fixture fixture = new Fixture(mode);
            fixture.initialize();
            fixture.auditor.beginCommandAttempt("echo interrupted");
            fixture.feed("real output\r\n" + tail);
            fixture.auditor.close();
            assertTrue(fixture.replies.contains("real output\r\n"));
            assertTrue(fixture.replies.stream().noneMatch(reply -> reply.contains("[AUDIT_")));
            assertTrue(fixture.replies.stream().noneMatch(reply -> reply.contains("rc=")));
        }
    }

    private record Result(AuditEventOutcome outcome, String reply) { }

    private static class Fixture {
        final StringBuilder display = new StringBuilder();
        final List<String> replies = new ArrayList<>();
        final List<Result> results = new ArrayList<>();
        final List<String> resultCommands = new ArrayList<>();
        final List<AuditMetadata> resultMetadata = new ArrayList<>();
        final List<AuditContentType> contentTypes = new ArrayList<>();
        final List<Long> attemptIds = new ArrayList<>();
        final List<Long> resultIds = new ArrayList<>();
        final List<Long> recordedIds = new ArrayList<>();
        final SshCommandAuditor auditor;

        Fixture(TerminalEmulationMode mode) {
            AtomicLong ids = new AtomicLong(1000);
            ProtocolAuditSink sink = (ProtocolAuditSink) Proxy.newProxyInstance(
                    ProtocolAuditSink.class.getClassLoader(), new Class<?>[]{ProtocolAuditSink.class},
                    (proxy, method, args) -> {
                        AuditEventPhase phase = AuditEventPhase.RECORDED;
                        if (method.getName().startsWith("auditResult")) {
                            resultIds.add((Long) args[0]);
                            resultCommands.add((String) args[4]);
                            if (args.length > 8) resultMetadata.add((AuditMetadata) args[8]);
                            String reply = (String) args[6];
                            results.add(new Result((AuditEventOutcome) args[5], reply));
                            replies.add(reply);
                            phase = AuditEventPhase.RESULT;
                        } else if (method.getName().startsWith("auditAttempt")) {
                            phase = AuditEventPhase.ATTEMPT;
                        } else if (method.getName().startsWith("auditCommand")) {
                            if (method.getName().equals("auditCommandWithOffset"))
                                recordedIds.add(args.length >= 7 ? (Long) args[6] : null);
                            if (args[4] != null) replies.add((String) args[4]);
                            if (args.length > 7) contentTypes.add(((AuditMetadata) args[7]).contentType());
                        }
                        if (method.getReturnType() != AuditReceipt.class) return null;
                        long eventId = ids.incrementAndGet();
                        if (phase == AuditEventPhase.ATTEMPT) attemptIds.add(eventId);
                        return new AuditReceipt(eventId, "test", "test", phase);
                    });
            SessionRecorder recorder = (SessionRecorder) Proxy.newProxyInstance(
                    SessionRecorder.class.getClassLoader(), new Class<?>[]{SessionRecorder.class},
                    (proxy, method, args) -> {
                        if (method.getReturnType() == long.class) return 0L;
                        if (method.getReturnType() == boolean.class) return true;
                        return null;
                    });
            auditor = new SshCommandAuditor("marker-test", 1L, sink, recorder,
                    (id, protocol, command) -> CommandRuleDecision.allow());
            auditor.enableTerminalEmulation(mode, new ByteArrayOutputStream(), 80, 24);
        }

        void feed(String chunk) { auditor.handleChunk(chunk, display::append); }

        void initialize() {
            feed(INITIAL);
            display.setLength(0);
            replies.clear();
        }
    }
}
