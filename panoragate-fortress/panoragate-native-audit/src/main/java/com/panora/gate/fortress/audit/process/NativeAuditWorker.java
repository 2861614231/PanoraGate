package com.panora.gate.fortress.audit.process;

import com.alibaba.fastjson2.JSONObject;
import com.monitoring.fortress.audit.nativevideo.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;

/** No Spring context, database configuration, target credentials or network connection. */
public final class NativeAuditWorker {
    public static void main(String[] args) throws Exception {
        JSONObject command;
        try(var input=new DataInputStream(System.in)){command=JSONObject.parseObject(input.readUTF());}
        Path result=Path.of(command.getString("result"));var response=new JSONObject();
        try {
            String protocol=command.getString("protocol");
            if(!"rdp".equals(protocol)&&!"vnc".equals(protocol))throw new IOException("Invalid audit protocol");
            boolean rdp="rdp".equals(protocol);
            if(rdp)com.monitoring.fortress.audit.nativevideo.NativeRdpRecorder.load();else com.monitoring.fortress.audit.nativevideo.NativeVncRecorder.load();
            switch(command.getString("action")) {
                case "check" -> response.put("pid",ProcessHandle.current().pid());
                case "verify" -> response.put("verification",rdp?com.monitoring.fortress.audit.nativevideo.NativeRdpRecorder.verify(Path.of(command.getString("video")),command.getLongValue("frames")):
                        com.monitoring.fortress.audit.nativevideo.NativeVncRecorder.verify(Path.of(command.getString("video")),command.getLongValue("frames")));
                case "encode" -> {
                    Path source=Path.of(command.getString("source")),output=Path.of(command.getString("output"));
                    if(!source.toAbsolutePath().getParent().equals(output.toAbsolutePath().getParent()))throw new IOException("Invalid encoding location");
                    int fps=command.getIntValue("fps"),bitrate=command.getIntValue("bitrate");String encoder=command.getString("encoder");
                    if(rdp)try(var recorder=new com.monitoring.fortress.audit.nativevideo.NativeRdpRecorder(source,output,fps,bitrate,encoder)){recorder.run();response.put("progress",recorder.getProgress());}
                    else try(var recorder=new com.monitoring.fortress.audit.nativevideo.NativeVncRecorder(source,output,fps,bitrate,encoder)){recorder.run();response.put("progress",recorder.getProgress());}
                }
                default -> throw new IOException("Invalid audit command");
            }
            response.put("ok",true);
        }catch(Throwable failure){response.put("ok",false);String message=failure.getMessage();response.put("error",message==null?failure.getClass().getSimpleName():message.substring(0,Math.min(512,message.length())));}
        Files.writeString(result,response.toJSONString(),StandardCharsets.UTF_8,StandardOpenOption.WRITE,StandardOpenOption.TRUNCATE_EXISTING,LinkOption.NOFOLLOW_LINKS);
        if(!response.getBooleanValue("ok"))System.exit(1);
    }
}
