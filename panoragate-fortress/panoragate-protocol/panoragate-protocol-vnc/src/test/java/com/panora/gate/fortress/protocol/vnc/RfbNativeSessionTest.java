package com.panora.gate.fortress.protocol.vnc;

import com.alibaba.fastjson2.JSONObject;
import com.monitoring.fortress.audit.nativevideo.*;
import com.panora.gate.fortress.spi.ProtocolAuditSink;
import com.panora.gate.fortress.spi.desktop.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;
import java.io.*;
import java.lang.reflect.Proxy;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="fortress.audit.test-native",matches="true")
class RfbNativeSessionTest {
    @TempDir Path directory;
    enum Outcome { NORMAL, WRITER_FAILURE }

    @ParameterizedTest @EnumSource(Outcome.class)
    void authenticatedSessionForwardsAuditedPixelsWhileWriterIsBlockedThenFinalizesAccordingToOutcome(Outcome outcome) throws Exception {
        VncProperties properties=new VncProperties();
        AtomicReference<Path> archived=new AtomicReference<>();CountDownLatch done=new CountDownLatch(1);
        CountDownLatch writeEntered=new CountDownLatch(1),allowWrite=new CountDownLatch(1);
        AtomicBoolean firstWriterCheck=new AtomicBoolean(true);
        VideoRecordingSink sink=new TestRecordingSink(directory){
            @Override public void checkNative(String protocol,String sessionId){
                if(Thread.currentThread().getName().equals("vnc-audit-writer") && firstWriterCheck.compareAndSet(true,false)) {
                    writeEntered.countDown();
                    try {if(!allowWrite.await(10,TimeUnit.SECONDS))throw new IllegalStateException("writer gate timed out");}
                    catch(InterruptedException error){Thread.currentThread().interrupt();throw new IllegalStateException(error);}
                    if(outcome==Outcome.WRITER_FAILURE)throw new IllegalStateException("simulated live recording storage failure");
                }
            }
            public void archive(String p,String s,Long u,Path v,LocalDateTime t,List<String> e){}
            public boolean archiveFinalized(String p,String s,Long u,Path v,LocalDateTime begin,LocalDateTime end,List<String> events,String id){assertTrue(Files.isRegularFile(v));assertFalse(end.isBefore(begin));archived.set(v);done.countDown();return true;}
        };
        VncNativeRecordingService service=new VncNativeRecordingService(properties,sink);service.initialize();
        String id=UUID.randomUUID().toString();AtomicReference<Throwable> failure=new AtomicReference<>();
        List<byte[]> delivered=new CopyOnWriteArrayList<>();List<String> messages=new CopyOnWriteArrayList<>();
        AtomicLong frameSeq=new AtomicLong();CountDownLatch firstFrame=new CountDownLatch(1),secondRequest=new CountDownLatch(1),pointerReceived=new CountDownLatch(1);
        try(ServerSocket server=new ServerSocket(0,1,InetAddress.getLoopbackAddress())) {
            CompletableFuture<Void> remote=CompletableFuture.runAsync(()->{
                try(Socket socket=server.accept()) {
                    socket.setSoTimeout(5000);DataInputStream in=new DataInputStream(socket.getInputStream());DataOutputStream out=new DataOutputStream(socket.getOutputStream());
                    out.write("RFB 003.008\n".getBytes(StandardCharsets.US_ASCII));out.flush();assertEquals("RFB 003.008\n",new String(in.readNBytes(12),StandardCharsets.US_ASCII));out.write(new byte[]{1,2});out.flush();assertEquals(2,in.readUnsignedByte());
                    byte[] challenge=new byte[16];Arrays.fill(challenge,(byte)37);out.write(challenge);out.flush();byte[] key="password".getBytes(StandardCharsets.US_ASCII);for(int i=0;i<key.length;i++)key[i]=(byte)(Integer.reverse(Byte.toUnsignedInt(key[i]))>>>24);
                    Cipher cipher=Cipher.getInstance("DES/ECB/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(key,"DES"));assertArrayEquals(cipher.doFinal(challenge),in.readNBytes(16));out.writeInt(0);out.flush();assertEquals(1,in.readUnsignedByte());
                    out.writeShort(16);out.writeShort(16);out.write(new byte[16]);out.writeInt(4);out.writeBytes("test");out.flush();
                    byte[] format=in.readNBytes(20);assertEquals(32,format[4]);assertEquals(0,format[6]);assertEquals(2,in.readUnsignedByte());in.readUnsignedByte();int count=in.readUnsignedShort();in.skipNBytes(count*4L);
                    assertEquals(3,in.readUnsignedByte());in.skipNBytes(9);
                    byte[] pixels=new byte[16*16*4];for(int i=2;i<pixels.length;i+=4)pixels[i]=(byte)255;
                    out.write(new byte[]{0,0,0,1});out.write(RfbStreamReaderTest.rect(0,0,16,16,0,pixels));out.flush();
                    assertEquals(3,in.readUnsignedByte());in.skipNBytes(9);secondRequest.countDown();
                    assertEquals(5,in.readUnsignedByte());in.skipNBytes(5);pointerReceived.countDown();
                    while(in.read()!=-1){}
                }catch(Throwable error){throw new CompletionException(error);}
            });
            DesktopClientChannel channel=new DesktopClientChannel(){public boolean isOpen(){return true;}public void closeNormally(){}public void sendText(String text){messages.add(text);}public void sendBinary(byte[] bytes)throws Exception{
                delivered.add(bytes.clone());if(bytes[5]==3){frameSeq.set(ByteBuffer.wrap(bytes).getLong(8));firstFrame.countDown();}
            }};
            ProtocolAuditSink audit=(ProtocolAuditSink)Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{ProtocolAuditSink.class},(p,m,a)->null);
            RfbSessionRuntime runtime=new RfbSessionRuntime(id,1L,1L,new DesktopLaunchRequest("127.0.0.1",server.getLocalPort(),"user","password","",16,16),channel,
                    new DesktopSessionLifecycleListener(){public void onStarted(DesktopSessionRuntime s){}public void onTerminated(DesktopSessionRuntime s,Throwable error){failure.set(error);}},properties,new VncRuntimeMetrics(),audit,service);
            Thread session=Thread.ofPlatform().start(runtime);
            try {
                assertTrue(writeEntered.await(5,TimeUnit.SECONDS));
                assertTrue(firstFrame.await(5,TimeUnit.SECONDS));assertFalse(secondRequest.await(150,TimeUnit.MILLISECONDS));
                runtime.dispatch("{\"type\":\"vnc-ack\",\"sequence\":\""+frameSeq.get()+"\"}");assertTrue(secondRequest.await(5,TimeUnit.SECONDS));
                runtime.dispatch("{\"type\":\"mouse\",\"action\":\"move\",\"x\":5,\"y\":6}");assertTrue(pointerReceived.await(5,TimeUnit.SECONDS));
                Path part=directory.resolve("vnc-native").resolve(id).resolve("session.smvj.part");
                assertEquals(0,Files.size(part));assertFalse(Files.exists(part.resolveSibling("session.smvj")));
                if(outcome==Outcome.WRITER_FAILURE) {
                    allowWrite.countDown();
                    session.join(5000);
                    assertFalse(session.isAlive(),"Writer failure must terminate the live session even without another input or framebuffer update");
                }
            }finally{allowWrite.countDown();runtime.stop();session.join(5000);}
            assertFalse(session.isAlive());remote.get(5,TimeUnit.SECONDS);
            if(outcome==Outcome.WRITER_FAILURE) {
                assertNotNull(failure.get());
                assertEquals(1,messages.stream().filter(text->"error".equals(JSONObject.parseObject(text).getString("type"))).count());
                awaitState(service,id,"AUDIT_ERROR");
                Path jobDir=directory.resolve("vnc-native").resolve(id);
                assertTrue(Files.isRegularFile(jobDir.resolve("session.smvj.part")));
                assertFalse(Files.exists(jobDir.resolve("session.smvj")));assertFalse(Files.exists(jobDir.resolve("session.mp4")));
                return;
            }
            assertNull(failure.get());
            // TCP and the runtime already stopped above; allow cold native encode/verify more time.
            assertTrue(done.await(30,TimeUnit.SECONDS),"Background VNC MP4 archival did not finish");
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);while(!"READY".equals(service.status(id).getString("state"))&&System.nanoTime()<deadline)Thread.sleep(10);
            assertEquals("READY",service.status(id).getString("state"));assertTrue(NativeVncRecorder.verify(archived.get(),0)[0]>0);
            assertEquals("COMPLETE",service.status(id).getString("integrity"));
            assertFalse(service.status(id).getBooleanValue("remoteArchived"));
            byte[] journal=Files.readAllBytes(directory.resolve("vnc-native").resolve(id).resolve("session.smvj"));int offset=0;
            for(byte[] bytes:delivered){assertArrayEquals(bytes,Arrays.copyOfRange(journal,offset,offset+bytes.length));offset+=bytes.length;}
            assertEquals(5,journal[offset+5]);
            assertFalse(Files.exists(directory.resolve("vnc-native").resolve(id).resolve("session.smvj.part")));
        }finally{service.stop();}
    }

    enum SourceLocation { LEGACY, PART }

    @ParameterizedTest @EnumSource(SourceLocation.class)
    void interruptedJournalRecoversCommittedPrefixAndRetriesArchiveWithoutLosingSource(SourceLocation location) throws Exception {
        VncProperties p=new VncProperties();
        AtomicInteger attempts=new AtomicInteger();
        VideoRecordingSink sink=new TestRecordingSink(directory){public void archive(String a,String b,Long c,Path d,LocalDateTime e,List<String> f){}public boolean archiveFinalized(String a,String b,Long c,Path d,LocalDateTime e,LocalDateTime f,List<String> events,String id){assertFalse(events.isEmpty());return attempts.incrementAndGet()>1;}};
        VncNativeRecordingService service=new VncNativeRecordingService(p,sink);service.initialize();String id=UUID.randomUUID().toString();
        try {
            var job=service.begin(id,1L);
            try(VncAuditJournal journal=new VncAuditJournal(job.source(),4096,16,16)){journal.offerFrame(List.of());}
            Path source=job.source();byte[] original=Files.readAllBytes(source);original=Arrays.copyOf(original,original.length-32);Files.write(source,original);
            if(location==SourceLocation.LEGACY) { // Previous releases used the final filename even while recording.
                Path legacy=source.resolveSibling("session.smvj");Files.move(source,legacy);source=legacy;
            }
            job.lock().release();job.lease().close();
            // Simulate a different JVM: this instance owns no live-session reservation.
            VncNativeRecordingService recovery=new VncNativeRecordingService(p,sink);recovery.initialize();
            try{
                recovery.recover();awaitState(recovery,id,"RETRYING");JSONObject manifest=recovery.status(id);assertEquals("RECOVERED_PREFIX",manifest.getString("integrity"));assertArrayEquals(original,Files.readAllBytes(source));assertTrue(Files.exists(job.directory().resolve("session.mp4")));
                manifest.put("retryAt",0);Files.writeString(job.directory().resolve("job.json"),manifest.toJSONString());recovery.recover();awaitState(recovery,id,"READY");assertEquals(2,attempts.get());
            }finally{recovery.stop();}
        }finally{service.stop();}
    }

    @Test void completePartIsVerifiedAndSealedAfterRestartWithoutDuplicateSource() throws Exception {
        VncProperties p=new VncProperties();String id=UUID.randomUUID().toString();
        VideoRecordingSink sink=new TestRecordingSink(directory){
            public boolean archiveFinalized(String a,String b,Long c,Path d,LocalDateTime e,LocalDateTime f,List<String> events,String session){assertTrue(events.isEmpty());return true;}
        };
        VncNativeRecordingService owner=new VncNativeRecordingService(p,sink);
        var job=owner.begin(id,1L);
        try(VncAuditJournal journal=new VncAuditJournal(job.source(),4096,16,16)){journal.offerFrame(List.of());}
        byte[] original=Files.readAllBytes(job.source());job.lock().release();job.lease().close();
        VncNativeRecordingService recovery=new VncNativeRecordingService(p,sink);recovery.initialize();
        try {
            recovery.recover();awaitState(recovery,id,"READY");
            assertEquals("COMPLETE",recovery.status(id).getString("integrity"));
            assertArrayEquals(original,Files.readAllBytes(job.directory().resolve("session.smvj")));
            assertFalse(Files.exists(job.source()));assertFalse(Files.exists(job.directory().resolve("session.recovered.smvj")));
        } finally { recovery.stop(); }
    }
    private static void awaitState(VncNativeRecordingService service,String id,String expected)throws Exception{long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);while(System.nanoTime()<deadline){if(expected.equals(service.status(id).getString("state")))return;service.recover();Thread.sleep(20);}fail("State did not reach "+expected+": "+service.status(id));}

    @Test void quotaFailureKeepsOriginalAndPublishesOnlyMarkedRecovery() throws Exception {
        VncProperties p=new VncProperties();p.setRecordingsDir(directory.toString());
        AtomicInteger archived=new AtomicInteger();
        VideoRecordingSink sink=new TestRecordingSink(directory){public void archive(String a,String b,Long c,Path d,LocalDateTime e,List<String> f){}public boolean archiveFinalized(String a,String b,Long c,Path d,LocalDateTime e,LocalDateTime f,List<String> events,String id){assertTrue(events.stream().anyMatch(line->line.contains("audit-recovery")));archived.incrementAndGet();return true;}};
        VncNativeRecordingService service=new VncNativeRecordingService(p,sink);service.initialize();String id=UUID.randomUUID().toString();
        try {
            var job=service.begin(id,1L);
            VncAuditJournal journal=new VncAuditJournal(job.source(),72,16,16);
            assertThrows(IOException.class,()->journal.offerFrame(List.of()));
            assertThrows(IOException.class,journal::close);
            byte[] original=Files.readAllBytes(job.source());service.finish(job,true);awaitState(service,id,"READY");
            JSONObject status=service.status(id);assertTrue(status.getBooleanValue("auditError"));assertEquals("RECOVERED_PREFIX",status.getString("integrity"));assertEquals(1,archived.get());assertArrayEquals(original,Files.readAllBytes(job.source()));
        }finally{service.stop();}
    }

    @Test void missingInitializationIsReportedAsAuditErrorWithoutCreatingVideo() throws Exception {
        VncProperties p=new VncProperties();p.setRecordingsDir(directory.toString());
        VideoRecordingSink sink=new TestRecordingSink(directory){};VncNativeRecordingService service=new VncNativeRecordingService(p,sink);service.initialize();String id=UUID.randomUUID().toString();
        try{var job=service.begin(id,1L);Files.write(job.source(),new byte[]{1,2,3});service.finish(job,true);awaitState(service,id,"AUDIT_ERROR");assertFalse(Files.exists(job.directory().resolve("session.mp4")));assertArrayEquals(new byte[]{1,2,3},Files.readAllBytes(job.source()));}finally{service.stop();}
    }

}
