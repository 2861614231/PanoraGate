package com.monitoring.fortress.audit.nativevideo;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;
import java.util.zip.Deflater;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="fortress.audit.test-native",matches="true")
class NativeVncRecorderTest {
    @TempDir Path directory;
    @Test void allNegotiatedEncodingsProduceDecodableVideoWithUnicodePaths() throws Exception {
        Path folder=Files.createDirectory(directory.resolve("录像-🖥"));Path source=folder.resolve("源.smvj"),video=folder.resolve("录像.mp4");
        List<byte[]> rectangles=new ArrayList<>();
        byte[] red={0,0,(byte)255,0},blue={(byte)255,0,0,0};
        rectangles.add(rect(0,0,16,16,0,repeat(red,256)));
        rectangles.add(rect(1,1,15,15,1,new byte[]{0,0,0,0}));
        rectangles.add(rect(0,0,16,16,2,ByteBuffer.allocate(20).putInt(1).put(blue).put(red).putShort((short)4).putShort((short)4).putShort((short)8).putShort((short)8).array()));
        rectangles.add(rect(0,0,16,16,5,VncAuditJournalTest.concat(new byte[]{14},red,blue,new byte[]{1,0x44,0x77})));
        Deflater zip=new Deflater();
        try { for(byte[] color:new byte[][]{blue,red}) {byte[] compressed=compress(zip,repeat(color,256));rectangles.add(rect(0,0,16,16,6,VncAuditJournalTest.concat(ByteBuffer.allocate(4).putInt(compressed.length).array(),compressed)));} }
        finally{zip.end();}
        rectangles.add(rect(0,0,1,1,-239,VncAuditJournalTest.concat(blue,new byte[]{(byte)128})));
        rectangles.add(rect(8,8,0,0,-232,new byte[0]));
        rectangles.add(rect(0,0,18,14,-223,new byte[0]));
        rectangles.add(rect(0,0,18,14,0,repeat(red,252)));
        try(OutputStream output=Files.newOutputStream(source)) {
            long seq=1;output.write(VncAuditJournal.packet(1,seq++,0,ByteBuffer.allocate(8).putInt(16).putInt(16).array()));
            for(int i=0;i<rectangles.size();i++){output.write(VncAuditJournal.packet(2,seq++,i*100000L,rectangles.get(i)));output.write(VncAuditJournal.packet(3,seq++,i*100000L,new byte[0]));}
            output.write(VncAuditJournal.packet(5,seq,1000000,new byte[0]));
        }
        try(NativeVncRecorder task=new NativeVncRecorder(source,video,10,1000,"libx264")) {
            task.run();assertEquals(2,task.getProgress()[3]);assertEquals(10,task.getProgress()[2]);
        }
        long[] verified=NativeVncRecorder.verify(video,10);assertEquals(18,verified[2]);assertEquals(16,verified[3]);assertEquals(900_000,verified[1]);assertEquals(1_000_000,verified[4]);
        String ffmpeg=System.getProperty("fortress.audit.test-ffmpeg","");
        if(!ffmpeg.isBlank()) {
            Path rgb=folder.resolve("decoded.rgb");
            Process decode=new ProcessBuilder(ffmpeg,"-v","error","-i",video.toString(),"-vsync","0","-f","rawvideo","-pix_fmt","rgb24","-y",rgb.toString()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
            assertTrue(decode.waitFor(10,java.util.concurrent.TimeUnit.SECONDS));assertEquals(0,decode.exitValue());
            byte[] pixels=Files.readAllBytes(rgb);assertEquals(18*16*3*10,pixels.length);
            assertRgb(pixels,0,0,0,255,0,0);assertRgb(pixels,2,0,0,0,0,255);
            assertRgb(pixels,3,6,6,0,0,255);assertRgb(pixels,4,0,0,0,0,255);
            assertRgb(pixels,9,12,10,255,0,0);assertRgb(pixels,9,12,15,0,0,0);
        }
        assertThrows(IOException.class,()->NativeVncRecorder.verify(video,11));
        byte[] corrupt=Files.readAllBytes(source);corrupt[corrupt.length-1]^=1;Files.write(source,corrupt);
        try(NativeVncRecorder task=new NativeVncRecorder(source,folder.resolve("bad.mp4"),10,1000,"libx264")){assertThrows(IOException.class,task::run);}
    }
    @Test void cancellationAndClosedHandlesDoNotCrashJvm() throws Exception {
        Path source=directory.resolve("cancel.smvj");try(VncAuditJournal journal=new VncAuditJournal(source,4096,16,16)){journal.offerFrame(List.of());}
        NativeVncRecorder task=new NativeVncRecorder(source,directory.resolve("cancel.mp4"),10,1000,"libx264");task.cancel();assertThrows(IOException.class,task::run);assertEquals(4,task.getProgress()[3]);task.close();task.close();assertThrows(IllegalStateException.class,task::getProgress);
    }
    static byte[] rect(int x,int y,int w,int h,int encoding,byte[] pixels){return ByteBuffer.allocate(12+pixels.length).putShort((short)x).putShort((short)y).putShort((short)w).putShort((short)h).putInt(encoding).put(pixels).array();}
    static byte[] repeat(byte[] pixel,int count){byte[] data=new byte[pixel.length*count];for(int i=0;i<count;i++)System.arraycopy(pixel,0,data,i*pixel.length,pixel.length);return data;}
    static byte[] compress(Deflater zip,byte[] data){zip.setInput(data);ByteArrayOutputStream result=new ByteArrayOutputStream();byte[] buffer=new byte[4096];int n;do{n=zip.deflate(buffer,0,buffer.length,Deflater.SYNC_FLUSH);result.write(buffer,0,n);}while(n==buffer.length);return result.toByteArray();}
    static void assertRgb(byte[] pixels,int frame,int x,int y,int r,int g,int b){int offset=((frame*16+y)*18+x)*3;int[] expected={r,g,b};for(int c=0;c<3;c++)assertTrue(Math.abs(Byte.toUnsignedInt(pixels[offset+c])-expected[c])<25,"Decoded pixel mismatch at frame "+frame+", channel "+c);}
}
