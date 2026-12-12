package com.panora.gate.fortress.media;

import com.alibaba.fastjson2.JSONObject;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/** Each session receives its own copy. No global encoder or mutable shared settings. */
@Data
public class MediaSettings {
    public static final int ENCODER_THREADS = 1;
    private int width = 1920;
    private int height = 1080;
    private int framesPerSecond = 30;
    private int bitrateKbps = 12000;
    private int startupTimeoutSeconds = 15;
    private int shutdownTimeoutSeconds = 10;
    private int signalingTimeoutSeconds = 10;
    private int iceGatheringTimeoutSeconds = 10;
    private int recordingQueueCapacity = 64;
    private long recordingMaxBytes = 5L * 1024 * 1024 * 1024;
    private boolean externalFrames;
    private List<IceServer> iceServers = new ArrayList<>();

    public JSONObject command() {
        validate();
        JSONObject config = JSONObject.parseObject(JSONObject.toJSONString(this));
        config.put("type", "init");
        config.put("encoderThreads", ENCODER_THREADS);
        config.put("fps", framesPerSecond);
        config.put("iceTimeoutSeconds", iceGatheringTimeoutSeconds);
        return config;
    }

    public void validate() {
        validateFrameRate(framesPerSecond);
        range("bitrate-kbps", bitrateKbps, 128, 50000);
        range("startup-timeout-seconds", startupTimeoutSeconds, 1, 120);
        range("shutdown-timeout-seconds", shutdownTimeoutSeconds, 1, 120);
        range("signaling-timeout-seconds", signalingTimeoutSeconds, 1, 60);
        range("ice-gathering-timeout-seconds", iceGatheringTimeoutSeconds, 1, 60);
        range("recording-queue-capacity", recordingQueueCapacity, 1, 1024);
        if (recordingMaxBytes < 0) throw new IllegalArgumentException("video.recording-max-bytes must not be negative");
        if (iceServers == null) throw new IllegalArgumentException("video.ice-servers must not be null");
        for (IceServer server : iceServers) {
            if (server == null || server.urls == null || server.urls.isEmpty()
                    || server.urls.stream().anyMatch(url -> url == null || url.isBlank())) {
                throw new IllegalArgumentException("video.ice-servers requires nonempty URLs");
            }
        }
    }

    public static void validateVideoFormat(int width, int height, int fps) {
        range("width", width, 320, 4096);
        range("height", height, 200, 2160);
        validateFrameRate(fps);
        if ((width & 1) != 0 || (height & 1) != 0) {
            throw new IllegalArgumentException("视频分辨率的宽高必须为偶数");
        }
    }

    public static void validateFrameRate(int fps) {
        if (fps != 30 && fps != 60) {
            throw new IllegalArgumentException("video.frames-per-second must be 30 or 60");
        }
    }

    private static void range(String name, int value, int minimum, int maximum) {
        if (value < minimum || value > maximum) throw new IllegalArgumentException("video." + name
                + " must be " + minimum + ".." + maximum);
    }

    @Data
    public static class IceServer {
        private List<String> urls = new ArrayList<>();
        private String username = "";
        private String credential = "";
    }
}
