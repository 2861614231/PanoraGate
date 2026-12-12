package com.panora.gate.fortress.protocol.vnc;

import com.panora.gate.fortress.spi.desktop.*;
import com.shinyhut.vernacular.client.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.function.Consumer;
import static org.junit.jupiter.api.Assertions.*;

/** Real RFB/TCP/DES exchange against a disposable authenticated loopback server. */
class VncLoopbackTest {
    @TempDir Path directory;
    @Test void authenticatesAndRejectsWrongPasswordOverRealWire() throws Exception {
        var properties=new VncProperties();properties.setEnabled(true);
        var factory=new VernacularSessionRuntimeFactory(properties,null,new VncRuntimeMetrics(),null,org.mockito.Mockito.mock(VncNativeRecordingService.class));
        try(var target=new Target()) {
            assertNull(factory.verifyCredentials(new DesktopLaunchRequest("127.0.0.1",target.port(),"root","test-vnc","",640,480)));
            assertTrue(target.authenticated.get(5,TimeUnit.SECONDS));
        }
        try(var target=new Target()) {
            assertNotNull(factory.verifyCredentials(new DesktopLaunchRequest("127.0.0.1",target.port(),"operator","incorrect","",640,480)));
            assertFalse(target.authenticated.get(5,TimeUnit.SECONDS));
        }
        try(var target=new Target()) {
            var error=factory.verifyCredentials(new DesktopLaunchRequest("127.0.0.1",target.port(),"root",null,"",640,480));
            assertNotNull(error);assertTrue(error.contains("需要认证密码"),error);
        }
    }
    @Test void receivesFramebufferAndSendsKeyboardWithoutUnauthenticatedSecurityType() throws Exception {
        try(var target=new Target();var socket=new PolicyVncSocket(new Socket("127.0.0.1",target.port()),false,ignored->{})) {
            var config=VernacularSessionRuntimeFactory.baseConfig(new DesktopLaunchRequest("127.0.0.1",target.port(),"operator","test-vnc","",640,480),new VncProperties());
            var screen=new CountDownLatch(1);config.setScreenUpdateListener(image->screen.countDown());
            var client=new VernacularClient(config);
            try{client.start(socket);assertTrue(screen.await(5,TimeUnit.SECONDS));client.updateKey('a',true);assertEquals((int)'a',target.key.get(5,TimeUnit.SECONDS));}
            finally{client.stop();}
        }
    }

    @Test void clipboardNegotiatesUnicodeAndDoesNotMirrorTextIntoBinaryAudit() throws Exception {
        var p=new VncProperties();p.setClipboardEnabled(true);p.setClipboardUploadEnabled(true);p.setClipboardDownloadEnabled(true);p.setExtendedClipboardEnabled(true);
        var recordings=new VncNativeRecordingService(p,new TestRecordingSink(directory){});
        try(var target=new Target()) {
            target.clipboard=true;
            var terminated=new CompletableFuture<Throwable>();
            var frame=new CountDownLatch(1);
            var clipboard=new CompletableFuture<String>();
            var packets=new CopyOnWriteArrayList<byte[]>();
            var channel=new DesktopClientChannel() {
                public boolean isOpen(){return true;} public void closeNormally(){}
                public void sendText(String message){var json=com.alibaba.fastjson2.JSON.parseObject(message);if("clipboard".equals(json.getString("type")))clipboard.complete(json.getString("text"));}
                public void sendBinary(byte[] bytes){packets.add(bytes);if(bytes[5]==3)frame.countDown();}
            };
            var launch=new DesktopLaunchRequest("127.0.0.1",target.port(),"root","test-vnc","",640,480,null,null,null,null,null,true,true);
            var runtime=new RfbSessionRuntime(UUID.randomUUID().toString(),null,1L,launch,channel,lifecycle(terminated),p,new VncRuntimeMetrics(),null,recordings);
            var thread=Thread.ofPlatform().daemon().start(runtime);
            try {
                assertTrue(frame.await(5,TimeUnit.SECONDS));
                assertEquals("remote",clipboard.get(5,TimeUnit.SECONDS));
                runtime.dispatch("{\"type\":\"clipboard\",\"text\":\"本机文本\",\"paste\":true}");
                assertEquals("本机文本",target.clipText.get(5,TimeUnit.SECONDS));
                assertEquals(0xffe3,target.key.get(5,TimeUnit.SECONDS));
                assertTrue(packets.stream().filter(b->b[5]==6).count()>=3);
                assertTrue(packets.stream().filter(b->b[5]==6).allMatch(b->b.length==36));
                assertTrue(packets.stream().filter(b->b[5]==4).allMatch(b->b.length==40));
            } finally {runtime.stop();thread.join(5000);}
        } finally { recordings.stop(); }
    }
    @Test void stopBeforeSocketPublicationCannotDialTarget() throws Exception {
        var properties=new VncProperties();properties.setConnectTimeoutSeconds(1);
        try(var listener=new ServerSocket(0,1,InetAddress.getLoopbackAddress())) {
            listener.setSoTimeout(250);
            var runtimeRef=new java.util.concurrent.atomic.AtomicReference<RfbSessionRuntime>();
            var terminated=new CompletableFuture<Throwable>();
            var channel=channel(text->{if(text.contains("\"type\":\"status\""))runtimeRef.get().stop();});
            var runtime=new RfbSessionRuntime(UUID.randomUUID().toString(),null,1L,
                    new DesktopLaunchRequest("127.0.0.1",listener.getLocalPort(),"root","test-vnc","",640,480),channel,
                    lifecycle(terminated),properties,new VncRuntimeMetrics(),null,null);
            runtimeRef.set(runtime);
            runtime.run();
            assertNull(terminated.get(5,TimeUnit.SECONDS));
            assertThrows(SocketTimeoutException.class,()->{try(var unexpected=listener.accept()){fail("Cancelled runtime still dialed VNC");}});
        }
    }

    @Test void closingTheRuntimeDeliversEofAndReconnectingPerformsAnotherHandshake() throws Exception {
        var properties=new VncProperties();
        var recordings=new VncNativeRecordingService(properties,new TestRecordingSink(directory){});
        // The same VNC endpoint serves the same framebuffer after reconnecting, but via a fresh TCP handshake.
        List<String> sessionIds=new ArrayList<>();
        try(var target=new Target(2)) {
            for(int i=0;i<2;i++) {
                var terminated=new CompletableFuture<Throwable>();
                var firstFrame=new CountDownLatch(1);
                var channel=new DesktopClientChannel() {
                    public boolean isOpen(){return true;} public void closeNormally(){}
                    public void sendText(String ignored){}
                    public void sendBinary(byte[] bytes){if(bytes[5]==3)firstFrame.countDown();}
                };
                String id=UUID.randomUUID().toString();sessionIds.add(id);
                var runtime=new RfbSessionRuntime(id,null,1L,new DesktopLaunchRequest("127.0.0.1",target.port(),"root","test-vnc","",640,480),
                        channel,lifecycle(terminated),properties,new VncRuntimeMetrics(),null,recordings);
                var thread=Thread.ofPlatform().daemon().start(runtime);
                try {
                    assertEquals(i+1,target.handshakes.poll(5,TimeUnit.SECONDS));
                    assertTrue(firstFrame.await(5,TimeUnit.SECONDS)); // Runtime is waiting for an ACK when the viewer closes.
                    runtime.stop();
                    assertEquals(i+1,target.eofs.poll(5,TimeUnit.SECONDS),"The VNC server must receive EOF for this TCP connection");
                    assertNull(terminated.get(5,TimeUnit.SECONDS));
                } finally { runtime.stop();thread.join(5000); }
                assertFalse(thread.isAlive());
            }
            assertEquals(2,new HashSet<>(sessionIds).size());
        } finally { recordings.stop(); }
    }

    private static DesktopClientChannel channel(Consumer<String> text) {
        return new DesktopClientChannel() {
            public boolean isOpen(){return true;} public void closeNormally(){}
            public void sendText(String message){text.accept(message);} public void sendBinary(byte[] ignored){}
        };
    }

    private static DesktopSessionLifecycleListener lifecycle(CompletableFuture<Throwable> terminated) {
        return new DesktopSessionLifecycleListener() {
            public void onStarted(DesktopSessionRuntime runtime){}
            public void onTerminated(DesktopSessionRuntime runtime,Throwable error){terminated.complete(error);}
        };
    }

    static final class Target implements AutoCloseable {
        final ServerSocket listener;
        volatile Socket socket;
        final Thread thread;
        final CompletableFuture<Boolean> authenticated=new CompletableFuture<>();
        volatile boolean clipboard;
        final CompletableFuture<String> clipText=new CompletableFuture<>();
        final CompletableFuture<Integer> key=new CompletableFuture<>();
        final BlockingQueue<Integer> handshakes=new LinkedBlockingQueue<>(), eofs=new LinkedBlockingQueue<>();
        Target() throws IOException {this(1);}
        Target(int connections) throws IOException {
            listener=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"));
            thread=Thread.ofPlatform().daemon(true).start(()->{for(int i=1;i<=connections;i++)serve(i);});
        }
        int port(){return listener.getLocalPort();}
        void serve(int number) {
            try(Socket accepted=listener.accept()) {
                socket=accepted;socket.setSoTimeout(5000);var in=new DataInputStream(socket.getInputStream());var out=new DataOutputStream(socket.getOutputStream());
                out.write("RFB 003.008\n".getBytes(StandardCharsets.US_ASCII));out.flush();in.readNBytes(12);
                out.write(new byte[]{1,2});out.flush();if(in.readUnsignedByte()!=2)throw new IOException("Expected password auth");
                byte[] challenge=new byte[16];Arrays.fill(challenge,(byte)7);out.write(challenge);out.flush();
                byte[] password="test-vnc".getBytes(StandardCharsets.US_ASCII);for(int i=0;i<password.length;i++)password[i]=(byte)(Integer.reverse(password[i]&255)>>>24);
                var cipher=Cipher.getInstance("DES/ECB/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(password,"DES"));
                boolean valid=Arrays.equals(in.readNBytes(16),cipher.doFinal(challenge));authenticated.complete(valid);out.writeInt(valid?0:1);
                if(!valid){byte[] reason="Synthetic authentication rejected".getBytes(StandardCharsets.UTF_8);out.writeInt(reason.length);out.write(reason);out.flush();return;}
                handshakes.add(number);
                out.flush();in.readUnsignedByte();out.writeShort(64);out.writeShort(48);out.writeByte(32);out.writeByte(24);out.writeByte(0);out.writeByte(1);
                out.writeShort(255);out.writeShort(255);out.writeShort(255);out.writeByte(16);out.writeByte(8);out.writeByte(0);out.write(new byte[3]);
                byte[] name="PanoraGate synthetic RFB".getBytes(StandardCharsets.UTF_8);out.writeInt(name.length);out.write(name);out.flush();
                for (int type;(type=in.read())!=-1;) {
                    switch(type) {
                        case 0 -> in.readNBytes(19);
                        case 2 -> {in.readUnsignedByte();int count=in.readUnsignedShort();if(count>128)throw new IOException();in.readNBytes(count*4);
                            if(clipboard) {
                                out.writeInt(3<<24);out.writeInt(-8);out.writeInt(0x1f000001);out.writeInt(65537);
                                out.writeInt(3<<24);out.writeInt(6);out.writeBytes("remote");out.flush();
                            }
                        }
                        case 3 -> {in.readNBytes(9);out.writeByte(0);out.writeByte(0);out.writeShort(1);out.writeShort(0);out.writeShort(0);out.writeShort(64);out.writeShort(48);out.writeInt(0);out.write(new byte[64*48*4]);out.flush();}
                        case 4 -> {in.readUnsignedByte();in.readUnsignedShort();key.complete(in.readInt());}
                        case 5 -> in.readNBytes(5);
                        case 6 -> {
                            in.readNBytes(3);int size=in.readInt();if(size < -65536 || size>65536)throw new IOException();
                            var block=new DataInputStream(new ByteArrayInputStream(in.readNBytes(Math.abs(size))));
                            if(size<0 && block.readInt()==0x10000001) {
                                var text=new DataInputStream(new java.util.zip.InflaterInputStream(block));
                                clipText.complete(new String(text.readNBytes(text.readInt()-1),StandardCharsets.UTF_8));
                            }
                        }
                        default -> throw new IOException("Unexpected test message");
                    }
                }
                eofs.add(number);
            } catch(Exception error){authenticated.completeExceptionally(error);key.completeExceptionally(error);}
        }
        @Override public void close() throws Exception {listener.close();if(socket!=null)socket.close();thread.join(1000);}
    }
}
