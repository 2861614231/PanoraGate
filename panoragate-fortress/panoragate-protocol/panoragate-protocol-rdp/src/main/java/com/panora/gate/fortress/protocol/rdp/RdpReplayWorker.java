package com.panora.gate.fortress.protocol.rdp;

import com.alibaba.fastjson2.JSONObject;
import com.monitoring.fortress.audit.nativevideo.NativeRdpLiveRecorder;
import com.monitoring.fortress.audit.nativevideo.NativeRdpRecorder;
import com.panora.gate.fortress.audit.process.NativeAuditProcess;

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Native decoding and MP4 encoding stay outside the service JVM. No Spring context or target connection. */
public final class RdpReplayWorker {
    private RdpReplayWorker() { }

    static NativeAuditProcess process() { return new NativeAuditProcess(RdpReplayWorker.class); }

    public static void main(String[] args) throws IOException {
        JSONObject request;
        try (var stdin = new DataInputStream(System.in)) { request = JSONObject.parseObject(stdin.readUTF()); }
        var response = new JSONObject();
        try {
            String executable = request.getString("executable");
            switch (request.getString("action")) {
                case "check" -> {
                    try (var runtime = RdpReplayRuntime.resolve(executable);
                         var recorder = new NativeRdpLiveRecorder(32, 32)) {
                        RdpProtocolTranscoder.requireFeature(runtime);
                        recorder.output();
                    }
                }
                case "encode" -> {
                    Path source = Path.of(request.getString("source")).toAbsolutePath().normalize();
                    Path video = Path.of(request.getString("video")).toAbsolutePath().normalize();
                    if (!source.getParent().equals(video.getParent()) || !Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS))
                        throw new IOException("Invalid RDP replay location");
                    var audit = RdpProtocolRecording.inspect(source);
                    if (!audit.contentSha256().equals(request.getString("sha256"))
                            || audit.retainedBytes() != request.getLongValue("retainedBytes")
                            || audit.complete() != request.getBooleanValue("complete")
                            || audit.durationNanos() != request.getLongValue("durationNanos"))
                        throw new IOException("RDP recording source changed before replay");
                    var result = new RdpProtocolTranscoder().transcode(source, video, audit, executable);
                    response.put("verification", result.verification());
                    response.put("incompleteGraphicsTail", result.incompleteGraphicsTail());
                }
                case "verify" -> response.put("verification", NativeRdpRecorder.verifyFixedRate(
                        Path.of(request.getString("video")), request.getLongValue("frames")));
                default -> throw new IOException("Invalid RDP replay command");
            }
            response.put("ok", true);
        } catch (Throwable error) {
            response.put("ok", false);
            String message = error.getMessage();
            response.put("error", message == null ? error.getClass().getSimpleName() : message.substring(0, Math.min(512, message.length())));
        }
        Files.writeString(Path.of(request.getString("result")), response.toJSONString(), StandardCharsets.UTF_8,
                StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS);
        if (!response.getBooleanValue("ok")) System.exit(1);
    }
}
