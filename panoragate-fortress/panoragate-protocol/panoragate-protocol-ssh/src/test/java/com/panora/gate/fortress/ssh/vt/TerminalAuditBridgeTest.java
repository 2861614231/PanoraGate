package com.panora.gate.fortress.ssh.vt;

import org.junit.jupiter.api.Test;
import com.panora.gate.fortress.spi.AuditContentType;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class TerminalAuditBridgeTest {
    @Test void submittingWithCursorInAnEarlierWrappedRowDoesNotLeakInputIntoOutput() {
        AtomicReference<TerminalAuditBridge.Completion> completion = new AtomicReference<>();
        TerminalAuditBridge bridge = new TerminalAuditBridge(new VtEmulator(12, 6,
                new ChannelTerminalOutput(new ByteArrayOutputStream(), false)), completion::set);
        bridge.output("$ "); bridge.input('e'); bridge.output("echo abcdefghijklmnop");
        bridge.input((char) 27); bridge.output("\033[1A\033[4G");
        assertEquals("echo abcdefghijklmnop", bridge.commandLine(false));
        bridge.submit("echo abcdefghijklmnop"); bridge.input('\r');
        bridge.output("\033[1B\033[12G\r\nDONE\r\n$ "); bridge.close();
        assertEquals("DONE\n", completion.get().screenEvidence());
    }

    @Test void boundedOutputIsExplicitlyMarkedAsTruncated() {
        AtomicReference<TerminalAuditBridge.Completion> completion = new AtomicReference<>();
        TerminalAuditBridge bridge = new TerminalAuditBridge(new VtEmulator(80, 6,
                new ChannelTerminalOutput(new ByteArrayOutputStream(), false)), completion::set);
        bridge.output("$ "); bridge.input('s'); bridge.output("seq 1 10000");
        bridge.submit("seq 1 10000"); bridge.input('\r');
        bridge.output("\r\n" + "x".repeat(70).concat("\r\n").repeat(500) + "$ ");
        bridge.close();
        assertTrue(completion.get().truncated());
        assertTrue(completion.get().outputs().stream().mapToInt(p -> p.text().length()).sum() <= 32768);
    }

    @Test void repeatedCompletionRelocatesAfterCandidateListsAndScroll() {
        TerminalAuditBridge bridge = new TerminalAuditBridge(new VtEmulator(48, 4,
                new ChannelTerminalOutput(new ByteArrayOutputStream(), false)), ignored -> { });
        bridge.output("$ ");
        bridge.input('c');
        bridge.output("cat /tmp/a");
        bridge.input('\t');
        bridge.output("\r\nalpha/  alps/\r\n$ cat /tmp/al");
        assertEquals("cat /tmp/al", bridge.commandLine(false));
        bridge.input('p');
        bridge.output("pha/");
        bridge.input('\t');
        bridge.output("\r\na.txt  b.txt\r\n$ cat /tmp/alpha/");
        bridge.input('a');
        bridge.output("a");
        bridge.input('\t');
        bridge.output(".txt");
        assertEquals("cat /tmp/alpha/a.txt", bridge.commandLine(false));
        bridge.input((char) 27);
        bridge.output("\033[5D");
        assertEquals("cat /tmp/alpha/a.txt", bridge.commandLine(false));
    }

    @Test void completionWithoutRedisplayedPromptCannotReuseStaleInput() {
        TerminalAuditBridge bridge = new TerminalAuditBridge(new VtEmulator(40, 6,
                new ChannelTerminalOutput(new ByteArrayOutputStream(), false)), ignored -> { });
        bridge.output("$ ");
        bridge.input('c'); bridge.output("cat a");
        bridge.input('\t'); bridge.output("\r\nalpha  alps\r\nDisplay all possibilities? ");
        assertNull(bridge.commandLine(false));
    }

    @Test void outputIsIndependentOfChunkingAndDoesNotDropTextMatchingCommand() {
        AtomicReference<TerminalAuditBridge.Completion> completion = new AtomicReference<>();
        TerminalAuditBridge bridge = new TerminalAuditBridge(new VtEmulator(40, 6,
                new ChannelTerminalOutput(new ByteArrayOutputStream(), false)), completion::set);
        bridge.output("$ ");
        bridge.input('e'); bridge.output("echo same");
        bridge.submit("echo same"); bridge.input('\r');
        bridge.output("\r\necho same\r\nhel");
        bridge.output("lo\r\n$ ");
        bridge.close();
        assertEquals("echo same\nhello\n", completion.get().screenEvidence());
        assertTrue(completion.get().outputs().stream().anyMatch(p -> p.type() == AuditContentType.INPUT_ECHO));
        assertTrue(completion.get().outputs().stream().anyMatch(p -> p.type() == AuditContentType.PROMPT));
    }

    @Test void scrollbackDoesNotAttributeEarlierScreenLinesToTheCurrentCommand() {
        String homePrompt = "[user@lab ~]$ ", rootPrompt = "[user@lab /]$ ";
        String listing = "total 12\r\n.bashrc\r\n.cache/\r\nnotes.txt\r\n";
        for (boolean splitOutput : List.of(false, true)) {
            AtomicLong clock = new AtomicLong(1_000_000_000L);
            var completed = new ArrayList<TerminalAuditBridge.Completion>();
            var vt = new VtEmulator(80, 4, new ChannelTerminalOutput(new ByteArrayOutputStream(), false));
            var bridge = new TerminalAuditBridge(vt, completed::add, clock::get);
            Consumer<String> output = text -> {
                if (splitOutput) text.chars().forEach(ch -> bridge.output(Character.toString(ch)));
                else bridge.output(text);
            };
            output.accept("Welcome to the test host\r\nUpdates available\r\nLast login: test\r\n" + homePrompt);

            submitWithEcho(bridge, output, "ll");
            output.accept("\r\n" + listing + homePrompt);
            clock.addAndGet(200_000_000L);
            bridge.tick();

            submitWithEcho(bridge, output, "cd ..");
            output.accept("\r\n" + rootPrompt);
            clock.addAndGet(200_000_000L);
            bridge.tick();

            submitWithEcho(bridge, output, "ll");
            output.accept("\r\n" + listing + rootPrompt);
            bridge.close();

            String expectedListing = listing.replace("\r", "");
            String mode = splitOutput ? "split output" : "coalesced output";
            assertEquals(List.of("ll", "cd ..", "ll"), completed.stream().map(TerminalAuditBridge.Completion::command).toList(), mode);
            assertAll(mode,
                    () -> assertEquals(expectedListing, completed.get(0).screenEvidence(), "login banner is not command output"),
                    () -> assertEquals("", completed.get(1).screenEvidence(), "directory change must not inherit the listing"),
                    () -> assertEquals(expectedListing, completed.get(2).screenEvidence(), "identical new output is still retained"));
        }
    }

    private static void submitWithEcho(TerminalAuditBridge bridge, Consumer<String> output, String command) {
        bridge.input(command.charAt(0));
        output.accept(command);
        assertEquals(command, bridge.commandLine(false));
        bridge.submit(command);
        bridge.input('\r');
    }

    @Test void candidateListsAreNotExecutionOutput() {
        AtomicReference<TerminalAuditBridge.Completion> completion = new AtomicReference<>();
        TerminalAuditBridge bridge = new TerminalAuditBridge(new VtEmulator(40, 6,
                new ChannelTerminalOutput(new ByteArrayOutputStream(), false)), completion::set);
        bridge.output("$ "); bridge.input('c'); bridge.output("cat a");
        bridge.input('\t'); bridge.output("\r\nalpha alps\r\n$ cat alpha");
        assertEquals("cat alpha", bridge.commandLine(false));
        bridge.submit("cat alpha"); bridge.input('\r');
        bridge.output("\r\nFILE_CONTENT\r\n$ "); bridge.close();
        assertEquals("FILE_CONTENT\n", completion.get().screenEvidence());
    }

    @Test void outputThatScrollsWithinOneChunkRemainsInEvidence() {
        AtomicReference<TerminalAuditBridge.Completion> completion = new AtomicReference<>();
        VtEmulator vt = new VtEmulator(40, 6, new ChannelTerminalOutput(new ByteArrayOutputStream(), false));
        TerminalAuditBridge bridge = new TerminalAuditBridge(vt, completion::set);
        bridge.output("$ ");
        bridge.input('s');
        bridge.output("seq 1 20");
        bridge.submit("seq 1 20");
        bridge.input('\r');
        StringBuilder output = new StringBuilder("\r\nFIRST_OUTPUT\r\n");
        for (int i = 1; i <= 20; i++) output.append(i).append("\r\n");
        bridge.output(output + "$ ");
        bridge.close();
        assertTrue(completion.get().screenEvidence().contains("FIRST_OUTPUT"));
        assertTrue(completion.get().screenEvidence().contains("20"));
    }

    @Test void derivesCommandFromEchoAndKeepsExitUnknown() {
        VtEmulator vt = new VtEmulator(40, 6, new ChannelTerminalOutput(new ByteArrayOutputStream(), false));
        AtomicReference<TerminalAuditBridge.Completion> completion = new AtomicReference<>();
        TerminalAuditBridge bridge = new TerminalAuditBridge(vt, completion::set);
        bridge.output("operator$ ");
        bridge.input('l'); bridge.input('s');
        bridge.output("ls");
        assertEquals("ls", bridge.commandLine(false));
        bridge.submit("ls");
        bridge.input('\r');
        bridge.output("\r\nfile.txt\r\noperator$ ");
        bridge.tick();
        bridge.close();
        assertNotNull(completion.get());
        assertEquals("ls", completion.get().command());
        assertTrue(completion.get().executionConfirmed());
        assertNull(completion.get().exitCode());
    }

    @Test void nonEchoedInputIsNeverReturnedAsPlaintext() {
        VtEmulator vt = new VtEmulator(40, 6, new ChannelTerminalOutput(new ByteArrayOutputStream(), false));
        TerminalAuditBridge bridge = new TerminalAuditBridge(vt, ignored -> { });
        bridge.output("$ ");
        bridge.input('r');
        bridge.output("read -s p");
        bridge.submit("read -s p");
        bridge.input('\r');
        bridge.output("\r\nPassword: ");
        bridge.input('s'); bridge.input('e'); bridge.input('c'); bridge.input('r'); bridge.input('e'); bridge.input('t');
        assertEquals(TerminalAuditBridge.HIDDEN_INPUT, bridge.commandLine(false));
    }

    @Test void delayedEchoAndInvalidatedAnchorsAreUnconfirmed() {
        VtEmulator vt = new VtEmulator(40, 6, new ChannelTerminalOutput(new ByteArrayOutputStream(), false));
        TerminalAuditBridge bridge = new TerminalAuditBridge(vt, ignored -> { });
        bridge.output("$ ");
        bridge.input('x');
        assertNull(bridge.commandLine(false));
        bridge.output("x");
        assertEquals("x", bridge.commandLine(false));
        bridge.resize(80, 12);
        assertNull(bridge.commandLine(false));
    }

    @Test void secretPromptWithoutRunningCommandDoesNotBypassRules() {
        VtEmulator vt = new VtEmulator(40, 6, new ChannelTerminalOutput(new ByteArrayOutputStream(), false));
        TerminalAuditBridge bridge = new TerminalAuditBridge(vt, ignored -> { });
        bridge.output("Password: ");
        bridge.input('s');
        assertNull(bridge.commandLine(false));
    }

    @Test void confirmedInteractiveScreenRemainsUsableAfterLaunchTimeout() {
        AtomicLong clock = new AtomicLong(1_000_000_000L);
        VtEmulator vt = new VtEmulator(40, 6, new ChannelTerminalOutput(new ByteArrayOutputStream(), false));
        TerminalAuditBridge bridge = new TerminalAuditBridge(vt, ignored -> { }, clock::get);
        bridge.output("$ ");
        bridge.input('v');
        bridge.output("vim");
        bridge.submit("vim");
        bridge.authorizeInteractiveLaunch();
        bridge.input('\r');
        bridge.output("\033[?1049h\033[2J");
        clock.addAndGet(60_000_000_000L);
        assertTrue(bridge.interactive());
        bridge.output("\033[?1049l");
        assertFalse(bridge.interactive());
    }

    @Test void changedShellPromptEndsPreviousCommandBeforeTheNextKeystroke() {
        for (String nextPrompt : new String[]{"[root@host /]# ", "nobody@host:/$ ", "bash-5.2# "}) {
            AtomicReference<TerminalAuditBridge.Completion> completed = new AtomicReference<>();
            var vt = new VtEmulator(80, 24, new ChannelTerminalOutput(new ByteArrayOutputStream(), false));
            var bridge = new TerminalAuditBridge(vt, completed::set, () -> 1_000_000_000L);
            bridge.output("[root@host ~]# ");
            bridge.input('c');
            bridge.output("cd /");
            assertEquals("cd /", bridge.commandLine(false));
            bridge.submit("cd /");
            bridge.input('\r');
            bridge.output("\r\n" + nextPrompt);

            bridge.input('l');
            bridge.output("ls");
            assertEquals("ls", bridge.commandLine(false));
            assertNotNull(completed.get());
            assertEquals("cd /", completed.get().command());
            assertEquals("prompt return", completed.get().reason());
            assertTrue(completed.get().outputs().stream().anyMatch(part -> part.type() == AuditContentType.PROMPT));
        }
    }

    @Test void unknownPromptDoesNotBecomeAContinuationOrAcceptACommand() {
        AtomicReference<TerminalAuditBridge.Completion> completed = new AtomicReference<>();
        var vt = new VtEmulator(80, 24, new ChannelTerminalOutput(new ByteArrayOutputStream(), false));
        var bridge = new TerminalAuditBridge(vt, completed::set);
        bridge.output("[user@host ~]$ ");
        bridge.input('c');
        bridge.output("client");
        bridge.submit("client");
        bridge.input('\r');
        bridge.output("\r\n[user@host /]$ status message\r\ncustom> ");

        bridge.input('l');
        bridge.output("ls");
        assertNull(bridge.commandLine(false));
        assertNull(completed.get());
        bridge.close();
        assertEquals("client", completed.get().command());
    }

    @Test void screenWrapAndContinuationAreDerivedFromEcho() {
        VtEmulator vt = new VtEmulator(12, 6, new ChannelTerminalOutput(new ByteArrayOutputStream(), false));
        TerminalAuditBridge bridge = new TerminalAuditBridge(vt, ignored -> { });
        bridge.output("$ ");
        bridge.input('e');
        bridge.output("echo abcdefghijk");
        assertEquals("echo abcdefghijk", bridge.commandLine(false));
        bridge.submit("echo abcdefghijk");
        bridge.input('\r');
        bridge.output("\r\n> ");
        bridge.input('x');
        bridge.output("xyz");
        assertEquals("echo abcdefghijk\nxyz", bridge.commandLine(false));
    }

    @Test void interruptAndHereDocHaveDistinctCompletionEvidence() {
        AtomicLong clock = new AtomicLong(1_000_000_000L);
        AtomicReference<TerminalAuditBridge.Completion> completion = new AtomicReference<>();
        VtEmulator vt = new VtEmulator(80, 12, new ChannelTerminalOutput(new ByteArrayOutputStream(), false));
        TerminalAuditBridge bridge = new TerminalAuditBridge(vt, completion::set, clock::get);
        bridge.output("$ ");
        bridge.input('c');
        bridge.output("cat <<EOF");
        bridge.submit("cat <<EOF");
        bridge.input('\r');
        bridge.output("\r\n> ");
        bridge.input('a');
        bridge.output("abc");
        assertEquals("cat <<EOF\nabc", bridge.commandLine(false));
        bridge.submit("cat <<EOF\nabc");
        bridge.input('\r');
        bridge.output("\r\n> ");
        bridge.input((char) 3);
        bridge.output("^C\r\n$ ");
        clock.addAndGet(200_000_000L);
        bridge.tick();
        assertNotNull(completion.get());
        assertEquals("interrupt", completion.get().reason());
        assertNull(completion.get().exitCode());
    }

    @Test void alternateScreenRequiresAuthorizedLaunch() {
        VtEmulator vt = new VtEmulator(40, 6, new ChannelTerminalOutput(new ByteArrayOutputStream(), false));
        TerminalAuditBridge bridge = new TerminalAuditBridge(vt, ignored -> { });
        bridge.output("$ ");
        bridge.input('v'); bridge.input('i'); bridge.input('m');
        bridge.output("vim");
        bridge.submit("vim");
        bridge.authorizeInteractiveLaunch();
        bridge.output("\033[?1049h\033[2J");
        assertTrue(bridge.interactive());
        bridge.output("\033[?1049l");
        assertFalse(bridge.interactive());
    }

    @Test void shadowObservesDelayedEchoAfterEnterWithoutBlockingInput() {
        AtomicLong clock = new AtomicLong(1_000_000_000L);
        AtomicReference<String> observed = new AtomicReference<>();
        VtEmulator vt = new VtEmulator(40, 6, new ChannelTerminalOutput(new ByteArrayOutputStream(), false));
        TerminalAuditBridge bridge = new TerminalAuditBridge(vt, ignored -> { }, clock::get);
        bridge.output("$ ");
        bridge.input('l');
        bridge.observeSubmission(observed::set);
        bridge.input('\r');
        clock.addAndGet(200_000_000L);
        bridge.tick();
        assertNull(observed.get());
        bridge.output("ls\r\nfile.txt\r\n$ ");
        clock.addAndGet(200_000_000L);
        bridge.tick();
        assertEquals("ls", observed.get());
    }

    @Test void interactiveEvidenceKeepsLastScreenRatherThanRedrawFragments() {
        AtomicLong clock = new AtomicLong(1_000_000_000L);
        AtomicReference<TerminalAuditBridge.Completion> completed = new AtomicReference<>();
        VtEmulator vt = new VtEmulator(40, 6, new ChannelTerminalOutput(new ByteArrayOutputStream(), false));
        TerminalAuditBridge bridge = new TerminalAuditBridge(vt, completed::set, clock::get);
        bridge.output("$ ");
        bridge.input('t');
        bridge.output("top");
        bridge.submit("top");
        bridge.authorizeInteractiveLaunch();
        bridge.input('\r');
        bridge.output("\033[?1049h\033[HCPU 1%");
        bridge.output("\033[HCPU 2%");
        bridge.output("\033[?1049l\r\n$ ");
        clock.addAndGet(200_000_000L);
        bridge.tick();
        assertNotNull(completed.get());
        assertTrue(completed.get().screenEvidence().contains("CPU 2%"));
        assertFalse(completed.get().screenEvidence().contains("CPU 1%"));
    }
}
