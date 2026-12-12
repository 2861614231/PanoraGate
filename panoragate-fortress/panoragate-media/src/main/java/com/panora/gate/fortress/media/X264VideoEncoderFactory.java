package com.panora.gate.fortress.media;

import dev.onvoid.webrtc.media.video.codec.VideoCodecInfo;
import dev.onvoid.webrtc.media.video.codec.VideoEncoder;
import dev.onvoid.webrtc.media.video.codec.VideoEncoderFactory;

import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.function.Consumer;

import static org.bytedeco.ffmpeg.global.avcodec.avcodec_find_encoder_by_name;
import static org.bytedeco.ffmpeg.global.avutil.AV_LOG_ERROR;
import static org.bytedeco.ffmpeg.global.avutil.av_log_set_level;

/** Only advertises the encoder actually used; never falls back to OpenH264/VP8. */
final class X264VideoEncoderFactory implements VideoEncoderFactory {
    static final String IMPLEMENTATION = "libx264 ultrafast/zerolatency";
    private final H264Mp4Recorder recorder;
    private final Consumer<Throwable> failureHandler;
    private final List<X264VideoEncoder> encoders = new ArrayList<>();
    private boolean stopped;

    X264VideoEncoderFactory(H264Mp4Recorder recorder, Consumer<Throwable> failureHandler) {
        this.recorder = recorder;
        this.failureHandler = failureHandler;
        av_log_set_level(AV_LOG_ERROR);
        var codec = avcodec_find_encoder_by_name("libx264");
        if (codec == null || codec.isNull()) {
            throw new IllegalStateException("缺少内置 libx264 编码器，请检查 FFmpeg GPL 平台依赖包");
        }
    }

    @Override
    public List<VideoCodecInfo> getSupportedCodecs() {
        // Constrained baseline, level asymmetry; supports the configured 1080p/60 stream.
        return List.of(new VideoCodecInfo("H264", Map.of(
                "profile-level-id", "42e02a", "packetization-mode", "1", "level-asymmetry-allowed", "1")));
    }

    @Override
    public synchronized VideoEncoder createEncoder(VideoCodecInfo codec) {
        if (stopped || !"H264".equalsIgnoreCase(codec.getName())
                || !"1".equals(codec.getParameters().get("packetization-mode"))) return null;
        X264VideoEncoder encoder = new X264VideoEncoder(recorder, failureHandler);
        encoders.add(encoder);
        return encoder;
    }

    synchronized void stopEncoding() {
        stopped = true;
        encoders.forEach(X264VideoEncoder::stopEncoding);
    }
}
