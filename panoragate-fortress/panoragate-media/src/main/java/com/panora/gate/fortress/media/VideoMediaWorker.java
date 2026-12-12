package com.panora.gate.fortress.media;

import com.alibaba.fastjson2.JSONObject;
import dev.onvoid.webrtc.*;
import dev.onvoid.webrtc.media.MediaType;
import dev.onvoid.webrtc.media.audio.AudioDeviceModule;
import dev.onvoid.webrtc.media.audio.AudioLayer;
import dev.onvoid.webrtc.media.video.VideoDesktopSource;
import dev.onvoid.webrtc.media.video.VideoTrack;
import dev.onvoid.webrtc.media.video.CustomVideoSource;
import dev.onvoid.webrtc.media.video.VideoTrackSource;
import dev.onvoid.webrtc.media.video.desktop.DesktopCapturer;
import dev.onvoid.webrtc.media.video.desktop.DesktopSource;
import dev.onvoid.webrtc.media.video.desktop.ScreenCapturer;
import dev.onvoid.webrtc.media.video.desktop.WindowCapturer;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** 独立 JVM：libwebrtc 原生采集，libx264 ultrafast 编码，MP4 复用同一编码帧。 */
public final class VideoMediaWorker implements AutoCloseable, PeerConnectionObserver,
        RTCDataChannelObserver {
    private static java.io.PrintStream events;
    private final boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("windows");
    private final CompletableFuture<Void> gathered = new CompletableFuture<>();
    private final AtomicBoolean opened = new AtomicBoolean();
    private final AtomicBoolean closing = new AtomicBoolean();
    private final AtomicBoolean recordingFailed = new AtomicBoolean();
    private final AtomicBoolean statsRequestPending = new AtomicBoolean();
    private AudioDeviceModule audioDeviceModule;
    private PeerConnectionFactory factory;
    private VideoDesktopSource source;
    private CustomVideoSource externalSource;
    private ExternalVideoFrames externalFrames;
    private boolean external;
    private VideoTrack track;
    private RTCPeerConnection peer;
    private RTCRtpSender sender;
    private volatile ScheduledExecutorService statsScheduler;
    private volatile StatsSnapshot previousStats;
    private volatile RTCDataChannel control;
    private H264Mp4Recorder recorder;
    private X264VideoEncoderFactory encoderFactory;
    private boolean mediaPrepared;
    private boolean capturing;
    private boolean mediaFinished;
    private boolean recordingComplete;
    private int timeout;
    private int signalingTimeout;
    private int windowTimeout;
    private volatile int fps;
    private int bitrate;

    public static List<String> javaCommand() {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name", "").startsWith("Windows") ? "java.exe" : "java").toString());
        for (String key : List.of("java.io.tmpdir", "org.bytedeco.javacpp.cachedir")) {
            String value = System.getProperty(key);
            if (value != null) command.add("-D" + key + "=" + value);
        }
        // ZIP 布局的 Spring Boot 使用同一 PropertiesLauncher，仅覆盖入口，不启动 Spring。
        boolean boot = VideoMediaWorker.class.getClassLoader().getClass().getName().contains("Launched");
        if (boot) {
            command.add("-Dloader.main=" + VideoMediaWorker.class.getName());
            for (String key : List.of("loader.path", "loader.home")) {
                String value = System.getProperty(key);
                if (value != null) command.add("-D" + key + "=" + value);
            }
        }
        command.add("-cp");
        command.add(System.getProperty("java.class.path"));
        command.add(boot ? "org.springframework.boot.loader.launch.PropertiesLauncher"
                : VideoMediaWorker.class.getName());
        return command;
    }

    public static void main(String[] args) throws Exception {
        events = new java.io.PrintStream(System.out, true, StandardCharsets.UTF_8);
        // Keep dependency loggers off the structured parent-process protocol.
        System.setOut(System.err);
        try (VideoMediaWorker worker = new VideoMediaWorker();
             DataInputStream input = new DataInputStream(new BufferedInputStream(System.in))) {
            MediaPipe.Message message;
            while ((message = MediaPipe.read(input)) != null) {
                if (message.frame() != null) {
                    if (worker.externalFrames == null) throw new IllegalStateException("外部视频尚未启动");
                    worker.externalFrames.submit(message.frame());
                    continue;
                }
                JSONObject command = message.command();
                if ("close".equals(command.getString("type"))) break;
                worker.command(command);
            }
        } catch (Throwable failure) {
            emitFailure(failure);
            System.exit(1);
        }
    }

    private void command(JSONObject command) throws Exception {
        switch (command.getString("type")) {
            case "init" -> initialize(command);
            case "offer" -> acceptOffer(command.getString("sdp"));
            case "start-media" -> prepareMedia(command.getString("recordingPath"));
            case "select-window" -> selectWindow(command.getString("title"));
            case "configure-video" -> configureVideo(command);
            case "stop-media" -> emit("media-stopped", "recorded", finishMedia());
            case "send" -> send(command.getString("payload"));
            default -> throw new IllegalArgumentException("未知原生媒体命令");
        }
    }

    private void initialize(JSONObject config) {
        if (factory != null) throw new IllegalStateException("媒体进程已初始化");
        fps = config.get("fps") == null ? 30 : config.getBigDecimal("fps").intValueExact();
        MediaSettings.validateFrameRate(fps);
        bitrate = bounded(config, "bitrateKbps", 4000, 128, 50000) * 1000;
        timeout = bounded(config, "iceTimeoutSeconds", 10, 1, 60);
        signalingTimeout = bounded(config, "signalingTimeoutSeconds", 10, 1, 60);
        windowTimeout = Math.max(1, bounded(config, "startupTimeoutSeconds", 15, 1, 120) - 1);
        external = config.getBooleanValue("externalFrames");
        // This session only publishes video and control data; do not initialize a host audio device.
        audioDeviceModule = new AudioDeviceModule(AudioLayer.kDummyAudio);
        recorder = new H264Mp4Recorder(this::mediaFailure,
                bounded(config, "recordingQueueCapacity", 64, 1, 1024),
                config.getLongValue("recordingMaxBytes"));
        encoderFactory = new X264VideoEncoderFactory(recorder, this::mediaFailure);
        factory = PeerConnectionFactory.builder().setAudioDeviceModule(audioDeviceModule)
                .setVideoEncoderFactory(encoderFactory)
                .build();
        VideoTrackSource videoSource;
        if (external) {
            externalSource = new CustomVideoSource();
            videoSource = externalSource;
        } else {
            source = new VideoDesktopSource();
            source.setFrameRate(fps);
            source.setMaxFrameSize(bounded(config, "width", 1280, 320, 4096),
                    bounded(config, "height", 720, 200, 2160));
            videoSource = source;
        }
        track = factory.createVideoTrack("desktop-video", videoSource);
        RTCConfiguration settings = new RTCConfiguration();
        if (config.getJSONArray("iceServers") != null) {
            for (Object item : config.getJSONArray("iceServers")) {
                JSONObject value = (JSONObject) item;
                RTCIceServer server = new RTCIceServer();
                server.urls = value.getJSONArray("urls").toJavaList(String.class);
                server.username = value.getString("username");
                server.password = value.getString("credential");
                settings.iceServers.add(server);
            }
        }
        peer = factory.createPeerConnection(settings, this);
        if (peer == null) throw new IllegalStateException("无法创建原生 WebRTC PeerConnection");
        sender = peer.addTrack(track, List.of("browser-stream"));
        if (sender == null) throw new IllegalStateException("无法创建原生视频发送端");
        if (!external && !windows) {
            try (CaptureSources screens = new CaptureSources(new ScreenCapturer())) {
                List<DesktopSource> values = screens.capturer.getDesktopSources();
                if (values.size() != 1) throw new IllegalStateException("会话显示应只有一个独立 Xvfb 屏幕");
                source.setSourceId(values.get(0).id, false);
            }
            emit("ready", "display", System.getenv("DISPLAY"), "xauthority", System.getenv("XAUTHORITY"));
        } else {
            emit("ready");
        }
    }

    private void acceptOffer(String sdp) throws Exception {
        if (!hasH264Video(sdp)) throw new IllegalArgumentException("客户端浏览器未提供 H.264 视频能力，请使用支持 H.264 的 Chrome/Edge");
        CompletableFuture<Void> remote = new CompletableFuture<>();
        peer.setRemoteDescription(new RTCSessionDescription(RTCSdpType.OFFER, sdp), observer(remote));
        remote.get(signalingTimeout, TimeUnit.SECONDS);
        List<RTCRtpCodecCapability> h264 = factory.getRtpSenderCapabilities(MediaType.VIDEO).getCodecs().stream()
                .filter(codec -> "video/H264".equalsIgnoreCase(codec.getMimeType())).toList();
        if (h264.isEmpty()) throw new IllegalStateException("未注册 libx264 H.264 编码器");
        for (RTCRtpTransceiver transceiver : peer.getTransceivers()) {
            try { transceiver.setCodecPreferences(h264); } finally { transceiver.dispose(); }
        }
        CompletableFuture<RTCSessionDescription> answer = new CompletableFuture<>();
        peer.createAnswer(new RTCAnswerOptions(), new CreateSessionDescriptionObserver() {
            @Override public void onSuccess(RTCSessionDescription description) { answer.complete(description); }
            @Override public void onFailure(String ignored) {
                answer.completeExceptionally(new IllegalStateException("原生 WebRTC 创建 Answer 失败"));
            }
        });
        CompletableFuture<Void> local = new CompletableFuture<>();
        RTCSessionDescription negotiated = answer.get(signalingTimeout, TimeUnit.SECONDS);
        if (!hasH264Video(negotiated.sdp)) {
            throw new IllegalArgumentException("客户端没有兼容的 H.264 constrained-baseline/packetization-mode=1 视频能力");
        }
        peer.setLocalDescription(negotiated, observer(local));
        local.get(signalingTimeout, TimeUnit.SECONDS);
        if (peer.getIceGatheringState() != RTCIceGatheringState.COMPLETE) gathered.get(timeout, TimeUnit.SECONDS);
        RTCSessionDescription description = peer.getLocalDescription();
        if (description == null) throw new IllegalStateException("原生 WebRTC 未返回本地 SDP");
        emit("answer", "sdp", description.sdp);
    }

    private void prepareMedia(String path) throws Exception {
        if (mediaPrepared) throw new IllegalStateException("原生采集已准备");
        mediaPrepared = true;
        RTCRtpSendParameters parameters = sender.getParameters();
        parameters.degradationPreference = RTCDegradationPreference.MAINTAIN_RESOLUTION;
        for (RTCRtpEncodingParameters encoding : parameters.encodings) {
            encoding.maxBitrate = bitrate;
            encoding.maxFramerate = (double) fps;
        }
        sender.setParameters(parameters);
        if (path != null) {
            recorder.start(Path.of(path));
        }
        if (external) {
            externalFrames = new ExternalVideoFrames(externalSource, fps, this::mediaFailure);
            sender.generateKeyFrame();
            startStatsSampling();
        } else if (!windows) startCapture();
        emit("media-started", "codec", "H264", "encoder", X264VideoEncoderFactory.IMPLEMENTATION,
                "encoderThreads", MediaSettings.ENCODER_THREADS);
    }

    private void configureVideo(JSONObject command) throws Exception {
        if (external || !mediaPrepared || mediaFinished) {
            throw new IllegalStateException("桌面视频尚未准备或已结束");
        }
        int width = command.getIntValue("width");
        int height = command.getIntValue("height");
        int requestedFps = command.getBigDecimal("framesPerSecond").intValueExact();
        MediaSettings.validateVideoFormat(width, height, requestedFps);
        boolean resume = capturing;
        if (resume) { source.stop(); capturing = false; }
        source.setMaxFrameSize(width, height);
        source.setFrameRate(requestedFps);
        RTCRtpSendParameters parameters = sender.getParameters();
        for (RTCRtpEncodingParameters encoding : parameters.encodings) {
            encoding.maxFramerate = (double) requestedFps;
        }
        sender.setParameters(parameters);
        fps = requestedFps;
        if (resume) startCapture();
        emit("video-configured");
    }

    private void selectWindow(String title) throws Exception {
        if (external) throw new IllegalStateException("外部视频不采集桌面窗口");
        if (!mediaPrepared || mediaFinished) throw new IllegalStateException("原生采集尚未准备或已结束");
        if (windows) {
            if (title == null || !title.startsWith("fortress-capture-")) {
                throw new IllegalArgumentException("缺少本次浏览器窗口标识");
            }
            if (capturing) { source.stop(); capturing = false; }
            try (CaptureSources windows = new CaptureSources(new WindowCapturer())) {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(windowTimeout);
                DesktopSource selected = null;
                while (System.nanoTime() < deadline) {
                    List<DesktopSource> matches = windows.capturer.getDesktopSources().stream()
                            .filter(value -> value.title != null && value.title.contains(title)).toList();
                    if (matches.size() > 1) throw new IllegalStateException("受控浏览器窗口标识不唯一");
                    if (matches.size() == 1) { selected = matches.get(0); break; }
                    Thread.sleep(50);
                }
                if (selected == null) throw new IllegalStateException("未找到本次受控浏览器窗口；Windows 需要交互桌面");
                source.setSourceId(selected.id, true);
            }
            startCapture();
        }
        emit("window-selected");
    }

    private void startCapture() throws Exception {
        source.start();
        capturing = true;
        sender.generateKeyFrame();
        startStatsSampling();
    }

    private void startStatsSampling() {
        if (statsScheduler != null) return;
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().daemon(true).name("browser-webrtc-stats").factory());
        statsScheduler = scheduler;
        scheduler.scheduleAtFixedRate(this::collectStats, 5, 5, TimeUnit.SECONDS);
    }

    private void collectStats() {
        if (closing.get() || peer == null || !statsRequestPending.compareAndSet(false, true)) return;
        try {
            peer.getStats(report -> {
                ScheduledExecutorService scheduler = statsScheduler;
                if (scheduler == null || scheduler.isShutdown()) {
                    statsRequestPending.set(false);
                    return;
                }
                try {
                    scheduler.execute(() -> {
                        try {
                            emitPerformanceStats(report);
                        } catch (RuntimeException e) {
                            emit("stats-error", "message", e.getMessage());
                        } finally {
                            statsRequestPending.set(false);
                        }
                    });
                } catch (RuntimeException e) {
                    statsRequestPending.set(false);
                }
            });
        } catch (RuntimeException e) {
            statsRequestPending.set(false);
            emit("stats-error", "message", e.getMessage());
        }
    }

    private void emitPerformanceStats(RTCStatsReport report) {
        RTCStats sourceStats = null;
        RTCStats outboundStats = null;
        RTCStats remoteInboundStats = null;
        RTCStats candidateStats = null;
        for (RTCStats stat : report.getStats().values()) {
            Map<String, Object> attributes = stat.getAttributes();
            if (stat.getType() == RTCStatsType.MEDIA_SOURCE && isVideo(attributes)) {
                sourceStats = stat;
            } else if (stat.getType() == RTCStatsType.OUTBOUND_RTP && isVideo(attributes)) {
                outboundStats = stat;
            } else if (stat.getType() == RTCStatsType.REMOTE_INBOUND_RTP && isVideo(attributes)) {
                remoteInboundStats = stat;
            } else if (stat.getType() == RTCStatsType.CANDIDATE_PAIR
                    && "succeeded".equals(attributes.get("state"))
                    && Boolean.TRUE.equals(attributes.get("nominated"))) {
                candidateStats = stat;
            }
        }

        Map<String, Object> source = sourceStats == null ? Map.of() : sourceStats.getAttributes();
        Map<String, Object> outbound = outboundStats == null ? Map.of() : outboundStats.getAttributes();
        Map<String, Object> remoteInbound = remoteInboundStats == null ? Map.of() : remoteInboundStats.getAttributes();
        Map<String, Object> candidate = candidateStats == null ? Map.of() : candidateStats.getAttributes();
        long now = System.nanoTime();
        StatsSnapshot current = new StatsSnapshot(now,
                longValue(outbound.get("framesEncoded")),
                doubleValue(outbound.get("totalEncodeTime")),
                longValue(outbound.get("bytesSent")));
        StatsSnapshot previous = previousStats;
        previousStats = current;

        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("configuredFps", fps);
        metrics.put("encoder", outbound.getOrDefault("encoderImplementation", X264VideoEncoderFactory.IMPLEMENTATION));
        metrics.put("encoderThreads", MediaSettings.ENCODER_THREADS);
        metrics.put("captureFps", doubleValue(source.get("framesPerSecond")));
        metrics.put("captureWidth", longValue(source.get("width")));
        metrics.put("captureHeight", longValue(source.get("height")));
        metrics.put("encodedWidth", longValue(outbound.get("frameWidth")));
        metrics.put("encodedHeight", longValue(outbound.get("frameHeight")));
        metrics.put("framesEncoded", current.framesEncoded());
        metrics.put("bytesSent", current.bytesSent());
        metrics.put("encodedFps", rate(current.framesEncoded(), previous == null ? null : previous.framesEncoded(),
                previous == null ? 0 : now - previous.sampledAtNanos()));
        metrics.put("avgEncodeMs", averageEncodeMillis(current, previous));
        metrics.put("qualityLimitationReason", outbound.get("qualityLimitationReason"));
        metrics.put("targetBitrateKbps", scaledKbps(doubleValue(outbound.get("targetBitrate"))));
        metrics.put("sendKbps", rate(current.bytesSent(), previous == null ? null : previous.bytesSent(),
                previous == null ? 0 : now - previous.sampledAtNanos(), 8.0 / 1000.0));
        Double rttSeconds = doubleValue(candidate.get("currentRoundTripTime"));
        if (rttSeconds == null) rttSeconds = doubleValue(remoteInbound.get("roundTripTime"));
        metrics.put("rttMs", scaled(rttSeconds, 1000));
        metrics.put("packetsLost", longValue(remoteInbound.get("packetsLost")));
        metrics.put("fractionLost", doubleValue(remoteInbound.get("fractionLost")));
        metrics.put("availableOutgoingKbps", scaledKbps(doubleValue(candidate.get("availableOutgoingBitrate"))));
        emit("stats", "metrics", metrics);
    }

    private static boolean isVideo(Map<String, Object> attributes) {
        Object kind = attributes.get("kind");
        if (kind == null) kind = attributes.get("mediaType");
        return "video".equalsIgnoreCase(String.valueOf(kind));
    }

    private static Long longValue(Object value) {
        return value instanceof Number number ? number.longValue() : null;
    }

    private static Double doubleValue(Object value) {
        return value instanceof Number number ? number.doubleValue() : null;
    }

    private static Double scaled(Double value, double factor) {
        return value == null ? null : value * factor;
    }

    private static Double scaledKbps(Double value) {
        return scaled(value, 1.0 / 1000.0);
    }

    private static Double rate(Long current, Long previous, long elapsedNanos) {
        return rate(current, previous, elapsedNanos, 1.0);
    }

    private static Double rate(Long current, Long previous, long elapsedNanos, double factor) {
        if (current == null || previous == null || elapsedNanos <= 0 || current < previous) return null;
        return (current - previous) * factor * TimeUnit.SECONDS.toNanos(1) / elapsedNanos;
    }

    private static Double averageEncodeMillis(StatsSnapshot current, StatsSnapshot previous) {
        if (current.framesEncoded() == null || current.totalEncodeTimeSeconds() == null || previous == null
                || previous.framesEncoded() == null || previous.totalEncodeTimeSeconds() == null) return null;
        long encodedFrames = current.framesEncoded() - previous.framesEncoded();
        double encodeSeconds = current.totalEncodeTimeSeconds() - previous.totalEncodeTimeSeconds();
        if (encodedFrames <= 0 || encodeSeconds < 0) return null;
        return encodeSeconds * 1000.0 / encodedFrames;
    }

    private record StatsSnapshot(long sampledAtNanos, Long framesEncoded,
                                 Double totalEncodeTimeSeconds, Long bytesSent) { }

    private void stopStatsSampling() {
        ScheduledExecutorService scheduler = statsScheduler;
        statsScheduler = null;
        if (scheduler != null) scheduler.shutdownNow();
    }

    private boolean finishMedia() throws Exception {
        if (mediaFinished) return recordingComplete;
        mediaFinished = true;
        if (capturing) { source.stop(); capturing = false; }
        if (externalFrames != null) { externalFrames.close(); externalFrames = null; }
        if (encoderFactory != null) encoderFactory.stopEncoding();
        stopStatsSampling();
        boolean recorded = false;
        if (recorder != null) recorded = recorder.finish();
        recordingComplete = recorded && !recordingFailed.get();
        return recordingComplete;
    }

    private synchronized void send(String payload) throws Exception {
        if (control == null || control.getState() != RTCDataChannelState.OPEN) {
            throw new IllegalStateException("原生控制通道已关闭");
        }
        control.send(new RTCDataChannelBuffer(ByteBuffer.wrap(payload.getBytes(StandardCharsets.UTF_8)), false));
    }

    @Override public void onIceCandidate(RTCIceCandidate ignored) { }
    @Override public void onIceGatheringChange(RTCIceGatheringState state) {
        if (state == RTCIceGatheringState.COMPLETE) gathered.complete(null);
    }
    @Override public void onConnectionChange(RTCPeerConnectionState state) {
        if (!closing.get() && (state == RTCPeerConnectionState.FAILED || state == RTCPeerConnectionState.DISCONNECTED)) {
            emit("closed");
        }
    }
    @Override public synchronized void onDataChannel(RTCDataChannel channel) {
        if (!"control".equals(channel.getLabel()) || control != null || closing.get()) {
            channel.close(); channel.dispose(); return;
        }
        control = channel;
        channel.registerObserver(this);
        onStateChange();
    }
    @Override public void onBufferedAmountChange(long ignored) { }
    @Override public synchronized void onStateChange() {
        if (control == null || closing.get()) return;
        if (control.getState() == RTCDataChannelState.OPEN && opened.compareAndSet(false, true)) emit("open");
        else if (control.getState() == RTCDataChannelState.CLOSED) emit("closed");
    }
    @Override public void onMessage(RTCDataChannelBuffer buffer) {
        ByteBuffer data = buffer.data.duplicate();
        if (data.remaining() > 65536) { emit("error", "message", "原生控制消息超出大小限制"); return; }
        byte[] bytes = new byte[data.remaining()];
        data.get(bytes);
        emit("message", "payload", new String(bytes, StandardCharsets.UTF_8));
    }

    @Override public void close() throws Exception {
        if (!closing.compareAndSet(false, true)) return;
        // 一个资源清理失败也要继续释放其余资源，保留首个异常供主服务诊断。
        Throwable failure = null;
        for (AutoCloseable cleanup : List.<AutoCloseable>of(
                () -> stopStatsSampling(),
                () -> finishMedia(),
                () -> { if (control != null) { control.unregisterObserver(); control.close(); control.dispose(); } },
                () -> { if (sender != null) sender.replaceTrack(null); },
                () -> { if (sender != null) sender.dispose(); },
                () -> { if (peer != null) peer.close(); },
                () -> { if (track != null) track.dispose(); },
                () -> { if (source != null) source.dispose(); },
                () -> { if (externalSource != null) externalSource.dispose(); },
                () -> { if (factory != null) factory.dispose(); },
                () -> { if (audioDeviceModule != null) audioDeviceModule.dispose(); })) {
            try { cleanup.close(); }
            catch (Throwable error) { if (failure == null) failure = error; else failure.addSuppressed(error); }
        }
        if (failure instanceof Exception exception) throw exception;
        if (failure instanceof Error error) throw error;
    }

    private static SetSessionDescriptionObserver observer(CompletableFuture<Void> future) {
        return new SetSessionDescriptionObserver() {
            @Override public void onSuccess() { future.complete(null); }
            @Override public void onFailure(String ignored) {
                future.completeExceptionally(new IllegalStateException("原生 WebRTC 设置 SDP 失败"));
            }
        };
    }
    private void mediaFailure(Throwable failure) {
        if (recordingFailed.compareAndSet(false, true)) {
            emitFailure(new IllegalStateException("H.264 编码/录像失败，停止会话", failure));
        }
    }
    private static int bounded(JSONObject config, String name, int fallback, int min, int max) {
        int value = config.containsKey(name) ? config.getIntValue(name) : fallback;
        if (value < min || value > max) throw new IllegalArgumentException("原生采集参数无效: " + name);
        return value;
    }
    static boolean hasH264Video(String sdp) {
        boolean video = false;
        for (String line : sdp.split("\\r?\\n")) {
            if (line.startsWith("m=")) video = line.startsWith("m=video ") && !line.startsWith("m=video 0 ");
            if (video && line.matches("(?i)a=rtpmap:\\d+ H264/90000(?:\\s.*)?")) return true;
        }
        return false;
    }
    private static synchronized void emit(String type, Object... pairs) {
        JSONObject event = new JSONObject();
        event.put("type", type);
        for (int i = 0; i < pairs.length; i += 2) event.put((String) pairs[i], pairs[i + 1]);
        events.println(event.toJSONString());
        events.flush();
    }
    private static void emitFailure(Throwable failure) {
        StringBuilder detail = new StringBuilder("Java/libwebrtc 媒体进程失败: ");
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            detail.append(cause.getClass().getName());
            if (!(cause instanceof com.alibaba.fastjson2.JSONException)) {
                detail.append(": ").append(mediaDetail(cause.getMessage()));
            }
            for (StackTraceElement frame : cause.getStackTrace()) detail.append("\n  at ").append(frame);
            detail.append("\n");
        }
        emit("error", "message", detail.toString());
    }
    private static String mediaDetail(String message) {
        if (message == null) return "无详细信息";
        String value = message.replaceAll("(?i)(ice-pwd|credential|password)\\s*[:=]\\s*\\S+", "$1=[redacted]");
        return value.substring(0, Math.min(value.length(), 8192));
    }
    private record CaptureSources(DesktopCapturer capturer) implements AutoCloseable {
        @Override public void close() { capturer.dispose(); }
    }
}
