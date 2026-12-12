package com.panora.gate.fortress.media;

import org.bytedeco.ffmpeg.avcodec.AVCodecContext;
import org.bytedeco.ffmpeg.avcodec.AVCodecParameters;
import org.bytedeco.ffmpeg.avcodec.AVPacket;
import org.bytedeco.ffmpeg.avformat.AVFormatContext;
import org.bytedeco.ffmpeg.avformat.AVIOContext;
import org.bytedeco.ffmpeg.avformat.AVStream;
import org.bytedeco.ffmpeg.avutil.AVDictionary;
import org.bytedeco.ffmpeg.avutil.AVRational;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static com.panora.gate.fortress.media.X264VideoEncoder.check;
import static org.bytedeco.ffmpeg.global.avcodec.*;
import static org.bytedeco.ffmpeg.global.avformat.*;

/** Muxes the same H.264 access units sent over WebRTC, without encoding again. */
final class H264Mp4Recorder {
    private final ArrayBlockingQueue<Frame> queue;
    private final long maxBytes;
    private final AtomicBoolean failed = new AtomicBoolean();
    private final Consumer<Throwable> failureHandler;
    private volatile boolean accepting;
    private volatile boolean complete;
    private Path path;
    private Thread writer;
    private boolean firstKeyFrame;

    H264Mp4Recorder(Consumer<Throwable> failureHandler) { this(failureHandler, 64, 0); }

    H264Mp4Recorder(Consumer<Throwable> failureHandler, int queueCapacity, long maxBytes) {
        this.failureHandler = failureHandler;
        this.queue = new ArrayBlockingQueue<>(queueCapacity);
        this.maxBytes = maxBytes;
    }

    synchronized void start(Path path) throws Exception {
        if (writer != null) throw new IllegalStateException("H.264 录像已启动");
        this.path = path;
        Files.createDirectories(path.toAbsolutePath().getParent());
        accepting = true;
        writer = Thread.ofPlatform().daemon(true).name("browser-h264-recorder").start(this::run);
    }

    synchronized void write(AVCodecContext encoder, AVPacket packet, long timestampNs, boolean key, double fps) {
        if (!accepting || failed.get()) return;
        // A recording must begin with an independently decodable frame including SPS/PPS.
        if (!firstKeyFrame && !key) return;
        AVCodecParameters parameters = null;
        AVPacket copy = null;
        try {
            if (!firstKeyFrame) {
                parameters = avcodec_parameters_alloc();
                if (parameters == null || parameters.isNull()) throw new IllegalStateException("无法分配录像轨道");
                check(avcodec_parameters_from_context(parameters, encoder), "复制录像编码参数");
                firstKeyFrame = true;
            }
            copy = av_packet_clone(packet);
            if (copy == null || copy.isNull()) throw new IllegalStateException("无法引用录像编码帧");
            if (!queue.offer(new Frame(copy, parameters, timestampNs, fps))) {
                throw new IllegalStateException("录像磁盘写入积压，停止会话以避免审计缺帧");
            }
            copy = null;
            parameters = null;
        } catch (Throwable error) {
            fail(error);
        } finally {
            if (copy != null) av_packet_free(copy);
            if (parameters != null) avcodec_parameters_free(parameters);
        }
    }

    boolean finish() throws Exception {
        Thread thread;
        synchronized (this) { accepting = false; thread = writer; }
        if (thread == null) return false;
        thread.join(8000);
        if (thread.isAlive()) {
            fail(new IllegalStateException("H.264 录像封装超时"));
            return false;
        }
        return complete && !failed.get();
    }

    private void run() {
        AVFormatContext format = new AVFormatContext(null);
        AVIOContext io = new AVIOContext(null);
        AVStream stream = null;
        long origin = 0;
        long lastPts = -1;
        long writtenBytes = 0;
        try (AVRational clock = new AVRational().num(1).den(90000)) {
            while (accepting || !queue.isEmpty()) {
                Frame frame = queue.poll(100, TimeUnit.MILLISECONDS);
                if (frame == null) continue;
                try {
                    if (failed.get()) continue;
                    if (stream == null) {
                        check(avformat_alloc_output_context2(format, null, "mp4", path.toString()), "创建 MP4 录像");
                        stream = avformat_new_stream(format, null);
                        if (stream == null || stream.isNull()) throw new IllegalStateException("无法创建 MP4 视频轨道");
                        check(avcodec_parameters_copy(stream.codecpar(), frame.parameters()), "设置 MP4 视频轨道");
                        // avc3 permits in-band SPS/PPS, including a source size change after a popup.
                        stream.codecpar().codec_tag('a' | ('v' << 8) | ('c' << 16) | ('3' << 24));
                        stream.time_base().num(1).den(90000);
                        check(avio_open(io, path.toString(), AVIO_FLAG_WRITE), "打开 MP4 录像文件");
                        format.pb(io);
                        check(avformat_write_header(format, (AVDictionary) null), "写入 MP4 文件头");
                        origin = frame.timestampNs();
                    }
                    long pts = Math.max(lastPts + 1, (frame.timestampNs() - origin) / 1000 * 9 / 100);
                    lastPts = pts;
                    AVPacket packet = frame.packet();
                    packet.pts(pts).dts(pts).duration(Math.max(1, Math.round(90000 / frame.fps())));
                    packet.stream_index(stream.index()).pos(-1);
                    av_packet_rescale_ts(packet, clock, stream.time_base());
                    check(av_interleaved_write_frame(format, packet), "写入 MP4 视频帧");
                    writtenBytes = avio_tell(io);
                    if (maxBytes > 0 && writtenBytes > maxBytes) throw new IllegalStateException("录像超过配置的文件大小上限");
                } finally {
                    frame.close();
                }
            }
            if (stream != null && !failed.get()) {
                check(av_write_trailer(format), "完成 MP4 录像封装");
                complete = true;
            }
        } catch (Throwable error) {
            fail(error);
        } finally {
            if (!io.isNull()) {
                int result = avio_closep(io);
                if (result < 0) fail(new IllegalStateException("关闭 MP4 文件失败: " + result));
            }
            if (!format.isNull()) avformat_free_context(format);
            synchronized (this) {
                accepting = false;
                Frame pending;
                while ((pending = queue.poll()) != null) pending.close();
            }
        }
    }

    private void fail(Throwable error) {
        accepting = false;
        if (failed.compareAndSet(false, true)) failureHandler.accept(error);
    }

    private record Frame(AVPacket packet, AVCodecParameters parameters, long timestampNs, double fps) {
        void close() {
            av_packet_free(packet);
            if (parameters != null) avcodec_parameters_free(parameters);
        }
    }
}
