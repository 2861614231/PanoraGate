package com.panora.gate.fortress.media;

import dev.onvoid.webrtc.media.video.I420Buffer;
import dev.onvoid.webrtc.media.video.VideoFrame;
import dev.onvoid.webrtc.media.video.VideoFrameBuffer;
import dev.onvoid.webrtc.media.video.codec.EncodedImage;
import dev.onvoid.webrtc.media.video.codec.VideoCodecStatus;
import dev.onvoid.webrtc.media.video.codec.VideoEncoder;
import org.bytedeco.ffmpeg.avcodec.AVCodecContext;
import org.bytedeco.ffmpeg.avformat.AVFormatContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.bytedeco.ffmpeg.global.avcodec.*;
import static org.bytedeco.ffmpeg.global.avformat.*;
import static org.bytedeco.ffmpeg.global.avutil.*;
import static org.junit.jupiter.api.Assertions.*;

class X264VideoEncoderTest {
    @TempDir Path directory;

    @Test
    void rejectsOffersWithoutAnActiveH264VideoSection() {
        assertFalse(VideoMediaWorker.hasH264Video("m=video 9 UDP/TLS/RTP/SAVPF 96\r\na=rtpmap:96 VP8/90000\r\n"));
        assertFalse(VideoMediaWorker.hasH264Video("m=video 0 UDP/TLS/RTP/SAVPF 100\r\na=rtpmap:100 H264/90000\r\n"));
        assertFalse(VideoMediaWorker.hasH264Video("m=audio 9 UDP/TLS/RTP/SAVPF 100\r\na=rtpmap:100 H264/90000\r\n"));
        assertTrue(VideoMediaWorker.hasH264Video("m=video 9 UDP/TLS/RTP/SAVPF 100\r\na=rtpmap:100 H264/90000\r\n"));
    }

    @Test
    void decodesKeyframesRateAndResolutionChangesInSameMp4() throws Exception {
        List<Throwable> failures = new ArrayList<>();
        H264Mp4Recorder recorder = new H264Mp4Recorder(failures::add);
        var factory = new X264VideoEncoderFactory(recorder, failures::add);
        VideoEncoder encoder = factory.createEncoder(factory.getSupportedCodecs().getFirst());
        List<byte[]> frames = new ArrayList<>();
        List<Boolean> keys = new ArrayList<>();
        VideoEncoder.Callback output = image -> {
            byte[] bytes = new byte[image.getBuffer().remaining()];
            image.getBuffer().duplicate().get(bytes);
            frames.add(bytes);
            keys.add(image.getFrameType() == EncodedImage.FrameType.KEY);
            assertEquals(frames.size() <= 12 ? 1920 : 1280, image.getEncodedWidth());
            assertEquals(frames.size() <= 12 ? 1080 : 720, image.getEncodedHeight());
        };
        Path recording = directory.resolve("audit.mp4");
        recorder.start(recording);
        var settings = new VideoEncoder.Settings(4, 1920, 1080, 4000, 128, 4000, 30, 1, false, true, false);
        assertEquals(VideoCodecStatus.OK, encoder.initEncode(settings, output), failures.toString());
        try {
            assertFalse(encoder.getScalingSettings().on);
            assertEquals(VideoCodecStatus.OK, encoder.setRates(new VideoEncoder.RateControlParameters(
                    new VideoEncoder.BitrateAllocation(new int[][]{{0}}), 0)));
            assertEquals(VideoCodecStatus.NO_OUTPUT, encoder.encode(frame(0), request(false)));
            assertTrue(frames.isEmpty());
            assertEquals(VideoCodecStatus.OK, encoder.setRates(rates(4_000_000)));
            for (int i = 0; i < 12; i++) {
                if (i == 6) assertEquals(VideoCodecStatus.OK, encoder.setRates(rates(2_000_000)));
                assertEquals(VideoCodecStatus.OK, encoder.encode(frame(i), request(i == 4)), failures.toString());
            }
            assertTrue(keys.getFirst());
            assertTrue(keys.get(4), "PLI must produce an IDR immediately");
            assertEquals(VideoCodecStatus.OK, encoder.release());
            assertEquals(VideoCodecStatus.OK, encoder.initEncode(
                    new VideoEncoder.Settings(8, 1280, 720, 4000, 128, 4000, 15, 1, false, true, false), output));
            for (int i = 12; i < 16; i++) {
                VideoFrame resized = new VideoFrame(new PaddedI420(i, 1280, 720),
                        1_400_000_000L + (i - 12) * 66_666_666L);
                assertEquals(VideoCodecStatus.OK, encoder.encode(resized, request(false)), failures.toString());
            }
        } finally { encoder.release(); }
        assertTrue(recorder.finish(), failures.toString());
        assertTrue(recorder.finish());
        assertEquals(16, frames.size(), "Each frame must be emitted synchronously without a delayed tail");
        assertTrue(keys.get(12), "Reinitialized encoder must begin with an IDR");
        assertTrue(failures.isEmpty(), failures.toString());
        assertTrue(Files.size(recording) > 1000);

        AVFormatContext format = new AVFormatContext(null);
        AVCodecContext decoder = null;
        var packet = av_packet_alloc();
        var decoded = av_frame_alloc();
        try {
            X264VideoEncoder.check(avformat_open_input(format, recording.toString(), null, null), "打开测试 MP4");
            X264VideoEncoder.check(avformat_find_stream_info(format, (org.bytedeco.javacpp.PointerPointer<?>) null), "读取轨道");
            var stream = format.streams(0);
            assertEquals(AV_CODEC_ID_H264, stream.codecpar().codec_id());
            assertEquals(1920, stream.codecpar().width());
            assertEquals(1080, stream.codecpar().height());
            decoder = avcodec_alloc_context3(avcodec_find_decoder(AV_CODEC_ID_H264));
            X264VideoEncoder.check(avcodec_parameters_to_context(decoder, stream.codecpar()), "设置解码器");
            X264VideoEncoder.check(avcodec_open2(decoder, decoder.codec(), (org.bytedeco.ffmpeg.avutil.AVDictionary) null), "打开解码器");
            int decodedCount = 0;
            long previousPts = -1;
            while (av_read_frame(format, packet) >= 0) {
                assertTrue(packet.pts() > previousPts);
                previousPts = packet.pts();
                X264VideoEncoder.check(avcodec_send_packet(decoder, packet), "提交 MP4 数据");
                while (avcodec_receive_frame(decoder, decoded) >= 0) {
                    assertEquals(decodedCount < 12 ? 1920 : 1280, decoded.width());
                    assertEquals(decodedCount < 12 ? 1080 : 720, decoded.height());
                    // Padded input strides must not corrupt the image.
                    assertEquals(40 + decodedCount * 3, Byte.toUnsignedInt(decoded.data(0).get(100 * decoded.linesize(0) + 100)), 4);
                    decodedCount++;
                    av_frame_unref(decoded);
                }
                av_packet_unref(packet);
            }
            assertEquals(frames.size(), decodedCount, "MP4 must contain exactly the frames delivered to WebRTC");
        } finally {
            av_frame_free(decoded);
            av_packet_free(packet);
            if (decoder != null) avcodec_free_context(decoder);
            avformat_close_input(format);
        }
    }

    @Test
    void recordingWriteFailureIsReportedAndNeverReportedComplete() throws Exception {
        List<Throwable> failures = java.util.Collections.synchronizedList(new ArrayList<>());
        H264Mp4Recorder recorder = new H264Mp4Recorder(failures::add);
        var factory = new X264VideoEncoderFactory(recorder, failures::add);
        VideoEncoder encoder = factory.createEncoder(factory.getSupportedCodecs().getFirst());
        // Opening a directory as an MP4 output fails on Windows and Linux.
        recorder.start(directory);
        try {
            assertEquals(VideoCodecStatus.OK, encoder.initEncode(
                    new VideoEncoder.Settings(2, 1920, 1080, 4000, 128, 4000, 30, 1, false, true, false), image -> {}));
            assertEquals(VideoCodecStatus.OK, encoder.encode(frame(0), request(true)));
        } finally { encoder.release(); }
        assertFalse(recorder.finish());
        assertEquals(1, failures.size());
    }

    private static VideoEncoder.RateControlParameters rates(int bitrate) {
        return new VideoEncoder.RateControlParameters(new VideoEncoder.BitrateAllocation(new int[][]{{bitrate}}), 30);
    }

    private static VideoEncoder.EncodeInfo request(boolean key) {
        return new VideoEncoder.EncodeInfo(new EncodedImage.FrameType[]{key ? EncodedImage.FrameType.KEY : EncodedImage.FrameType.DELTA});
    }

    private static VideoFrame frame(int index) {
        return new VideoFrame(new PaddedI420(index), 1_000_000_000L + index * 33_333_333L);
    }

    private static final class PaddedI420 implements I420Buffer {
        private final int width;
        private final int height;
        private final ByteBuffer y;
        private final ByteBuffer u;
        private final ByteBuffer v;
        PaddedI420(int index) { this(index, 1920, 1080); }
        PaddedI420(int index, int width, int height) {
            this.width = width;
            this.height = height;
            y = ByteBuffer.allocateDirect((width + 16) * height);
            u = ByteBuffer.allocateDirect((width / 2 + 16) * height / 2);
            v = ByteBuffer.allocateDirect((width / 2 + 16) * height / 2);
            for (int row = 0; row < height; row++) {
                for (int column = 0; column < width + 16; column++) {
                    y.put((byte) (column < width ? 40 + index * 3 : 255));
                }
            }
            while (u.hasRemaining()) u.put((byte) 128);
            while (v.hasRemaining()) v.put((byte) 128);
        }
        public int getWidth() { return width; }
        public int getHeight() { return height; }
        public ByteBuffer getDataY() { return y.rewind().duplicate(); }
        public ByteBuffer getDataU() { return u.rewind().duplicate(); }
        public ByteBuffer getDataV() { return v.rewind().duplicate(); }
        public int getStrideY() { return width + 16; }
        public int getStrideU() { return width / 2 + 16; }
        public int getStrideV() { return width / 2 + 16; }
        public I420Buffer toI420() { return this; }
        public void retain() { }
        public void release() { }
        public VideoFrameBuffer cropAndScale(int x, int y, int w, int h, int sw, int sh) { throw new UnsupportedOperationException(); }
    }
}
