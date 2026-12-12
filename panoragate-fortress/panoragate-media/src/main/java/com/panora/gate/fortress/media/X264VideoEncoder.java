package com.panora.gate.fortress.media;

import dev.onvoid.webrtc.media.video.I420Buffer;
import dev.onvoid.webrtc.media.video.VideoFrame;
import dev.onvoid.webrtc.media.video.codec.EncodedImage;
import dev.onvoid.webrtc.media.video.codec.VideoCodecStatus;
import dev.onvoid.webrtc.media.video.codec.VideoEncoder;
import org.bytedeco.ffmpeg.avcodec.AVCodecContext;
import org.bytedeco.ffmpeg.avcodec.AVPacket;
import org.bytedeco.ffmpeg.avutil.AVFrame;
import org.bytedeco.ffmpeg.avutil.AVDictionary;
import org.bytedeco.javacpp.BytePointer;

import java.nio.ByteBuffer;
import java.util.Objects;
import java.util.function.Consumer;

import static org.bytedeco.ffmpeg.global.avcodec.*;
import static org.bytedeco.ffmpeg.global.avutil.*;

/** Synchronous I420 -> Annex-B H.264, with exactly one x264 encoding thread per session. */
final class X264VideoEncoder implements VideoEncoder {
    private final H264Mp4Recorder recorder;
    private final Consumer<Throwable> failureHandler;
    private AVCodecContext context;
    private AVFrame input;
    private AVPacket packet;
    private Callback callback;
    private boolean paused;
    private boolean stopped;
    private long lastPts;
    private double frameRate;

    X264VideoEncoder(H264Mp4Recorder recorder, Consumer<Throwable> failureHandler) {
        this.recorder = recorder;
        this.failureHandler = failureHandler;
    }

    @Override
    public synchronized VideoCodecStatus initEncode(Settings settings, Callback callback) {
        if (stopped) return VideoCodecStatus.UNINITIALIZED;
        release();
        if (settings.width < 2 || settings.height < 2 || (settings.width & 1) != 0
                || (settings.height & 1) != 0 || settings.numberOfSimulcastStreams > 1) {
            failureHandler.accept(new IllegalArgumentException("H.264 需要偶数宽高且只支持一个视频编码层"));
            return VideoCodecStatus.ERR_PARAMETER;
        }
        try {
            this.callback = Objects.requireNonNull(callback);
            frameRate = Math.max(1, settings.maxFramerate);
            lastPts = Long.MIN_VALUE;
            paused = false;
            context = avcodec_alloc_context3(avcodec_find_encoder_by_name("libx264"));
            if (context == null || context.isNull()) throw new IllegalStateException("无法分配 libx264 上下文");
            context.width(settings.width).height(settings.height).pix_fmt(AV_PIX_FMT_YUV420P);
            context.time_base().num(1).den(90000);
            context.framerate().num((int) frameRate).den(1);
            context.thread_count(MediaSettings.ENCODER_THREADS).thread_type(AVCodecContext.FF_THREAD_SLICE);
            context.max_b_frames(0).gop_size((int) frameRate * 2);
            context.flags(context.flags() | AV_CODEC_FLAG_GLOBAL_HEADER | AV_CODEC_FLAG_LOW_DELAY);
            applyRates(Math.max(128_000, settings.startBitrateKbps * 1000), frameRate);
            option("preset", "ultrafast");
            option("tune", "zerolatency");
            option("profile", "baseline");
            // Keep SPS/PPS in every IDR for WebRTC and after encoder reinitialization.
            option("x264-params", "annexb=1:repeat-headers=1:scenecut=0:rc-lookahead=0:sync-lookahead=0");
            option("forced-idr", "1");
            check(avcodec_open2(context, context.codec(), (AVDictionary) null), "打开 libx264 ultrafast");
            input = av_frame_alloc();
            packet = av_packet_alloc();
            if (input == null || input.isNull() || packet == null || packet.isNull()) {
                throw new IllegalStateException("无法分配 H.264 帧缓冲");
            }
            input.width(settings.width).height(settings.height).format(AV_PIX_FMT_YUV420P);
            check(av_frame_get_buffer(input, 32), "分配 I420 缓冲");
            return VideoCodecStatus.OK;
        } catch (Throwable failure) {
            release();
            failureHandler.accept(failure);
            return VideoCodecStatus.ERROR;
        }
    }

    @Override
    public synchronized VideoCodecStatus encode(VideoFrame frame, EncodeInfo info) {
        if (stopped) return VideoCodecStatus.NO_OUTPUT;
        if (context == null) return VideoCodecStatus.UNINITIALIZED;
        if (paused) return VideoCodecStatus.NO_OUTPUT;
        I420Buffer i420 = null;
        try {
            i420 = frame.buffer.toI420();
            if (i420.getWidth() != context.width() || i420.getHeight() != context.height()) {
                throw new IllegalArgumentException("采集帧尺寸与 H.264 编码器不一致");
            }
            check(av_frame_make_writable(input), "准备 I420 帧");
            copyPlane(i420.getDataY(), i420.getStrideY(), 0, context.width(), context.height());
            copyPlane(i420.getDataU(), i420.getStrideU(), 1, context.width() / 2, context.height() / 2);
            copyPlane(i420.getDataV(), i420.getStrideV(), 2, context.width() / 2, context.height() / 2);
            long pts = Math.max(lastPts + 1, frame.timestampNs / 1000 * 9 / 100);
            lastPts = pts;
            input.pts(pts).pict_type(info.isKeyFrameRequested() ? AV_PICTURE_TYPE_I : AV_PICTURE_TYPE_NONE);
            check(avcodec_send_frame(context, input), "提交 H.264 帧");
            int count = 0;
            while (true) {
                int status = avcodec_receive_packet(context, packet);
                if (status == AVERROR_EAGAIN() || status == AVERROR_EOF) break;
                check(status, "读取 H.264 帧");
                try {
                    // zerolatency must produce the matching frame immediately, with no B-frame reorder.
                    if (packet.pts() != pts) throw new IllegalStateException("H.264 编码器产生延迟帧");
                    boolean key = (packet.flags() & AV_PKT_FLAG_KEY) != 0;
                    recorder.write(context, packet, frame.timestampNs, key, frameRate);
                    callback.onEncodedFrame(EncodedImage.builder()
                            .setBuffer(packet.data().capacity(packet.size()).asByteBuffer())
                            .setEncodedWidth(context.width()).setEncodedHeight(context.height())
                            .setCaptureTimeNs(frame.timestampNs).setRotation(frame.rotation)
                            .setFrameType(key ? EncodedImage.FrameType.KEY : EncodedImage.FrameType.DELTA).build());
                    count++;
                } finally {
                    av_packet_unref(packet);
                }
            }
            if (count != 1) throw new IllegalStateException("H.264 zerolatency 未立即返回一帧");
            return VideoCodecStatus.OK;
        } catch (Throwable failure) {
            failureHandler.accept(failure);
            return VideoCodecStatus.ERROR;
        } finally {
            // NativeI420Buffer.toI420() returns itself without retaining it.
            if (i420 != null && i420 != frame.buffer) i420.release();
        }
    }

    @Override
    public synchronized VideoCodecStatus setRates(RateControlParameters rates) {
        if (context == null) return VideoCodecStatus.UNINITIALIZED;
        if (rates.bitrate.getSum() == 0) {
            paused = true;
            return VideoCodecStatus.OK;
        }
        if (rates.bitrate.getSum() < 0 || !Double.isFinite(rates.framerateFps)
                || rates.framerateFps <= 0) return VideoCodecStatus.ERR_PARAMETER;
        paused = false;
        applyRates(rates.bitrate.getSum(), rates.framerateFps);
        return VideoCodecStatus.OK;
    }

    private void applyRates(int bitrate, double fps) {
        // FFmpeg's libx264 wrapper reconfigures the bitrate/VBV without reopening the encoder.
        context.bit_rate(bitrate).rc_max_rate(bitrate).rc_buffer_size(Math.max(bitrate / 2, 1000));
        context.framerate().num((int) Math.round(fps * 1000)).den(1000);
        frameRate = fps;
    }

    private void copyPlane(ByteBuffer data, int stride, int plane, int width, int height) {
        try (BytePointer source = new BytePointer(data)) {
            av_image_copy_plane(input.data(plane), input.linesize(plane), source, stride, width, height);
        }
    }

    private void option(String name, String value) {
        check(av_opt_set(context.priv_data(), name, value, 0), "设置 libx264 " + name);
    }

    @Override public ScalingSettings getScalingSettings() { return ScalingSettings.OFF; }
    @Override public EncoderInfo getEncoderInfo() { return new EncoderInfo(2, false); }
    @Override public String getImplementationName() { return X264VideoEncoderFactory.IMPLEMENTATION; }

    @Override
    public synchronized VideoCodecStatus release() {
        callback = null;
        if (packet != null) { av_packet_free(packet); packet = null; }
        if (input != null) { av_frame_free(input); input = null; }
        if (context != null) { avcodec_free_context(context); context = null; }
        return VideoCodecStatus.OK;
    }

    /** Wait for an active encode/record operation before sealing the MP4 queue. */
    synchronized void stopEncoding() { stopped = true; }

    static void check(int status, String action) {
        if (status >= 0) return;
        try (BytePointer message = new BytePointer(256)) {
            av_strerror(status, message, 256);
            throw new IllegalStateException(action + "失败: " + message.getString() + " (" + status + ")");
        }
    }
}
