package com.panora.gate.fortress.ssh;

import com.panora.gate.fortress.spi.*;
import com.panora.gate.fortress.ssh.vt.TerminalEmulationMode;
import java.io.*;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.server.*;
import org.apache.sshd.server.channel.ChannelSession;
import org.apache.sshd.server.command.Command;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real local SSH transport, isolated host keys and a synthetic echo shell. No external target or OS shell. */
class SshTerminalIntegrationTest {
    Path directory;
    SshServer server;
    String fingerprint;
    AtomicInteger passwordAuthentications=new AtomicInteger();
    List<String> executed=new CopyOnWriteArrayList<>(), attempts=new CopyOnWriteArrayList<>(), phases=new CopyOnWriteArrayList<>(), recordings=new CopyOnWriteArrayList<>();
    List<String> checked=new CopyOnWriteArrayList<>();
    List<String> results=new CopyOnWriteArrayList<>();
    StringBuffer display=new StringBuffer();
    AtomicReference<String> ended=new AtomicReference<>();
    AtomicBoolean failAudit=new AtomicBoolean();
    SessionRecorder recorder;
    ProtocolAuditSink sink;
    SshTerminal terminal;
    @BeforeEach void setup() throws Exception {
        java.nio.file.Files.createDirectories(Path.of("target","test-work"));
        directory=java.nio.file.Files.createTempDirectory(Path.of("target","test-work"),"ssh-");
        server=SshServer.setUpDefaultServer(); server.setHost("127.0.0.1"); server.setPort(0);
        var keys=new SimpleGeneratorHostKeyProvider(directory.resolve("synthetic-host-key")); keys.setAlgorithm("RSA"); keys.setKeySize(2048);
        server.setKeyPairProvider(keys); fingerprint=KeyUtils.getFingerPrint(keys.loadKeys(null).iterator().next().getPublic());
        server.setPasswordAuthenticator((username,password,session)->{passwordAuthentications.incrementAndGet();return "synthetic".equals(username) && "test-only-password".equals(password);});
        server.setShellFactory(channel->new EchoShell()); server.start();
        recorder=mock(SessionRecorder.class);
        doAnswer(call->{recordings.add(call.getArgument(1));return null;}).when(recorder).recordOutput(anyString(),anyString());
        AtomicLong ids=new AtomicLong();
        sink=(ProtocolAuditSink)Proxy.newProxyInstance(ProtocolAuditSink.class.getClassLoader(),new Class<?>[]{ProtocolAuditSink.class},(proxy,method,args)->{
            if(method.getName().startsWith("auditAttempt")) {
                if(failAudit.get()) throw new AuditPersistenceException("synthetic audit failure");
                attempts.add((String)args[3]); phases.add("ATTEMPT");
            }
            if(method.getName().startsWith("auditResult")) {phases.add("RESULT");results.add(args[4]+":"+args[5]);}
            return method.getReturnType()==AuditReceipt.class?new AuditReceipt(ids.incrementAndGet(),"synthetic","test",AuditEventPhase.RECORDED):null;
        });
    }
    void connect() throws Exception {
        terminal=SshTerminal.open("127.0.0.1",server.getPort(),"synthetic","test-only-password","synthetic-session",2L,sink,recorder,
                (user,protocol,command)->{
                    checked.add(command);
                    return "BLOCK_TOKEN".equals(command)?CommandRuleDecision.deny("synthetic deny","test"):CommandRuleDecision.allow();
                },display::append,ended::set,80,24,TerminalEmulationMode.AUTHORITATIVE);
        terminal.start(); await(()->display.toString().contains("operator$ "));
    }
    @AfterEach void cleanup() throws Exception { if(terminal!=null)terminal.close(); if(server!=null)server.stop(true); }
    @Test void transportAuditsBeforeExecutionDeniesCommandsAndRecordsUnicode() throws Exception {
        connect(); terminal.input("echo 中文\r");
        await(()->executed.size()==1); assertEquals("echo 中文",executed.getFirst()); assertEquals(executed,attempts);
        await(()->display.toString().contains("ok:echo 中文"));
        terminal.tick(); terminal.input("BLOCK_TOKEN\r");
        await(()->display.toString().contains("命令已拦截"));
        assertEquals(1,executed.size()); assertEquals(1,attempts.size());
        assertTrue(String.join("",recordings).contains("ok:echo 中文"));
        terminal.resize(100,40); verify(recorder).recordResize("synthetic-session",100,40);
        terminal.close(); assertTrue(phases.contains("RESULT"));
    }
    @Test void hostKeyIsIgnoredBeforePasswordAuthentication() throws Exception {
        connect();
        assertTrue(passwordAuthentications.get()>0); assertTrue(executed.isEmpty());
    }

    @Test void changedPromptKeepsExactPolicyMatchingAndAuditSeparate() throws Exception {
        connect();
        terminal.input("cd /\r");
        await(()->display.toString().contains("[operator@host /]$ "));
        terminal.input("BLOCK_TOKEN\r");
        await(()->display.toString().contains("命令已拦截"));
        await(()->display.toString().contains("^C\r\n[operator@host /]$ "));
        terminal.input("pwd\r");
        await(()->executed.size()==2);
        assertEquals(List.of("cd /","BLOCK_TOKEN","pwd"),checked);
        assertEquals(List.of("cd /","pwd"),executed);
        assertEquals(executed,attempts);
    }
    @Test void failedAttemptPersistenceDoesNotReleaseExecutionDelimiter() throws Exception {
        connect(); failAudit.set(true);
        assertThrows(AuditPersistenceException.class,()->terminal.input("echo unsafe\r"));
        assertTrue(executed.isEmpty()); terminal.close(); assertTrue(executed.isEmpty());
    }
    @Test void defaultShadowUsesBashBoundariesAndChecksKnownLinesBeforeExecution() throws Exception {
        server.setShellFactory(channel->new EchoShell(true));
        List<String> reported=new CopyOnWriteArrayList<>();
        terminal=SshTerminal.open("127.0.0.1",server.getPort(),"synthetic","test-only-password","synthetic-session",2L,sink,recorder,
                new CommandRuleChecker() {
                    @Override public CommandRuleDecision check(Long user,String protocol,String command) {
                        checked.add(command);
                        return switch(command) {
                            case "BLOCK_TOKEN" -> CommandRuleDecision.deny("not allowed", "test-whitelist");
                            case "PENDING_TOKEN", "vim test.txt" -> CommandRuleDecision.approvalRequired("approval pending", "test-approval", "{}");
                            default -> CommandRuleDecision.allow();
                        };
                    }
                    @Override public CommandRuleDecision checkExec(Long user,String protocol,String command) {
                        reported.add(command);
                        return CommandRuleDecision.allow();
                    }
                    @Override public CommandRuleDecision checkUnconfirmed(Long user,String protocol) {
                        return CommandRuleDecision.deny("configured command rules", "test-whitelist");
                    }
                },display::append,ended::set,80,24);
        terminal.start(); await(()->display.toString().contains("operator@host:~$ "));
        terminal.input("cd long-directory\r");
        await(()->results.contains("cd long-directory:SUCCEEDED"));
        terminal.input("BLOCK_TOKEN\r");
        terminal.input("PENDING_TOKEN\r");
        terminal.input("vim test.txt\r");
        terminal.input("cd us\t\r");
        await(()->display.toString().contains("命令已拦截：configured command rules"));
        terminal.input("echo 中文\r");
        await(()->results.contains("echo 中文:SUCCEEDED"));
        terminal.input("false\r");
        await(()->results.contains("false:FAILED"));
        terminal.input("test-interaction\r");
        await(()->display.toString().contains("waiting for input: "));
        terminal.input("synthetic-interaction-response\r");
        await(()->display.toString().contains("命令已拦截：configured command rules"));
        assertFalse(display.toString().contains("synthetic-interaction-response"));
        terminal.input(new byte[]{3});
        await(()->results.contains("test-interaction:FAILED"));
        assertEquals(List.of("cd long-directory","BLOCK_TOKEN","PENDING_TOKEN","vim test.txt","echo 中文","false","test-interaction"),checked);
        assertEquals(List.of("cd long-directory","echo 中文","false","test-interaction"),executed);
        assertEquals(executed,attempts);
        assertEquals(executed,reported);
        assertFalse(String.join("",recordings).contains(SshAuditBootstrap.CMD_BEGIN));
        assertFalse(String.join("",recordings).contains(SshCommandAuditor.AUDIT_TOKEN));
    }

    @Test void shadowForwardsCompletionHistoryAndInteractiveInputWithoutCommandRules() throws Exception {
        server.setShellFactory(channel->new EchoShell(true));
        terminal=SshTerminal.open("127.0.0.1",server.getPort(),"synthetic","test-only-password","synthetic-session",2L,sink,recorder,
                new CommandRuleChecker() {
                    @Override public CommandRuleDecision check(Long user,String protocol,String command) {
                        checked.add(command);
                        return CommandRuleDecision.allow();
                    }
                    @Override public CommandRuleDecision checkUnconfirmed(Long user,String protocol) {
                        return CommandRuleDecision.allow();
                    }
                    @Override public CommandRuleDecision checkExec(Long user,String protocol,String command) {
                        return CommandRuleDecision.allow();
                    }
                },display::append,ended::set,80,24);
        terminal.start(); await(()->display.toString().contains("operator@host:~$ "));
        terminal.input("cd us\t\r");
        await(()->results.contains("cd usr/:SUCCEEDED"));
        terminal.input("\033[A\r");
        await(()->Collections.frequency(results,"cd usr/:SUCCEEDED")==2);
        terminal.input("test-interaction\r");
        await(()->display.toString().contains("waiting for input: "));
        terminal.input("synthetic-hidden-response\r");
        await(()->results.contains("test-interaction:SUCCEEDED"));
        assertEquals(List.of("test-interaction"),checked);
        assertEquals(List.of("cd usr/","cd usr/","test-interaction"),attempts);
        assertTrue(display.toString().contains("interaction accepted"));
        assertFalse(String.join("",recordings).contains("synthetic-hidden-response"));
        assertFalse(display.toString().contains("命令已拦截"));
    }
    @Test void failedRecordingStopsReaderBeforeDeliveringUnrecordedOutput() throws Exception {
        doThrow(new AuditPersistenceException("synthetic recording failure")).when(recorder).recordOutput(anyString(),anyString());
        terminal=SshTerminal.open("127.0.0.1",server.getPort(),"synthetic","test-only-password","synthetic-session",2L,sink,recorder,
                (u,p,c)->CommandRuleDecision.allow(),display::append,ended::set,80,24,TerminalEmulationMode.AUTHORITATIVE);
        terminal.start(); await(()->ended.get()!=null); assertEquals("AUDIT_FAILED",ended.get()); assertEquals("",display.toString());
    }
    static void await(BooleanSupplier condition) throws Exception {
        long deadline=System.nanoTime()+5_000_000_000L;
        while(!condition.getAsBoolean() && System.nanoTime()<deadline) Thread.sleep(10);
        assertTrue(condition.getAsBoolean(),"Synthetic SSH event did not arrive before deadline");
    }
    class EchoShell implements Command {
        final boolean shadow;
        InputStream input; OutputStream output; ExitCallback exit;
        volatile Thread worker;
        EchoShell() {this(false);}
        EchoShell(boolean shadow) {this.shadow=shadow;}
        @Override public void setInputStream(InputStream input) {this.input=input;}
        @Override public void setOutputStream(OutputStream output) {this.output=output;}
        @Override public void setErrorStream(OutputStream error) { }
        @Override public void setExitCallback(ExitCallback exit) {this.exit=exit;}
        @Override public void start(ChannelSession channel,Environment environment) {
            worker=Thread.ofVirtual().start(()->{
                var line=new ByteArrayOutputStream();
                String prompt=shadow?"operator@host:~$ ":"operator$ ";
                boolean ready=!shadow;
                boolean waitingForInput=false;
                try {
                    output.write(prompt.getBytes(StandardCharsets.UTF_8)); output.flush(); int b;
                    while((b=input.read())!=-1) {
                        if(shadow && ready && b=='\t' && line.toString(StandardCharsets.UTF_8).equals("cd us")) {
                            line.writeBytes("r/".getBytes(StandardCharsets.UTF_8));
                            output.write("r/".getBytes(StandardCharsets.UTF_8)); output.flush(); continue;
                        }
                        if(b==3 || b==21) {
                            line.reset();
                            String status=waitingForInput?SshCommandAuditor.AUDIT_TOKEN+"rc=130|":"";
                            waitingForInput=false;
                            output.write(("^C\r\n"+status+prompt).getBytes(StandardCharsets.UTF_8));
                        }
                        else if(b=='\r' || b=='\n') {
                            String command=line.toString(StandardCharsets.UTF_8);
                            line.reset();
                            if(!ready) {
                                if(command.contains("$BASH_VERSION")) output.write("LSPRB5.2LSPRE".getBytes(StandardCharsets.UTF_8));
                                else if(command.contains("DONE_9527")) {
                                    ready=true;
                                    output.write(("INIT_DONE_9527\r\n"+SshCommandAuditor.AUDIT_TOKEN+"rc=0|"+prompt).getBytes(StandardCharsets.UTF_8));
                                }
                                output.flush();
                                continue;
                            }
                            if(waitingForInput) {
                                waitingForInput=false;
                                output.write(("\r\ninteraction accepted\r\n"+SshCommandAuditor.AUDIT_TOKEN+"rc=0|"+prompt).getBytes(StandardCharsets.UTF_8));
                                output.flush(); continue;
                            }
                            if(shadow && command.equals("\033[A")) command="cd usr/";
                            if(!command.isEmpty()) { if(!"cd usr/".equals(command) && !attempts.contains(command)) throw new AssertionError("Command executed without durable attempt"); executed.add(command); }
                            if("cd /".equals(command)) prompt="[operator@host /]$ ";
                            if("cd long-directory".equals(command)) prompt="operator@host:/"+"long-directory/".repeat(8)+"$ ";
                            String report=shadow?SshAuditBootstrap.CMD_BEGIN+command+SshAuditBootstrap.CMD_END:"";
                            if(shadow && "test-interaction".equals(command)) {
                                waitingForInput=true;
                                output.write(("\r\n"+report+"waiting for input: ").getBytes(StandardCharsets.UTF_8));
                                output.flush();
                                continue;
                            }
                            String status=shadow?SshCommandAuditor.AUDIT_TOKEN+"rc="+("false".equals(command)?1:0)+"|":"";
                            output.write(("\r\n"+report+"ok:"+command+"\r\n"+status+prompt).getBytes(StandardCharsets.UTF_8));
                        } else {line.write(b);if(!waitingForInput)output.write(b);}
                        output.flush();
                    }
                } catch(IOException ignored) { }
                finally {exit.onExit(0);}
            });
        }
        @Override public void destroy(ChannelSession channel) {if(worker!=null)worker.interrupt();}
    }
}
