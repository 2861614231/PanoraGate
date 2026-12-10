#include "audit_core.h"
#include <stdio.h>
#include <libavformat/avformat.h>
#include <libavcodec/avcodec.h>
#include <libavutil/mathematics.h>

/* Independently demux and decode every frame before publication, including delayed frames. */
int audit_verify(const char *path, int64_t expected_frames, int fixed_fps, int64_t values[5], char *error, size_t error_size) {
    AVFormatContext *input = NULL;
    AVCodecContext *decoder = NULL;
    AVFrame *frame = NULL;
    AVPacket *packet = NULL;
    int status = avformat_open_input(&input, path, NULL, NULL), stream = -1, flushing = 0, success = 0;
    int64_t count = 0, last_pts = AV_NOPTS_VALUE, coverage_end = 0;
    const char *reason = "Cannot open MP4";
    if (status < 0) goto done;
    reason = "Cannot read MP4 stream information";
    if ((status = avformat_find_stream_info(input, NULL)) < 0) goto done;
    stream = av_find_best_stream(input, AVMEDIA_TYPE_VIDEO, -1, -1, NULL, 0);
    reason = "MP4 requires an H.264 video stream";
    if (stream < 0 || input->streams[stream]->codecpar->codec_id != AV_CODEC_ID_H264) goto done;
    const AVCodec *codec = avcodec_find_decoder(AV_CODEC_ID_H264);
    decoder = avcodec_alloc_context3(codec); frame = av_frame_alloc(); packet = av_packet_alloc();
    reason = "Cannot allocate MP4 verifier";
    if (!decoder || !frame || !packet) goto done;
    reason = "Cannot initialize MP4 decoder";
    if ((status = avcodec_parameters_to_context(decoder, input->streams[stream]->codecpar)) < 0) goto done;
    decoder->thread_count = 1; decoder->err_recognition = AV_EF_EXPLODE;
    if ((status = avcodec_open2(decoder, codec, NULL)) < 0) goto done;
    for (;;) {
        status = av_read_frame(input, packet);
        if (status == AVERROR_EOF) flushing = 1;
        else if (status < 0) { reason = "Cannot read MP4 packet"; goto done; }
        else if (packet->stream_index != stream) { av_packet_unref(packet); continue; }
        if (!flushing && (packet->flags & AV_PKT_FLAG_CORRUPT)) { reason = "Corrupt MP4 packet"; goto done; }
        status = avcodec_send_packet(decoder, flushing ? NULL : packet);
        av_packet_unref(packet);
        if (status < 0) { reason = "Cannot decode MP4 packet"; goto done; }
        while ((status = avcodec_receive_frame(decoder, frame)) >= 0) {
            if (frame->decode_error_flags || frame->width != decoder->width || frame->height != decoder->height) {
                reason = "Corrupt MP4 frame"; goto done;
            }
            int64_t pts = frame->best_effort_timestamp;
            if (pts == AV_NOPTS_VALUE || pts != coverage_end || frame->duration <= 0 || pts > INT64_MAX-frame->duration
                    || (last_pts != AV_NOPTS_VALUE && pts <= last_pts)) {
                reason = "Invalid MP4 timeline"; goto done;
            }
            if (fixed_fps > 0 && av_compare_ts(frame->duration, input->streams[stream]->time_base,
                    1, (AVRational){1, fixed_fps}) != 0) {
                reason = "MP4 frame duration does not match the fixed frame rate"; goto done;
            }
            coverage_end = pts+frame->duration;
            last_pts = pts; count++; av_frame_unref(frame);
        }
        if (status != AVERROR(EAGAIN) && status != AVERROR_EOF) { reason = "Cannot decode MP4 frame"; goto done; }
        if (flushing) break;
    }
    reason = "MP4 frame count does not match encoder output";
    if (count < 1 || (expected_frames > 0 && count != expected_frames)) goto done;
    values[0] = count;
    values[1] = av_rescale_q(last_pts, input->streams[stream]->time_base, (AVRational){1, 1000000});
    values[2] = decoder->width; values[3] = decoder->height;
    values[4] = av_rescale_q(coverage_end, input->streams[stream]->time_base, (AVRational){1, 1000000});
    success = 1;
done:
    if (!success) snprintf(error, error_size, "%s", reason);
    av_packet_free(&packet); av_frame_free(&frame); avcodec_free_context(&decoder); avformat_close_input(&input);
    return success ? 0 : -1;
}
