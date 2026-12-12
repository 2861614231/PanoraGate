package com.panora.gate.fortress.ssh;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.sshd.client.SshClient;
import org.apache.sshd.client.channel.ChannelShell;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.util.net.SshdSocketAddress;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class NativeSshServerTest {
    NativeSshServer server;
    SshClient client;
    AtomicInteger admissions;
    ByteArrayOutputStream received;
    BlockingQueue<String> sizes;
    @BeforeEach void start() throws Exception {
        admissions=new AtomicInteger();received=new ByteArrayOutputStream();sizes=new LinkedBlockingQueue<>();
        var generator=KeyPairGenerator.getInstance("EC");generator.initialize(new ECGenParameterSpec("secp256r1"));var key=generator.generateKeyPair();
        server=new NativeSshServer("127.0.0.1",0,key,password->{
            admissions.incrementAndGet();if(!"synthetic-once".equals(password))throw new IllegalStateException();
            return (transport,peer,columns,rows)->{
                assertEquals("127.0.0.1",peer);assertEquals("NATIVE",transport.entryType());sizes.add(columns+"x"+rows);
                try {transport.ready("synthetic");transport.output("native-ready$ ");}catch(IOException ex) {throw new UncheckedIOException(ex);}
                return new SshTransport.Control() {
                    @Override public void input(byte[] bytes) {synchronized(received) {received.writeBytes(bytes);}}
                    @Override public void resize(int c,int r) {sizes.add(c+"x"+r);}
                    @Override public void disconnected() { }
                };
            };
        });server.start();
        client=SshClient.setUpDefaultClient();org.apache.sshd.core.CoreModuleProperties.NIO_WORKERS.set(client,2);
        org.apache.sshd.core.CoreModuleProperties.REQUEST_EXEC_REPLY.set(client,true);
        org.apache.sshd.core.CoreModuleProperties.REQUEST_SUBSYSTEM_REPLY.set(client,true);
        org.apache.sshd.core.CoreModuleProperties.REQUEST_SHELL_REPLY.set(client,true);
        String fingerprint=KeyUtils.getFingerPrint(key.getPublic());client.setServerKeyVerifier((s,a,k)->fingerprint.equals(KeyUtils.getFingerPrint(k)));client.start();
    }
    ClientSession login(String user,String password) throws Exception {
        var session=client.connect(user,"127.0.0.1",server.port()).verify(Duration.ofSeconds(5)).getSession();
        session.addPasswordIdentity(password);try {session.auth().verify(Duration.ofSeconds(5));return session;}catch(Exception ex) {session.close(true);throw ex;}
    }
    @Test void rejectsWrongUserOrPasswordAndRequiresARealPty() throws Exception {
        assertThrows(Exception.class,()->login("admin","synthetic-once"));assertEquals(0,admissions.get());
        assertThrows(Exception.class,()->login("panoragate","wrong"));
        try(var session=login("panoragate","synthetic-once")) {
            var shell=session.createShellChannel();shell.setUsePty(false);shell.setEnv("TERM","xterm");shell.open().await(Duration.ofSeconds(5));
            assertTrue(shell.waitFor(EnumSet.of(org.apache.sshd.client.channel.ClientChannelEvent.CLOSED),5000).contains(org.apache.sshd.client.channel.ClientChannelEvent.CLOSED));
            assertNull(sizes.poll(50,TimeUnit.MILLISECONDS));
        }
    }
    @Test void execSubsystemAndForwardingAreDenied() throws Exception {
        try(var session=login("panoragate","synthetic-once")) {
            var exec=session.createExecChannel("echo unaudited");exec.open().await(Duration.ofSeconds(5));
            assertTrue(exec.waitFor(EnumSet.of(org.apache.sshd.client.channel.ClientChannelEvent.CLOSED),5000).contains(org.apache.sshd.client.channel.ClientChannelEvent.CLOSED));
        }
        try(var session=login("panoragate","synthetic-once")) {
            var sftp=session.createSubsystemChannel("sftp");sftp.open().await(Duration.ofSeconds(5));
            assertTrue(sftp.waitFor(EnumSet.of(org.apache.sshd.client.channel.ClientChannelEvent.CLOSED),5000).contains(org.apache.sshd.client.channel.ClientChannelEvent.CLOSED));
        }
        try(var session=login("panoragate","synthetic-once")) {
            var direct=session.createDirectTcpipChannel(new SshdSocketAddress("127.0.0.1",0),new SshdSocketAddress("127.0.0.1",9));
            assertThrows(Exception.class,()->direct.open().verify(Duration.ofSeconds(5)));
            assertThrows(Exception.class,()->session.startRemotePortForwarding(new SshdSocketAddress("127.0.0.1",0),new SshdSocketAddress("127.0.0.1",9)));
        }
        assertTrue(sizes.isEmpty());assertEquals(0,received.size());
    }
    @Test void oneAuthenticatedConnectionCannotOpenMultipleShells() throws Exception {
        try(var session=login("panoragate","synthetic-once")) {
            var first=session.createShellChannel();first.open().verify(Duration.ofSeconds(5));assertNotNull(sizes.poll(5,TimeUnit.SECONDS));
            var second=session.createShellChannel();assertThrows(Exception.class,()->second.open().verify(Duration.ofSeconds(5)));
            first.close(true);
        }
    }
    @Test void fragmentedUtf8InputIsBytePreservedAndWindowChangesAreDelivered() throws Exception {
        try(var session=login("panoragate","synthetic-once")) {
            ChannelShell shell=session.createShellChannel();shell.setPtyColumns(90);shell.setPtyLines(30);shell.open().verify(Duration.ofSeconds(5));
            assertEquals("90x30",sizes.poll(5,TimeUnit.SECONDS));
            Thread.sleep(5500);assertTrue(session.isOpen(),"An idle prompt must not inherit the output window timeout");
            byte[] text="echo 中文\r".getBytes(StandardCharsets.UTF_8);
            for(byte b:text) {shell.getInvertedIn().write(b);shell.getInvertedIn().flush();}
            long deadline=System.nanoTime()+5_000_000_000L;
            while(received.size()<text.length && System.nanoTime()<deadline)Thread.sleep(10);
            synchronized(received) {assertArrayEquals(text,received.toByteArray());}
            shell.sendWindowChange(120,40);assertEquals("120x40",sizes.poll(5,TimeUnit.SECONDS));shell.close(true);
        }
    }
    @Test void wrongNativeHostFingerprintFailsBeforeAnyCredentialAuthentication() {
        client.setServerKeyVerifier((session,address,key)->false);
        assertThrows(Exception.class,()->login("panoragate","synthetic-once"));assertEquals(0,admissions.get());
    }
    @AfterEach void stop() throws Exception {if(client!=null)client.stop();if(server!=null)server.close();}
}
