package com.panora.gate.fortress.ssh;

import com.panora.gate.fortress.spi.*;
import com.panora.gate.fortress.ssh.vt.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;
import org.apache.sshd.client.channel.ChannelShell;

/** One password-authenticated PTY shell with mandatory local audit. */
public final class SshTerminal implements AutoCloseable {
    private final SshConnection connection;
    private final ChannelShell shell;
    private final SshCommandAuditor auditor;
    private TerminalInputController terminalInput;
    private final SshShadowInput shadowInput;
    private final SessionRecorder recorder;
    private final String id;
    private final Consumer<String> display;
    private final Consumer<String> ended;
    private final AtomicBoolean closed=new AtomicBoolean();
    private final AtomicBoolean reading=new AtomicBoolean();
    private final AtomicReference<Thread> reader=new AtomicReference<>();
    private SshTerminal(SshConnection connection,ChannelShell shell,String id,Long userId,
            ProtocolAuditSink sink,SessionRecorder recorder,CommandRuleChecker rules,Consumer<String> display,Consumer<String> ended,int columns,int rows,
            TerminalEmulationMode mode) throws IOException {
        this.connection=connection; this.shell=shell; this.recorder=recorder; this.id=id; this.display=display; this.ended=ended;
        auditor=new SshCommandAuditor(id,userId,sink,recorder,rules);
        OutputStream target=shell.getInvertedIn();
        auditor.enableTerminalEmulation(mode,target,columns,rows);
        auditor.setExecBlockHandler(message->ended.accept("__TRAP_LOST__".equals(message)?"AUDIT_FAILED":"POLICY_DENIED"));
        shadowInput=mode==TerminalEmulationMode.SHADOW?new SshShadowInput(target,auditor,this::submit):null;
        if(shadowInput!=null) {
            auditor.setInitializationOutput(this::recordDisplay);
            auditor.setHeartbeatProbe(()->{
                try {
                    synchronized(target) { target.write(new byte[]{':','\r'}); target.flush(); }
                } catch(IOException ex) { ended.accept("STREAM_FAILED"); }
            });
            auditor.installAuditHijack(target);
        }
    }

    private void recordDisplay(String text) {
        recorder.recordOutput(id,text); display.accept(text);
    }

    private boolean submit(String line) {
        var verdict=auditor.checkCommandLine(line);
        if(verdict.denied || verdict.approval) {
            String reason=verdict.message==null?"命令未获允许":verdict.message;
            auditor.auditBlocked(line,reason);
            recordDisplay("\r\n[PanoraGate] 命令已拦截："+reason.replaceAll("\\p{Cntrl}"," ")+"\r\n");
            return false;
        }
        auditor.beginCommandAttempt(line);
        return true;
    }
    public static SshTerminal open(String host,int port,String username,String password,
            String id,Long userId,ProtocolAuditSink sink,SessionRecorder recorder,CommandRuleChecker rules,
            Consumer<String> display,Consumer<String> ended,int columns,int rows) throws IOException {
        return open(host,port,username,password,id,userId,sink,recorder,rules,display,ended,columns,rows,TerminalEmulationMode.SHADOW);
    }

    static SshTerminal open(String host,int port,String username,String password,
            String id,Long userId,ProtocolAuditSink sink,SessionRecorder recorder,CommandRuleChecker rules,
            Consumer<String> display,Consumer<String> ended,int columns,int rows,TerminalEmulationMode mode) throws IOException {
        VtEmulator.validateSize(columns,rows);
        if(mode!=TerminalEmulationMode.SHADOW && mode!=TerminalEmulationMode.AUTHORITATIVE) throw new IllegalArgumentException("Unsupported SSH audit mode");
        return attach(SshConnection.connect(host,port,username,password,null),id,userId,sink,recorder,rules,display,ended,columns,rows,mode);
    }
    public static SshTerminal attach(SshConnection connection,String id,Long userId,ProtocolAuditSink sink,
            SessionRecorder recorder,CommandRuleChecker rules,Consumer<String> display,Consumer<String> ended,
            int columns,int rows,TerminalEmulationMode mode) throws IOException {
        try {
            VtEmulator.validateSize(columns,rows);
            var shell=connection.session.createShellChannel();
            shell.setPtyType("xterm-256color"); shell.setPtyColumns(columns); shell.setPtyLines(rows);
            shell.setRedirectErrorStream(true);
            shell.open().verify(Duration.ofSeconds(5));
            return new SshTerminal(connection,shell,id,userId,sink,recorder,rules,display,ended,columns,rows,mode);
        } catch(Exception ex) {
            connection.close();
            throw new IOException("SSH shell could not be established");
        }
    }
    /** Start only after the caller has stored this runtime, so remote EOF cannot race registration. */
    public void start() {
        if(!reading.compareAndSet(false,true)) throw new IllegalStateException("Reader already started");
        var thread=Thread.ofVirtual().name("ssh-reader-"+id).unstarted(()->{
            String reason="REMOTE_CLOSED";
            try(var stream=new InputStreamReader(shell.getInvertedOut(),StandardCharsets.UTF_8)) {
                char[] buffer=new char[4096]; int count;
                while(!closed.get() && (count=stream.read(buffer))!=-1) {
                    String text=new String(buffer,0,count);
                    if(shadowInput==null) {
                        recorder.recordOutput(id,text);
                        auditor.handleChunk(text,display);
                    } else {
                        auditor.handleChunk(text,this::recordDisplay);
                    }
                }
            } catch(Exception ex) { reason=ex instanceof AuditPersistenceException?"AUDIT_FAILED":"STREAM_FAILED"; }
            finally { if(!closed.get()) ended.accept(reason); }
        }); reader.set(thread); thread.start();
    }
    public void input(String data) throws IOException { input(data.getBytes(StandardCharsets.UTF_8)); }
    /** Preserve byte boundaries from native clients; UTF-8 characters may span packets. */
    public synchronized void input(byte[] data) throws IOException {
        if(closed.get()) throw new IOException("SSH session closed");
        if(!auditor.isReadyForInput()) {
            recordDisplay("\r\n[PanoraGate] 目标终端尚未就绪，请等待提示符后输入\r\n");
            return;
        }
        if(!auditor.isTerminalAuthoritative()) {
            shadowInput.accept(data);
            return;
        }
        if(terminalInput==null) terminalInput=new TerminalInputController(shell.getInvertedIn(),auditor.terminalBridge(),this::submit,()->false,auditor.isDeviceCli());
        terminalInput.accept(data);
    }
    public void tick() { if(!closed.get()) auditor.timeSliceTick(); }
    public synchronized void resize(int columns,int rows) throws IOException {
        VtEmulator.validateSize(columns,rows); if(closed.get()) throw new IOException("SSH session closed");
        recorder.recordResize(id,columns,rows); auditor.resizeTerminal(columns,rows); shell.sendWindowChange(columns,rows);
    }
    @Override public void close() {
        if(!closed.compareAndSet(false,true)) return;
        // Close transport first: a reader waiting for a peer can never hold shutdown open.
        shell.close(true); connection.close();
        Thread thread=reader.get(); if(thread!=null && thread!=Thread.currentThread()) {
            try { thread.join(2000); } catch(InterruptedException ex) {Thread.currentThread().interrupt();}
        }
        auditor.close();
    }
}
