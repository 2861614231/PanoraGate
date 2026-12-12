package com.panora.gate.fortress.ssh;

import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Function;
import org.apache.sshd.common.AttributeRepository.AttributeKey;
import org.apache.sshd.common.channel.RequestHandler;
import org.apache.sshd.common.session.*;
import org.apache.sshd.core.CoreModuleProperties;
import org.apache.sshd.server.*;
import org.apache.sshd.server.auth.password.UserAuthPasswordFactory;
import org.apache.sshd.server.channel.*;
import org.apache.sshd.server.command.Command;
import org.apache.sshd.server.forward.RejectAllForwardingFilter;

/** A bounded, shell-only native transport. Never authenticates platform or target passwords. */
public final class NativeSshServer implements AutoCloseable {
    @FunctionalInterface public interface Admission {
        SshTransport.Control open(SshTransport transport,String peer,int columns,int rows);
    }
    private static final AttributeKey<Admission> ADMISSION=new AttributeKey<>();
    private static final AttributeKey<Boolean> USED=new AttributeKey<>();
    private static final AttributeKey<Boolean> CHANNEL_CLAIMED=new AttributeKey<>();
    private final SshServer server;
    private final Set<Session> connections=ConcurrentHashMap.newKeySet();

    public NativeSshServer(String host,int port,KeyPair key,Function<String,Admission> authenticate) {
        server=SshServer.setUpDefaultServer();server.setHost(host);server.setPort(port);
        server.setKeyPairProvider(session->List.of(key));
        server.setUserAuthFactories(List.of(UserAuthPasswordFactory.INSTANCE));
        server.setPasswordAuthenticator((username,password,session)->{
            if(!"panoragate".equals(username) || session.getAttribute(ADMISSION)!=null) return false;
            try {
                Admission admission=authenticate.apply(password);
                if(admission==null) return false;
                session.setAttribute(ADMISSION,admission);return true;
            } catch(RuntimeException ex) {return false;}
        });
        server.setPublickeyAuthenticator((u,k,s)->false);
        server.setKeyboardInteractiveAuthenticator(null);
        server.setForwardingFilter(RejectAllForwardingFilter.INSTANCE);
        server.setChannelFactories(List.of(new ChannelSessionFactory() {
            @Override public org.apache.sshd.common.channel.Channel createChannel(Session session) throws IOException {
                synchronized(session) {
                    if(session.getAttribute(CHANNEL_CLAIMED)!=null)throw new IOException("One channel per native SSH connection");
                    session.setAttribute(CHANNEL_CLAIMED,true);
                }
                return new ChannelSession() {
                    // TERM is supplied only by pty-req; client environment cannot impersonate a PTY.
                    @Override protected RequestHandler.Result handleEnvParsed(String name,String value) {return RequestHandler.Result.ReplyFailure;}
                    // Reject without passing potentially sensitive commands to MINA's diagnostic logs.
                    @Override protected RequestHandler.Result handleExecParsed(String type,String command) {return RequestHandler.Result.ReplyFailure;}
                    @Override protected RequestHandler.Result handleSubsystemParsed(String type,String name) {return RequestHandler.Result.ReplyFailure;}
                };
            }
        }));
        server.setSubsystemFactories(List.of());
        server.setCommandFactory((channel,command)->{throw new IOException("Only an interactive PTY shell is supported");});
        server.setShellFactory(channel->{
            var session=channel.getSession();
            synchronized(session) {
                var admission=session.removeAttribute(ADMISSION);
                if(admission==null || session.getAttribute(USED)!=null) throw new IOException("Shell admission unavailable");
                session.setAttribute(USED,true);return new NativeShell(admission);
            }
        });
        CoreModuleProperties.NIO_WORKERS.set(server,2);
        CoreModuleProperties.MAX_AUTH_REQUESTS.set(server,3);
        CoreModuleProperties.MAX_CONCURRENT_CHANNELS.set(server,1);
        CoreModuleProperties.AUTH_TIMEOUT.set(server,Duration.ofSeconds(20));
        CoreModuleProperties.IDLE_TIMEOUT.set(server,Duration.ofSeconds(60));
        CoreModuleProperties.WAIT_FOR_SPACE_TIMEOUT.set(server,Duration.ofSeconds(5));
        CoreModuleProperties.WINDOW_TIMEOUT.set(server,Duration.ofSeconds(5));
        CoreModuleProperties.BUFFERED_IO_OUTPUT_MAX_PENDING_WRITE_SIZE.set(server,1024*1024);
        CoreModuleProperties.BUFFERED_IO_OUTPUT_MAX_PENDING_WRITE_WAIT.set(server,Duration.ofSeconds(5));
        server.addSessionListener(new SessionListener() {
            @Override public void sessionCreated(Session session) {
                synchronized(connections) {
                    if(connections.size()>=128) {session.close(true);return;}
                    connections.add(session);
                }
            }
            @Override public void sessionClosed(Session session) {connections.remove(session);session.removeAttribute(ADMISSION);}
        });
    }
    public void start() throws IOException {server.start();}
    public int port() {return server.getPort();}
    @Override public void close() throws IOException {server.stop(true);}

    private static final class NativeShell implements Command,SshTransport {
        private final Admission admission;
        private final String id="native-"+UUID.randomUUID();
        private final AtomicBoolean closed=new AtomicBoolean();
        private final CountDownLatch ready=new CountDownLatch(1);
        private InputStream input;
        private OutputStream output;
        private ExitCallback exit;
        private ChannelSession channel;
        private volatile Control control;
        private volatile Thread reader;
        NativeShell(Admission admission) {this.admission=admission;}
        @Override public void setInputStream(InputStream stream) {
            input=stream;
            // MINA reuses WINDOW_TIMEOUT for pipe reads. Backpressure is bounded at five
            // seconds, but a user pausing at the prompt must remain governed by IDLE_TIMEOUT.
            if(stream instanceof org.apache.sshd.common.channel.ChannelPipedInputStream pipe)pipe.setTimeout(0);
        }
        @Override public void setOutputStream(OutputStream stream) {output=stream;}
        @Override public void setErrorStream(OutputStream stream) { }
        @Override public void setExitCallback(ExitCallback callback) {exit=callback;}
        @Override public String id() {return id;}
        @Override public String entryType() {return "NATIVE";}
        @Override public boolean isOpen() {return !closed.get() && channel!=null && channel.isOpen() && channel.getSession().isOpen();}
        @Override public void ready(String sessionId) {ready.countDown();}
        @Override public synchronized void output(String text) throws IOException {
            check();output.write(text.getBytes(StandardCharsets.UTF_8));output.flush();
        }
        @Override public void check() throws IOException {if(!isOpen())throw new IOException("Native SSH transport closed");}
        @Override public void start(ChannelSession channel,Environment env) throws IOException {
            this.channel=channel;
            try {
                if(!env.getEnv().containsKey(Environment.ENV_TERM)) throw new IOException("PTY is required");
                int columns=size(env,Environment.ENV_COLUMNS,80,500),rows=size(env,Environment.ENV_LINES,24,200);
                var address=(InetSocketAddress)channel.getSession().getIoSession().getRemoteAddress();
                control=admission.open(this,address.getAddress().getHostAddress(),columns,rows);
                CoreModuleProperties.IDLE_TIMEOUT.set(channel.getSession(),Duration.ofMinutes(30));
                env.addSignalListener((c,signal)->{
                    try {control.resize(size(env,Environment.ENV_COLUMNS,80,500),size(env,Environment.ENV_LINES,24,200));}
                    catch(RuntimeException ex) {close("INPUT_DENIED");}
                },Signal.WINCH);
                reader=Thread.ofVirtual().name("ssh-native-input").start(()->{
                    try {
                        if(!ready.await(30,TimeUnit.SECONDS) || !isOpen())return;
                        byte[] bytes=new byte[4096];int count;
                        while(isOpen() && (count=input.read(bytes))!=-1)control.input(Arrays.copyOf(bytes,count));
                    }catch(Exception ignored) { }
                    finally {control.disconnected();close("CLIENT_CLOSED");}
                });
                if(closed.get()) control.disconnected();
            }catch(Exception ex) {close("INPUT_DENIED");throw new IOException("Native SSH admission rejected");}
        }
        private static int size(Environment env,String key,int fallback,int maximum) {
            String text=env.getEnv().get(key);int value=text==null?fallback:Integer.parseInt(text);
            if(value<2 || value>maximum)throw new IllegalArgumentException("Terminal size out of range");return value;
        }
        @Override public void close(String reason) {
            if(!closed.compareAndSet(false,true))return;ready.countDown();
            if(channel!=null)channel.getSession().close(true);
            if(exit!=null)exit.onExit(0);
            Thread worker=reader;if(worker!=null && worker!=Thread.currentThread())worker.interrupt();
        }
        @Override public void destroy(ChannelSession channel) {
            var current=control;if(current!=null)current.disconnected();close("CLIENT_CLOSED");
        }
    }
}
