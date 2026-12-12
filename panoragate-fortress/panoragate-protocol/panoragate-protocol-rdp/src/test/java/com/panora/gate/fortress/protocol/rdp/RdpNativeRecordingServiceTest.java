package com.panora.gate.fortress.protocol.rdp;

import com.monitoring.fortress.audit.nativevideo.*;
import com.panora.gate.fortress.spi.desktop.VideoRecordingSink;
import com.alibaba.fastjson2.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="fortress.audit.test-native",matches="true")
class RdpNativeRecordingServiceTest {
    @TempDir Path directory;
    @Test void durableGraphicsProduceVerifiedMp4AndRetryArchiveWithStableIdentity() throws Exception {
        RdpProperties properties=properties();AtomicInteger attempts=new AtomicInteger();AtomicReference<Path> video=new AtomicReference<>();
        VideoRecordingSink sink=new TestRecordingSink(directory){
            public void archive(String p,String s,Long u,Path v,LocalDateTime b,List<String> e){}
            public boolean archiveFinalized(String p,String s,Long u,Path v,LocalDateTime begin,LocalDateTime end,List<String> events,String id){
                assertEquals("rdp",p);assertEquals(s,id);assertTrue(Files.isRegularFile(v));assertFalse(end.isBefore(begin));video.set(v);return attempts.incrementAndGet()>1;
            }
        };
        RdpNativeRecordingService service=new RdpNativeRecordingService(properties,sink);service.initialize();String id=UUID.randomUUID().toString();
        try {
            assertNull(service.readinessError());var job=legacyJob(service, id);
            // Write a legacy SMRG fixture directly; new sessions no longer persist the display stream.
            try (var journal = new RdpAuditJournal(job.source(), 16, 16)) {
                journal.command(words(2, 1, 16, 16, 0x20));
                journal.command(words(4, 1, 0, 0, 0, 0));
                journal.command(words(14, 1, 0));
                journal.command(words(6, 1, 0x0000ffff, 1, 0, 0, 16, 16));
                journal.frame(1);
            }
            byte[] original=Files.readAllBytes(job.source());service.finish(job,false);await(service,id,"RETRYING");
            assertTrue(NativeRdpRecorder.verify(video.get(),0)[0]>0);assertArrayEquals(original,Files.readAllBytes(job.source()));
            JSONObject manifest=service.status(id);assertEquals("COMPLETE",manifest.getString("integrity"));manifest.put("retryAt",0);
            Files.writeString(job.directory().resolve("job.json"),manifest.toJSONString());service.recover();await(service,id,"READY");
            assertEquals(2,attempts.get());assertArrayEquals(original,Files.readAllBytes(job.source()));
        } finally {service.stop();}
    }
    @Test void restartRecoversOnlyWholeFramesAndRetainsInterruptedOriginal() throws Exception {
        RdpProperties properties=properties();AtomicInteger archived=new AtomicInteger();
        VideoRecordingSink sink=new TestRecordingSink(directory){
            public void archive(String p,String s,Long u,Path v,LocalDateTime b,List<String> e){}
            public boolean archiveFinalized(String p,String s,Long u,Path v,LocalDateTime b,LocalDateTime e,List<String> events,String id){assertFalse(events.isEmpty());archived.incrementAndGet();return true;}
        };
        RdpNativeRecordingService originalService=new RdpNativeRecordingService(properties,sink);originalService.initialize();
        RdpNativeRecordingService recovery=new RdpNativeRecordingService(properties,sink);recovery.initialize();String id=UUID.randomUUID().toString();
        try {
            var job=legacyJob(originalService, id);RdpAuditJournal journal=new RdpAuditJournal(job.source(),16,16);
            journal.command(words(2,1,16,16,0x20));journal.command(words(4,1,0,0,0,0));
            journal.command(words(14,1,0));journal.command(words(6,1,0x0000ffff,1,0,0,16,16));journal.frame(1);
            journal.command(words(14,2,1));journal.command(words(6,1,0x00ff00ff,1,0,0,16,16));
            assertThrows(java.io.IOException.class,journal::close);
            byte[] original=Files.readAllBytes(job.source());job.lock().release();job.lease().close();
            recovery.recover();await(recovery,id,"READY");
            JSONObject status=recovery.status(id);assertEquals("RECOVERED_PREFIX",status.getString("integrity"));assertTrue(status.getLongValue("discardedBytes")>0);
            assertEquals(1,archived.get());assertArrayEquals(original,Files.readAllBytes(job.source()));
            assertTrue(Files.isRegularFile(job.directory().resolve("session.recovered.smrg")));
        } finally {recovery.stop();originalService.stop();}
    }
    @Test void failedInitializationKeepsSourceAndReportsTerminalAuditError() throws Exception {
        AtomicInteger archived=new AtomicInteger();
        VideoRecordingSink sink=new TestRecordingSink(directory){
            public void archive(String p,String s,Long u,Path v,LocalDateTime b,List<String> e){archived.incrementAndGet();}
        };
        RdpNativeRecordingService service=new RdpNativeRecordingService(properties(),sink);service.initialize();
        String id=UUID.randomUUID().toString();
        try {
            var job=legacyJob(service, id);
            // Simulate a partial INIT written before a disk/force failure.
            byte[] original={0x53,0x4d,0x52,0x47,1};Files.write(job.source(),original);
            service.finish(job,true);await(service,id,"AUDIT_ERROR");
            JSONObject status=service.status(id);
            assertEquals("RECOVERED_PREFIX",status.getString("integrity"));
            assertTrue(status.getBooleanValue("auditError"));assertEquals(0,archived.get());
            assertArrayEquals(original,Files.readAllBytes(job.source()));
            assertFalse(Files.exists(job.directory().resolve("session.mp4")));
        } finally {service.stop();}
    }
    private static RdpNativeRecordingService.Job legacyJob(RdpNativeRecordingService service, String id) throws Exception {
        var lease = service.beginProtocol(id, 1L);
        var manifest = service.status(id);
        manifest.remove("sourceFormat");
        manifest.put("fps", 15);
        manifest.put("bitrateKbps", 2000);
        manifest.put("encoder", "libx264");
        Files.writeString(lease.directory().resolve("job.json"), manifest.toJSONString());
        return new RdpNativeRecordingService.Job(lease.directory(), lease.directory().resolve("session.smrg"), lease.lease(), lease.lock());
    }
    private RdpProperties properties(){RdpProperties p=new RdpProperties();return p;}
    private static byte[] words(int... values){ByteBuffer b=ByteBuffer.allocate(values.length*4);for(int n:values)b.putInt(n);return b.array();}
    private static void await(RdpNativeRecordingService service,String id,String state)throws Exception {
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
        while(System.nanoTime()<deadline){if(state.equals(service.status(id).getString("state")))return;Thread.sleep(20);}
        fail("Expected "+state+": "+service.status(id));
    }
}
