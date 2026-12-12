package com.panora.gate.fortress.audit.process;
import com.alibaba.fastjson2.JSONObject;
import java.io.IOException;
import java.nio.file.Path;
/** Process boundary for the upstream JNI recorder. */
public final class NativeRdpRecorder implements AutoCloseable {
    private final NativeAuditProcess process=new NativeAuditProcess();
    private final JSONObject command=new JSONObject();
    private final Runnable quota;
    private volatile long[] progress=new long[4];
    public static void load() throws IOException { NativeAuditProcess.load("rdp"); }
    public NativeRdpRecorder(Path source,Path output,int fps,int bitrate,String encoder,Runnable quota){
        this.quota=quota;command.put("action","encode");command.put("protocol","rdp");
        command.put("source",source.toString());command.put("output",output.toString());command.put("fps",fps);command.put("bitrate",bitrate);command.put("encoder",encoder);
    }
    public void run() throws IOException { progress=process.execute(command,quota,21600).getJSONArray("progress").toJavaObject(long[].class); }
    public long[] getProgress(){return progress.clone();}
    public void cancel(){process.cancel();}
    public static long[] verify(Path video,long frames) throws IOException {
        try(var worker=new NativeAuditProcess()){
            var command=new JSONObject();command.put("action","verify");command.put("protocol","rdp");command.put("video",video.toString());command.put("frames",frames);
            return worker.execute(command,()->{},21600).getJSONArray("verification").toJavaObject(long[].class);
        }
    }
    @Override public void close(){process.close();}
}
