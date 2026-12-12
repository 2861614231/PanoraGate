package com.panora.gate.fortress.audit.process;
import com.alibaba.fastjson2.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.io.IOException;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="fortress.audit.test-native",matches="true")
class NativeAuditProcessTest {
    @Test void encodesBothProtocolsAndKeepsPlayableFixturesForBrowserVerification() throws Exception {
        var directory=java.nio.file.Path.of("target","browser-fixtures").toAbsolutePath();java.nio.file.Files.createDirectories(directory);
        var rdp=directory.resolve("rdp.smrg");var vnc=directory.resolve("vnc.smvj");
        java.nio.file.Files.deleteIfExists(rdp);java.nio.file.Files.deleteIfExists(vnc);
        try(var journal=new com.monitoring.fortress.audit.nativevideo.RdpAuditJournal(rdp,16,16)){
            journal.command(words(14,1,0));
            journal.command(words(2,1,16,16,0x20));journal.command(words(4,1,0,0,0,0));
            journal.command(words(6,1,0x0000ff00,1,0,0,16,16));journal.frame(1);Thread.sleep(1100);
        }
        try(var journal=new com.monitoring.fortress.audit.nativevideo.VncAuditJournal(vnc,65536,16,16)){
            var rectangle=java.nio.ByteBuffer.allocate(12+16*16*4).putShort((short)0).putShort((short)0).putShort((short)16).putShort((short)16).putInt(0);
            for(int i=0;i<256;i++)rectangle.put(new byte[]{0,0,(byte)255,0});
            journal.offerFrame(java.util.List.of(rectangle.array()));Thread.sleep(1100);
        }
        try(var recorder=new NativeRdpRecorder(rdp,directory.resolve("rdp.mp4"),15,2000,"libx264",()->{})){
            recorder.run();assertEquals(2,recorder.getProgress()[3]);assertTrue(NativeRdpRecorder.verify(directory.resolve("rdp.mp4"),0)[0]>0);
        }
        try(var recorder=new NativeVncRecorder(vnc,directory.resolve("vnc.mp4"),15,2000,"libx264",()->{})){
            recorder.run();assertEquals(2,recorder.getProgress()[3]);assertTrue(NativeVncRecorder.verify(directory.resolve("vnc.mp4"),0)[0]>0);
        }
    }
    private static byte[] words(int... values){var bytes=java.nio.ByteBuffer.allocate(values.length*4);for(int value:values)bytes.putInt(value);return bytes.array();}
    @Test void librariesLoadInADifferentJvmAndWorkerExits() throws Exception {
        for(String protocol:new String[]{"rdp","vnc"})try(var worker=new NativeAuditProcess()){
            var command=new JSONObject();command.put("action","check");command.put("protocol",protocol);
            long pid=worker.execute(command,()->{},30).getLongValue("pid");
            assertNotEquals(ProcessHandle.current().pid(),pid);
            assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false));
        }
    }
    @Test void cancelledOrQuotaRejectedWorkCannotStart() {
        try(var worker=new NativeAuditProcess()){
            worker.cancel();var command=new JSONObject();command.put("action","check");command.put("protocol","vnc");
            assertThrows(IOException.class,()->worker.execute(command,()->{},30));
        }
        try(var worker=new NativeAuditProcess()){
            var command=new JSONObject();command.put("action","check");command.put("protocol","vnc");
            assertThrows(IOException.class,()->worker.execute(command,()->{throw new IllegalStateException("quota exhausted");},30));
        }
    }
}
