package com.panora.gate.fortress.ssh.vt;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TerminalInputControllerTest {
    @Test
    void policyReceivesCompletedCommandBeforeEnterCanReachTarget() throws Exception {
        ByteArrayOutputStream target = new ByteArrayOutputStream();
        TerminalAuditBridge bridge = new TerminalAuditBridge(new VtEmulator(80, 6,
                new ChannelTerminalOutput(target, false)), ignored -> { });
        bridge.output("$ "); bridge.input('c'); bridge.output("cat BLOCK_");
        bridge.input('\t'); bridge.output("TOKEN.txt");
        AtomicReference<String> checked = new AtomicReference<>();
        TerminalInputController input = new TerminalInputController(target, bridge, line -> {
            checked.set(line);
            return line != null && !line.contains("BLOCK_TOKEN");
        });
        input.accept("\rfollow-up\r".getBytes(StandardCharsets.UTF_8));
        assertEquals("cat BLOCK_TOKEN.txt", checked.get());
        assertFalse(containsByte(target.toByteArray(), '\r'));
        assertEquals("\u0003", target.toString(StandardCharsets.UTF_8));
    }

    @Test
    void multilineBracketedPasteIsBlockedBeforeEnterReachesTarget() throws Exception {
        ByteArrayOutputStream target = new ByteArrayOutputStream();
        VtEmulator vt = new VtEmulator(40, 6, new ChannelTerminalOutput(target, false));
        TerminalAuditBridge bridge = new TerminalAuditBridge(vt, ignored -> { });
        AtomicReference<String> submitted = new AtomicReference<>("unset");
        TerminalInputController input = new TerminalInputController(target, bridge, line -> {
            submitted.set(line);
            return line != null;
        });

        vt.append("$ \033[?2004h");
        input.accept("\033[200~one\rtwo\033[201~\r".getBytes(StandardCharsets.UTF_8));

        assertNull(submitted.get());
        assertTrue(containsByte(target.toByteArray(), 3));
        assertFalse(containsByte(target.toByteArray(), '\r', 2),
                "the final enter must not be forwarded after an ambiguous paste");
    }

    @Test
    void unsupportedBracketedPasteIsConsumedUntilItsEndMarker() throws Exception {
        ByteArrayOutputStream target = new ByteArrayOutputStream();
        VtEmulator vt = new VtEmulator(40, 6, new ChannelTerminalOutput(target, false));
        TerminalAuditBridge bridge = new TerminalAuditBridge(vt, ignored -> { });
        AtomicReference<String> submitted = new AtomicReference<>("unset");
        TerminalInputController input = new TerminalInputController(target, bridge, line -> {
            submitted.set(line);
            return line != null;
        });

        input.accept("\033[200~unsafe\r\033[201~\r".getBytes(StandardCharsets.UTF_8));

        assertNull(submitted.get());
        String forwarded = target.toString(StandardCharsets.UTF_8);
        assertFalse(forwarded.contains("unsafe"));
        assertTrue(containsByte(target.toByteArray(), 3));
    }

    @Test
    void rejectedSubmissionDropsRestOfSameFrame() throws Exception {
        ByteArrayOutputStream target = new ByteArrayOutputStream();
        TerminalAuditBridge bridge = new TerminalAuditBridge(new VtEmulator(40, 6,
                new ChannelTerminalOutput(target, false)), ignored -> { });
        TerminalInputController input = new TerminalInputController(target, bridge, line -> false);
        input.accept("\rfollow-up\r".getBytes(StandardCharsets.UTF_8));
        assertEquals("\u0003", target.toString(StandardCharsets.UTF_8));
    }

    @Test
    void freezeRaisedDuringSubmissionStopsRestOfSameFrame() throws Exception {
        ByteArrayOutputStream target = new ByteArrayOutputStream();
        TerminalAuditBridge bridge = new TerminalAuditBridge(new VtEmulator(40, 6,
                new ChannelTerminalOutput(target, false)), ignored -> { });
        AtomicBoolean frozen = new AtomicBoolean();
        TerminalInputController input = new TerminalInputController(target, bridge, line -> {
            frozen.set(true);
            return false;
        }, frozen::get);
        input.accept("\rnext-command\r".getBytes(StandardCharsets.UTF_8));
        assertFalse(target.toString(StandardCharsets.UTF_8).contains("next-command"));
        input.accept("still-frozen".getBytes(StandardCharsets.UTF_8));
        assertFalse(target.toString(StandardCharsets.UTF_8).contains("still-frozen"));
    }

    @Test
    void newlineInsideEscapeSequenceCannotBypassSubmission() throws Exception {
        ByteArrayOutputStream target = new ByteArrayOutputStream();
        TerminalAuditBridge bridge = new TerminalAuditBridge(new VtEmulator(40, 6,
                new ChannelTerminalOutput(target, false)), ignored -> { });
        AtomicReference<String> submitted = new AtomicReference<>("unset");
        TerminalInputController input = new TerminalInputController(target, bridge, line -> {
            submitted.set(line);
            return line != null;
        });
        input.accept("\033\r".getBytes(StandardCharsets.UTF_8));
        assertNull(submitted.get());
        assertFalse(containsByte(target.toByteArray(), '\r'));
    }

    @Test
    void operateAndGetNextUsesTheSubmissionPolicy() throws Exception {
        ByteArrayOutputStream target = new ByteArrayOutputStream();
        TerminalAuditBridge bridge = new TerminalAuditBridge(new VtEmulator(40, 6,
                new ChannelTerminalOutput(target, false)), ignored -> { });
        TerminalInputController input = new TerminalInputController(target, bridge, line -> false);
        input.accept(new byte[]{15});
        assertFalse(containsByte(target.toByteArray(), 15));
        assertTrue(containsByte(target.toByteArray(), 3));
    }

    @Test
    void approvalReplayRejectsMultilineBeforeWritingAnyBytes() {
        ByteArrayOutputStream target = new ByteArrayOutputStream();
        TerminalAuditBridge bridge = new TerminalAuditBridge(new VtEmulator(40, 6,
                new ChannelTerminalOutput(target, false)), ignored -> { });
        TerminalInputController input = new TerminalInputController(target, bridge, line -> true);
        assertThrows(java.io.IOException.class,
                () -> input.replayApproved("first\nsecond", line -> { }));
        assertEquals(0, target.size());
    }

    @Test
    void approvalReplayPersistsBeforeSendingEnter() throws Exception {
        AtomicReference<TerminalAuditBridge> bridgeReference = new AtomicReference<>();
        ByteArrayOutputStream target = new ByteArrayOutputStream() {
            @Override public synchronized void write(byte[] bytes, int offset, int count) {
                super.write(bytes, offset, count);
                bridgeReference.get().output(new String(bytes, offset, count, StandardCharsets.UTF_8));
            }
        };
        TerminalAuditBridge bridge = new TerminalAuditBridge(new VtEmulator(40, 6,
                new ChannelTerminalOutput(target, false)), ignored -> { });
        bridgeReference.set(bridge);
        bridge.output("$ ");
        bridge.input('x');
        bridge.resetInput();
        AtomicBoolean persisted = new AtomicBoolean();
        TerminalInputController input = new TerminalInputController(target, bridge, line -> true);
        input.replayApproved("echo approved", line -> {
            assertFalse(containsByte(target.toByteArray(), '\r'));
            assertEquals("echo approved", line);
            persisted.set(true);
        });
        assertTrue(persisted.get());
        assertTrue(containsByte(target.toByteArray(), '\r'));
    }

    private static boolean containsByte(byte[] data, int value) {
        for (byte b : data) if ((b & 255) == value) return true;
        return false;
    }

    private static boolean containsByte(byte[] data, int value, int occurrence) {
        int seen = 0;
        for (byte b : data) {
            if ((b & 255) == value && ++seen >= occurrence) return true;
        }
        return false;
    }
}
