package com.panora.gate.fortress.protocol.vnc;

import org.junit.jupiter.api.Test;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class RfbStreamReaderTest {
    @Test void framesFragmentedRawCopyRreHextileZlibCursorAndResizeWithoutChangingPayloads() throws Exception {
        List<byte[]> expected=List.of(rect(0,0,2,2,0,new byte[16]),rect(0,0,1,1,1,new byte[4]),
                rect(0,0,2,2,2,new byte[8]),rect(0,0,2,2,5,new byte[]{2,0,0,0,0}),
                rect(0,0,2,2,6,new byte[]{0,0,0,2,1,2}),rect(0,0,1,1,-239,new byte[5]),rect(1,1,0,0,-232,new byte[0]),rect(0,0,4,4,-223,new byte[0]));
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();bytes.write(new byte[]{0,0,8});for(byte[] item:expected)bytes.write(item);
        InputStream fragmented=new FilterInputStream(new ByteArrayInputStream(bytes.toByteArray())){@Override public int read(byte[] b,int off,int len)throws IOException{return super.read(b,off,Math.min(1,len));}};
        RfbStreamReader reader=new RfbStreamReader(fragmented,2,2);List<byte[]> result=reader.readUpdate();
        assertEquals(expected.size(),result.size());for(int i=0;i<result.size();i++)assertArrayEquals(expected.get(i),result.get(i));assertEquals(4,reader.width());assertEquals(4,reader.height());
    }
    @Test void lastRectTerminatesUnknownCountAndMalformedLengthsAreRejected() throws Exception {
        var last=new RfbStreamReader(new ByteArrayInputStream(join(new byte[]{0,(byte)255,(byte)255},rect(0,0,0,0,-224,new byte[0]))),2,2);assertTrue(last.readUpdate().isEmpty());
        for(byte[] bad:List.of(rect(1,1,2,2,0,new byte[16]),rect(0,0,2,2,6,new byte[]{-1,-1,-1,-1}),rect(0,0,2,2,99,new byte[0]),rect(0,0,0,0,-223,new byte[0]),rect(0,0,2,2,0,new byte[3]))) {
            assertThrows(IOException.class,()->new RfbStreamReader(new ByteArrayInputStream(join(new byte[]{0,0,1},bad)),2,2).readUpdate());
        }
    }
    static byte[] rect(int x,int y,int w,int h,int encoding,byte[] payload){return ByteBuffer.allocate(12+payload.length).putShort((short)x).putShort((short)y).putShort((short)w).putShort((short)h).putInt(encoding).put(payload).array();}
    static byte[] join(byte[] a,byte[] b){return ByteBuffer.allocate(a.length+b.length).put(a).put(b).array();}
}
