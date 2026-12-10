#include "audit_core.h"
#include "rdp_graphics.h"
#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdatomic.h>
#include <zlib.h>
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/mathematics.h>
#include <libavutil/opt.h>
#include <libswscale/swscale.h>
#ifdef _WIN32
#include <windows.h>
#endif

#define LIMIT (128U * 1024U * 1024U)
#define MAX_W 7680
#define MAX_H 4320
#define MAGIC 0x534d5641U
#define RDP_MAGIC 0x534d5247U
#define RDP_FIXED_FPS 30
#define LIVE_OUTPUT_MAX (16U * 1024U * 1024U)
#define HEARTBEAT_US INT64_C(1000000)
struct audit_task {
    char *source, *output, *encoder;
    int fps, bitrate, width, height, canvas_w, canvas_h;
    uint32_t magic;
    rdp_graphics *rdp;
    uint8_t *pixels, *composite, *cursor, *mask;
    int cursor_w, cursor_h, hot_x, hot_y, mouse_x, mouse_y;
    z_stream inflater;
    int inflate_ready;
    FILE *input;
    AVFormatContext *format;
    AVCodecContext *codec;
    AVFrame *frame;
    AVPacket *packet, *pending_packet;
    AVStream *stream;
    struct SwsContext *sws;
    int64_t last_time, last_key_pts, video_end_pts;
    int snapshot_ready, initial_snapshot;
    int live, frame_open, finished, live_pixels_pending;
    int live_width, live_height;
    uint32_t live_frame_id;
    size_t live_pixels_size, live_output_size, live_output_capacity;
    uint8_t *live_output;
    atomic_int state, cancelled;
    atomic_llong records, time_us, frames;
    atomic_llong live_commands, live_frames, live_commits, live_composites, live_conversions;
    char error[512];
};
typedef struct { const uint8_t *data; size_t size, pos; } reader;
static uint16_t be16(const uint8_t *p) { return (uint16_t)((p[0]<<8)|p[1]); }
static uint32_t be32(const uint8_t *p) { return ((uint32_t)p[0]<<24)|((uint32_t)p[1]<<16)|((uint32_t)p[2]<<8)|p[3]; }
static uint64_t be64(const uint8_t *p) { return ((uint64_t)be32(p)<<32)|be32(p+4); }
static int fail(audit_task *t, const char *message) { snprintf(t->error,sizeof(t->error),"%s",message); return -1; }
static int avfail(audit_task *t, int code, const char *where) {
    char detail[128]; av_strerror(code,detail,sizeof(detail));
    snprintf(t->error,sizeof(t->error),"%s: %s",where,detail); return -1;
}
static const uint8_t *take(reader *r, size_t n) {
    if (n > r->size-r->pos) return NULL;
    const uint8_t *p=r->data+r->pos; r->pos+=n; return p;
}
static FILE *open_file(const char *path) {
#ifdef _WIN32
    int n=MultiByteToWideChar(CP_UTF8,MB_ERR_INVALID_CHARS,path,-1,NULL,0);
    wchar_t *wide=n>0 ? calloc((size_t)n,sizeof(wchar_t)) : NULL;
    if(!wide) return NULL;
    MultiByteToWideChar(CP_UTF8,MB_ERR_INVALID_CHARS,path,-1,wide,n);
    FILE *file=_wfopen(wide,L"rb"); free(wide); return file;
#else
    return fopen(path,"rb");
#endif
}
static int dimensions(int w,int h) { return w>0 && h>0 && w<=MAX_W && h<=MAX_H; }
static int region(audit_task *t,int x,int y,int w,int h) { return w>0&&h>0&&x>=0&&y>=0&&x<=t->width-w&&y<=t->height-h; }
static void color(uint8_t *dst,const uint8_t *src) { dst[0]=src[0];dst[1]=src[1];dst[2]=src[2];dst[3]=255; }
static void fill(audit_task *t,int x,int y,int w,int h,const uint8_t *pixel) {
    for(int row=0;row<h;row++) for(int col=0;col<w;col++) color(t->pixels+((size_t)(y+row)*t->canvas_w+x+col)*4,pixel);
}
static int raw(audit_task *t,reader *r,int x,int y,int w,int h) {
    const uint8_t *src=take(r,(size_t)w*h*4); if(!src) return fail(t,"Truncated raw pixels");
    for(int row=0;row<h;row++) for(int col=0;col<w;col++) color(t->pixels+((size_t)(y+row)*t->canvas_w+x+col)*4,src+((size_t)row*w+col)*4);
    return 0;
}
static int decode_rect(audit_task *t,const uint8_t *data,size_t size) {
    if(size<12) return fail(t,"Truncated RFB rectangle");
    int x=be16(data),y=be16(data+2),w=be16(data+4),h=be16(data+6);
    int32_t encoding=(int32_t)be32(data+8);
    reader r={data,size,12};
    const uint8_t *p;
    if(encoding==-223) {
        if(size!=12||!dimensions(w,h)||w>t->canvas_w||h>t->canvas_h) return fail(t,"Invalid desktop resize");
        t->width=w;t->height=h;memset(t->pixels,0,(size_t)t->canvas_w*t->canvas_h*4);return 0;
    }
    if(encoding==-232) {
        if(size!=12) return fail(t,"Invalid pointer position");
        t->mouse_x=x;t->mouse_y=y;return 0;
    }
    if(encoding==-239) {
        size_t pixels=(size_t)w*h*4,mask=(size_t)((w+7)/8)*h;
        if(w>512||h>512||size!=12+pixels+mask||(w>0&&x>=w)||(h>0&&y>=h)) return fail(t,"Invalid cursor");
        free(t->cursor);free(t->mask);t->cursor=NULL;t->mask=NULL;
        if(pixels) { t->cursor=malloc(pixels);t->mask=malloc(mask);if(!t->cursor||!t->mask) return fail(t,"Cursor allocation failed");
            memcpy(t->cursor,data+12,pixels);memcpy(t->mask,data+12+pixels,mask); }
        t->cursor_w=w;t->cursor_h=h;t->hot_x=x;t->hot_y=y;return 0;
    }
    if(!region(t,x,y,w,h)) return fail(t,"RFB rectangle outside framebuffer");
    if(encoding==0) { if(raw(t,&r,x,y,w,h))return -1; }
    else if(encoding==1) {
        p=take(&r,4);if(!p)return fail(t,"Truncated CopyRect");int sx=be16(p),sy=be16(p+2);
        if(!region(t,sx,sy,w,h))return fail(t,"CopyRect source outside framebuffer");
        for(int i=0;i<h;i++) {int row=y>sy?h-1-i:i;memmove(t->pixels+((size_t)(y+row)*t->canvas_w+x)*4,t->pixels+((size_t)(sy+row)*t->canvas_w+sx)*4,(size_t)w*4);}
    } else if(encoding==2) {
        p=take(&r,8);if(!p)return fail(t,"Truncated RRE");uint32_t count=be32(p);fill(t,x,y,w,h,p+4);
        if(count>(r.size-r.pos)/12)return fail(t,"Invalid RRE count");
        for(uint32_t i=0;i<count;i++) {p=take(&r,12);int rx=be16(p+4),ry=be16(p+6),rw=be16(p+8),rh=be16(p+10);
            if(!rw||!rh||rx>w-rw||ry>h-rh)return fail(t,"RRE subrectangle outside tile");
            fill(t,x+rx,y+ry,rw,rh,p);}
    } else if(encoding==5) {
        uint8_t bg[4]={0},fg[4]={0};int have_bg=0,have_fg=0;
        for(int ty=0;ty<h;ty+=16)for(int tx=0;tx<w;tx+=16) {
            int tw=w-tx<16?w-tx:16,th=h-ty<16?h-ty:16;p=take(&r,1);if(!p)return fail(t,"Truncated Hextile flags");int flags=*p;
            if(flags&~31)return fail(t,"Invalid Hextile flags");
            if(flags&1) {if(raw(t,&r,x+tx,y+ty,tw,th))return -1;continue;}
            if(flags&2) {p=take(&r,4);if(!p)return fail(t,"Truncated Hextile background");memcpy(bg,p,4);have_bg=1;}
            if(flags&4) {p=take(&r,4);if(!p)return fail(t,"Truncated Hextile foreground");memcpy(fg,p,4);have_fg=1;}
            if(!have_bg)return fail(t,"Missing Hextile background");
            fill(t,x+tx,y+ty,tw,th,bg);
            if(flags&8) {p=take(&r,1);if(!p)return fail(t,"Truncated Hextile count");int count=*p;
                for(int i=0;i<count;i++) {uint8_t c[4];if(flags&16){p=take(&r,4);if(!p)return fail(t,"Truncated Hextile color");memcpy(c,p,4);}else{if(!have_fg)return fail(t,"Missing Hextile foreground");memcpy(c,fg,4);}
                    p=take(&r,2);if(!p)return fail(t,"Truncated Hextile position");int rx=p[0]>>4,ry=p[0]&15,rw=(p[1]>>4)+1,rh=(p[1]&15)+1;
                    if(rx>tw-rw||ry>th-rh)return fail(t,"Hextile subrectangle outside tile");
                    fill(t,x+tx+rx,y+ty+ry,rw,rh,c);}
            }
        }
    } else if(encoding==6) {
        p=take(&r,4);if(!p)return fail(t,"Truncated Zlib length");uint32_t len=be32(p);p=take(&r,len);if(!p)return fail(t,"Truncated Zlib pixels");
        size_t expected=(size_t)w*h*4;uint8_t *pixels=malloc(expected+1);if(!pixels)return fail(t,"Zlib allocation failed");
        if(!t->inflate_ready){if(inflateInit(&t->inflater)!=Z_OK){free(pixels);return fail(t,"Cannot initialize Zlib");}t->inflate_ready=1;}
        t->inflater.next_in=(Bytef*)p;t->inflater.avail_in=len;t->inflater.next_out=pixels;t->inflater.avail_out=(uInt)expected+1;
        int result=inflate(&t->inflater,Z_SYNC_FLUSH);
        int valid=(result==Z_OK||result==Z_STREAM_END||result==Z_BUF_ERROR)&&t->inflater.avail_in==0&&t->inflater.avail_out==1;
        if(result==Z_STREAM_END)inflateReset(&t->inflater);
        if(!valid){free(pixels);return fail(t,"Invalid Zlib rectangle");}
        reader inflated={pixels,expected,0};int status=raw(t,&inflated,x,y,w,h);free(pixels);if(status)return -1;
    } else return fail(t,"Unsupported RFB encoding");
    return r.pos==r.size?0:fail(t,"Trailing RFB rectangle bytes");
}
static int write_pending_packet(audit_task *t,int64_t end_pts) {
    if(!t->pending_packet->data)return 0;
    if(t->pending_packet->pts==AV_NOPTS_VALUE||end_pts<=t->pending_packet->pts)return fail(t,"Invalid encoded audit timeline");
    t->pending_packet->duration=end_pts-t->pending_packet->pts;
    av_packet_rescale_ts(t->pending_packet,t->codec->time_base,t->stream->time_base);
    t->pending_packet->stream_index=t->stream->index;
    int status=av_interleaved_write_frame(t->format,t->pending_packet);
    av_packet_unref(t->pending_packet);
    return status<0?avfail(t,status,"Writing MP4 packet"):0;
}
static int drain(audit_task *t) {
    for(;;){int status=avcodec_receive_packet(t->codec,t->packet);if(status==AVERROR(EAGAIN)||status==AVERROR_EOF)return 0;
        if(status<0)return avfail(t,status,"Encoding packet");
        if(t->packet->pts==AV_NOPTS_VALUE)return fail(t,"Encoder omitted audit frame timestamp");
        /* One encoded packet is retained until the next PTS (or END) supplies its exact duration.
         * This also works with H.264 encoders that do not copy AVFrame.duration to AVPacket. */
        if(write_pending_packet(t,t->packet->pts))return -1;
        av_packet_move_ref(t->pending_packet,t->packet);}
}
static int rdp_fixed_rate(const audit_task *t) {
    return t->magic == RDP_MAGIC && t->fps == RDP_FIXED_FPS;
}
static int submit_snapshot(audit_task *t,int64_t duration) {
    if(atomic_load(&t->cancelled))return fail(t,"Recording cancelled");
    t->frame->duration=duration;
    int64_t key_interval=rdp_fixed_rate(t)?2*RDP_FIXED_FPS:2*HEARTBEAT_US;
    int key=t->last_key_pts<0||t->frame->pts-t->last_key_pts>=key_interval;
    t->frame->pict_type=key?AV_PICTURE_TYPE_I:AV_PICTURE_TYPE_NONE;
    if(key)t->last_key_pts=t->frame->pts;
    int status=avcodec_send_frame(t->codec,t->frame);
    if(status<0)return avfail(t,status,"Submitting video frame");
    if(drain(t))return -1;
    atomic_fetch_add(&t->frames,1);return 0;
}
/* The pending YUV snapshot is immutable while later rectangles/commands modify the BGRA state.
 * Only a committed FRAME, standalone RDP command or visible local VNC cursor move replaces it. */
static int capture_snapshot(audit_task *t,int64_t pts) {
    if(atomic_load(&t->cancelled))return fail(t,"Recording cancelled");
    int status=av_frame_make_writable(t->frame);if(status<0)return avfail(t,status,"Frame buffer");
    const uint8_t *source=t->pixels;
    if(t->cursor&&t->cursor_w&&t->cursor_h){memcpy(t->composite,t->pixels,(size_t)t->canvas_w*t->canvas_h*4);
        for(int cy=0;cy<t->cursor_h;cy++)for(int cx=0;cx<t->cursor_w;cx++){
            int dx=t->mouse_x-t->hot_x+cx,dy=t->mouse_y-t->hot_y+cy;
            if(dx>=0&&dy>=0&&dx<t->width&&dy<t->height&&(t->mask[(size_t)cy*((t->cursor_w+7)/8)+cx/8]&(0x80>>(cx%8))))
                color(t->composite+((size_t)dy*t->canvas_w+dx)*4,t->cursor+((size_t)cy*t->cursor_w+cx)*4);
        }source=t->composite;}
    int strides[4]={t->canvas_w*4,0,0,0};const uint8_t *planes[4]={source,NULL,NULL,NULL};
    if(sws_scale(t->sws,planes,strides,0,t->canvas_h,t->frame->data,t->frame->linesize)!=t->canvas_h)return fail(t,"Pixel conversion failed");
    t->frame->pts=pts;t->snapshot_ready=1;return 0;
}
static int capture_live(audit_task *task);
static int convert_live(audit_task *t);
static int sample_rdp_until(audit_task *t,int64_t time_us,int finishing) {
    if(!t->snapshot_ready)return fail(t,"Missing initial audit snapshot");
    int64_t next_tick=av_rescale_rnd(time_us,RDP_FIXED_FPS,HEARTBEAT_US,AV_ROUND_UP);
    if(finishing&&next_tick==0)next_tick=1;
    if(next_tick<t->frame->pts)return fail(t,"Invalid fixed-rate audit timeline");
    if(t->live&&t->live_pixels_pending&&t->frame->pts<next_tick
            &&(capture_live(t)||convert_live(t)))return -1;
    while(t->frame->pts<next_tick) {
        if(submit_snapshot(t,1))return -1;
        t->frame->pts++;
    }
    t->video_end_pts=next_tick;
    return 0;
}
static int finish_snapshot(audit_task *t,int64_t end_pts) {
    if(rdp_fixed_rate(t))return sample_rdp_until(t,end_pts,1);
    if(!t->snapshot_ready)return fail(t,"Missing initial audit snapshot");
    if(end_pts<=t->frame->pts) {
        if(t->frame->pts==INT64_MAX)return fail(t,"Audit timeline overflow");
        end_pts=t->frame->pts+1;
    }
    /* A heartbeat bounds packet duration and enables seeking during a long unchanged screen.
     * It never replaces, samples or limits graphical commits arriving faster than nominal fps. */
    while(end_pts-t->frame->pts>HEARTBEAT_US) {
        if(submit_snapshot(t,HEARTBEAT_US))return -1;
        t->frame->pts+=HEARTBEAT_US;
    }
    if(submit_snapshot(t,end_pts-t->frame->pts))return -1;
    t->video_end_pts=end_pts;
    return 0;
}
static int commit_snapshot(audit_task *t,int64_t time) {
    if(rdp_fixed_rate(t)) {
        if(sample_rdp_until(t,time,0))return -1;
        return capture_snapshot(t,t->video_end_pts);
    }
    /* An INIT placeholder at t=0 has no visible lifetime when the first picture also commits at 0. */
    if(t->initial_snapshot&&time==0) { t->initial_snapshot=0;return capture_snapshot(t,0); }
    if(finish_snapshot(t,time))return -1;
    t->initial_snapshot=0;
    return capture_snapshot(t,t->video_end_pts);
}
static int collect_live_output(void *opaque,const uint8_t *data,int length) {
    audit_task *t=opaque;
    if(length<0||(size_t)length>LIVE_OUTPUT_MAX-t->live_output_size)return AVERROR(ENOSPC);
    size_t needed=t->live_output_size+(size_t)length;
    if(needed>t->live_output_capacity) {
        size_t capacity=FFMIN(LIVE_OUTPUT_MAX,FFMAX(needed,t->live_output_capacity*2));
        uint8_t *output=realloc(t->live_output,capacity);
        if(!output)return AVERROR(ENOMEM);
        t->live_output=output;
        t->live_output_capacity=capacity;
    }
    if(length>0)memcpy(t->live_output+t->live_output_size,data,(size_t)length);
    t->live_output_size=needed;
    return length;
}
static int prepare_video(audit_task *t) {
    int status=avformat_alloc_output_context2(&t->format,NULL,"mp4",t->output);if(status<0)return avfail(t,status,"MP4 context");
    const AVCodec *encoder=avcodec_find_encoder_by_name(t->encoder);if(!encoder)return fail(t,"Requested video encoder not available");
    if(encoder->id!=AV_CODEC_ID_H264)return fail(t,"Recording requires an H.264 encoder");
    t->codec=avcodec_alloc_context3(encoder);t->stream=avformat_new_stream(t->format,NULL);t->frame=av_frame_alloc();t->packet=av_packet_alloc();t->pending_packet=av_packet_alloc();
    if(!t->codec||!t->stream||!t->frame||!t->packet||!t->pending_packet)return fail(t,"Cannot allocate encoder");
    t->codec->width=t->canvas_w;t->codec->height=t->canvas_h;t->codec->pix_fmt=AV_PIX_FMT_YUV420P;
    t->codec->time_base=rdp_fixed_rate(t)?(AVRational){1,RDP_FIXED_FPS}:(AVRational){1,1000000};
    t->codec->framerate=(AVRational){t->fps,1};t->codec->bit_rate=(int64_t)t->bitrate*1000;
    t->codec->thread_count=1;t->codec->gop_size=t->fps*2;t->codec->max_b_frames=0;
    if(t->format->oformat->flags&AVFMT_GLOBALHEADER)t->codec->flags|=AV_CODEC_FLAG_GLOBAL_HEADER;
    if(!strcmp(t->encoder,"libx264")){av_opt_set(t->codec->priv_data,"preset","ultrafast",0);av_opt_set(t->codec->priv_data,"tune","zerolatency",0);}
    status=avcodec_open2(t->codec,encoder,NULL);if(status<0)return avfail(t,status,"Opening H.264 encoder");
    status=avcodec_parameters_from_context(t->stream->codecpar,t->codec);if(status<0)return avfail(t,status,"MP4 video parameters");
    t->stream->time_base=t->codec->time_base;
    if(rdp_fixed_rate(t))t->stream->avg_frame_rate=t->codec->framerate;
    t->frame->format=t->codec->pix_fmt;t->frame->width=t->canvas_w;t->frame->height=t->canvas_h;
    status=av_frame_get_buffer(t->frame,32);if(status<0)return avfail(t,status,"Allocating YUV frame");
    t->sws=sws_getContext(t->canvas_w,t->canvas_h,AV_PIX_FMT_BGRA,t->canvas_w,t->canvas_h,AV_PIX_FMT_YUV420P,SWS_FAST_BILINEAR,NULL,NULL,NULL);
    if(!t->sws)return fail(t,"Cannot create pixel converter");
    if(t->live) {
        uint8_t *buffer=av_malloc(32768);
        if(!buffer)return fail(t,"Cannot allocate fMP4 buffer");
        t->format->pb=avio_alloc_context(buffer,32768,1,t,NULL,collect_live_output,NULL);
        if(!t->format->pb){av_free(buffer);return fail(t,"Cannot create fMP4 output");}
        t->format->flags|=AVFMT_FLAG_CUSTOM_IO;
        AVDictionary *options=NULL;
        av_dict_set(&options,"movflags","empty_moov+default_base_moof+frag_keyframe",0);
        status=avformat_write_header(t->format,&options);
        av_dict_free(&options);
        return status<0?avfail(t,status,"fMP4 header"):0;
    }
    status=avio_open(&t->format->pb,t->output,AVIO_FLAG_WRITE);if(status<0)return avfail(t,status,"Opening MP4 output");
    status=avformat_write_header(t->format,NULL);if(status<0)return avfail(t,status,"MP4 header");return 0;
}
static int read_record(audit_task *t,uint8_t header[32],uint8_t **payload,uint64_t expected,int64_t *time) {
    size_t n=fread(header,1,32,t->input);if(n==0&&feof(t->input))return 0;
    if(n!=32)return fail(t,"Truncated audit header");
    uint32_t length=be32(header+24);
    uint32_t magic=be32(header);
    if(expected==1&&!t->magic&&(magic==MAGIC||magic==RDP_MAGIC))t->magic=magic;
    if(!t->magic||magic!=t->magic||header[4]!=1||be16(header+6)!=0||be64(header+8)!=expected||length>LIMIT)return fail(t,"Invalid audit header or sequence");
    uint64_t timestamp=be64(header+16);if(timestamp>INT64_MAX||(int64_t)timestamp<*time)return fail(t,"Invalid audit timeline");*time=(int64_t)timestamp;
    *payload=length?malloc(length):NULL;if(length&&!*payload)return fail(t,"Audit allocation failed");
    if(length&&fread(*payload,1,length,t->input)!=length){free(*payload);*payload=NULL;return fail(t,"Truncated audit payload");}
    uLong crc=crc32(0,header,28);if(length)crc=crc32(crc,*payload,length);
    if((uint32_t)crc!=be32(header+28)){free(*payload);*payload=NULL;return fail(t,"Audit checksum mismatch");}return 1;
}
static int scan(audit_task *t) {
    uint8_t header[32],*payload=NULL;uint64_t seq=1;int64_t time=0;int ended=0,initialized=0,dirty=0;uint32_t frame_id=0;
    for(;;){if(atomic_load(&t->cancelled))return fail(t,"Recording cancelled");int status=read_record(t,header,&payload,seq++,&time);if(status<0)return -1;if(!status)break;
        uint32_t length=be32(header+24);int type=header[5];int w=0,h=0;
        if(ended){free(payload);return fail(t,"Audit data after END");}
        if(!initialized&&type!=1){free(payload);return fail(t,"Audit must begin with INIT");}
        if(type==1){if(initialized||length!=8){free(payload);return fail(t,"Invalid INIT");}w=(int)be32(payload);h=(int)be32(payload+4);initialized=1;}
        else if(t->magic==RDP_MAGIC) {
            if(type==2) {
                if(length<4){free(payload);return fail(t,"Truncated RDP command record");}
                uint32_t op=be32(payload);
                if(op<1||op>14){free(payload);return fail(t,"Unknown RDP graphics command");}
                if(op==1){if(length!=12){free(payload);return fail(t,"Invalid RDP RESET");}w=(int)be32(payload+4);h=(int)be32(payload+8);}
                if(op==14){if(dirty||length!=12){free(payload);return fail(t,"Nested or invalid RDP START_FRAME");}dirty=1;frame_id=be32(payload+4);}
            }
            else if(type==3){if(length!=4||!dirty||be32(payload)!=frame_id){free(payload);return fail(t,"Invalid RDP FRAME acknowledgement");}dirty=0;}
            else if(type==4||type==6){if(!length||length>1024U*1024U){free(payload);return fail(t,"Invalid RDP metadata record length");}}
            else if(type==5){if(length||dirty){free(payload);return fail(t,"Invalid RDP END or incomplete frame");}ended=1;}
            else {free(payload);return fail(t,"Unknown RDP audit record type");}
        }
        else if(type==2){
            if(length<12){free(payload);return fail(t,"Truncated rectangle record");}
            dirty=1;
            if((int32_t)be32(payload+8)==-223){w=be16(payload+4);h=be16(payload+6);}
        }
        else if(type==3){if(length){free(payload);return fail(t,"Invalid FRAME");}dirty=0;}
        else if(type==4){
            if(dirty||!length||!((payload[0]==4&&length==8)||(payload[0]==5&&length==6)||(payload[0]==6&&length>=8))){free(payload);return fail(t,"Invalid input record");}
        }
        else if(type==5){if(length||dirty){free(payload);return fail(t,"Invalid END or uncommitted frame");}ended=1;}
        else if(type==6){if(length!=4||dirty){free(payload);return fail(t,"Invalid clipboard metadata");}}
        else{free(payload);return fail(t,"Unknown audit record type");}
        if(w||h){if(!dimensions(w,h)){free(payload);return fail(t,"Invalid desktop size");}if(w>t->canvas_w)t->canvas_w=w;if(h>t->canvas_h)t->canvas_h=h;}
        free(payload);payload=NULL;
    }
    if(!initialized||!ended)return fail(t,"Incomplete audit journal: no final END");
    t->last_time=time;t->canvas_w=(t->canvas_w+1)&~1;t->canvas_h=(t->canvas_h+1)&~1;
    rewind(t->input);return 0;
}
audit_task *audit_open(const char *source,const char *output,int fps,int bitrate,const char *encoder) {
    if(!source||!output||!encoder||fps<1||fps>60||bitrate<128||bitrate>50000)return NULL;
    audit_task *t=calloc(1,sizeof(*t));if(!t)return NULL;
    t->source=strdup(source);t->output=strdup(output);t->encoder=strdup(encoder);t->fps=fps;t->bitrate=bitrate;t->last_key_pts=-1;
    if(!t->source||!t->output||!t->encoder){audit_close(t);return NULL;}return t;
}
static int capture_live(audit_task *t) {
    int width,height;
    rdp_graphics_committed_dimensions(t->rdp,&width,&height);
    size_t size=(size_t)width*height*4;
    if(size>t->live_pixels_size) {
        uint8_t *pixels=realloc(t->pixels,size);
        if(!pixels)return fail(t,"Cannot allocate RDP pixels");
        t->pixels=pixels;
        t->live_pixels_size=size;
    }
    if(rdp_graphics_compose_committed(t->rdp,t->pixels,width,height))return fail(t,rdp_graphics_error(t->rdp));
    atomic_fetch_add(&t->live_composites,1);
    t->live_width=width;
    t->live_height=height;
    t->live_pixels_pending=1;
    return 0;
}
static int convert_live(audit_task *t) {
    t->sws=sws_getCachedContext(t->sws,t->live_width,t->live_height,AV_PIX_FMT_BGRA,t->canvas_w,t->canvas_h,
            AV_PIX_FMT_YUV420P,SWS_FAST_BILINEAR,NULL,NULL,NULL);
    if(!t->sws)return fail(t,"Cannot resize audit frame");
    int status=av_frame_make_writable(t->frame);
    if(status<0)return avfail(t,status,"Live audit frame buffer");
    const uint8_t *planes[]={t->pixels,NULL,NULL,NULL};
    int strides[]={t->live_width*4,0,0,0};
    if(sws_scale(t->sws,planes,strides,0,t->live_height,t->frame->data,t->frame->linesize)!=t->canvas_h)
        return fail(t,"Cannot convert live audit frame");
    t->snapshot_ready=1;
    t->live_pixels_pending=0;
    atomic_fetch_add(&t->live_conversions,1);
    return 0;
}
audit_task *audit_live_open(int width,int height) {
    if(!dimensions(width,height))return NULL;
    audit_task *t=calloc(1,sizeof(*t));
    if(!t)return NULL;
    t->live=1;
    t->magic=RDP_MAGIC;
    t->fps=RDP_FIXED_FPS;
    t->bitrate=2000;
    t->encoder=strdup("libx264");
    t->last_key_pts=-1;
    t->canvas_w=(width+1)&~1;
    t->canvas_h=(height+1)&~1;
    t->rdp=rdp_graphics_new(width,height);
    if(!t->encoder||!t->rdp||prepare_video(t)||rdp_graphics_commit(t->rdp)<0||capture_live(t)||convert_live(t)) {
        audit_close(t);
        return NULL;
    }
    t->frame->pts=0;
    return t;
}
int audit_live_advance(audit_task *t,int64_t time_us,int finish) {
    if(t->finished||time_us<0)return fail(t,"Invalid live audit state");
    if(finish&&t->frame_open)return fail(t,"Live audit ended inside a frame");
    int64_t tick=av_rescale_rnd(time_us,RDP_FIXED_FPS,HEARTBEAT_US,AV_ROUND_UP);
    if(tick>=t->frame->pts&&sample_rdp_until(t,time_us,finish))return -1;
    if(time_us>atomic_load(&t->time_us))atomic_store(&t->time_us,time_us);
    if(!finish)return 0;
    int status=avcodec_send_frame(t->codec,NULL);
    if(status<0)return avfail(t,status,"Flushing live H.264 encoder");
    if(drain(t)||write_pending_packet(t,t->video_end_pts))return -1;
    status=av_write_trailer(t->format);
    if(status<0)return avfail(t,status,"Finishing fMP4");
    t->finished=1;
    return 0;
}
static int commit_live(audit_task *task) {
    int changed=rdp_graphics_commit(task->rdp);
    if(changed<0)return fail(task,rdp_graphics_error(task->rdp));
    if(changed)task->live_pixels_pending=1;
    atomic_fetch_add(&task->live_commits,1);
    return 0;
}
int audit_live_command(audit_task *t,const uint8_t *payload,size_t length,int64_t time_us) {
    if(length<4||t->finished)return fail(t,"Invalid live audit command");
    uint32_t opcode=be32(payload);
    if(opcode==14&&(t->frame_open||length!=12))return fail(t,"Invalid live START_FRAME");
    if(audit_live_advance(t,time_us,0))return -1;
    if(rdp_graphics_command(t->rdp,payload,length))return fail(t,rdp_graphics_error(t->rdp));
    atomic_fetch_add(&t->live_commands,1);
    if(opcode==14){t->frame_open=1;t->live_frame_id=be32(payload+4);}
    return t->frame_open?0:commit_live(t);
}
int audit_live_frame(audit_task *t,uint32_t frame_id,int64_t time_us) {
    if(!t->frame_open||frame_id!=t->live_frame_id)return fail(t,"Invalid live FRAME");
    if(audit_live_advance(t,time_us,0))return -1;
    t->frame_open=0;
    atomic_fetch_add(&t->live_frames,1);
    return commit_live(t);
}
void audit_live_stats(audit_task *task,int64_t values[12]) {
    values[0]=atomic_load(&task->live_commands);values[1]=atomic_load(&task->live_frames);
    values[2]=atomic_load(&task->live_commits);values[3]=atomic_load(&task->live_composites);
    values[4]=atomic_load(&task->live_conversions);values[5]=atomic_load(&task->frames);
    rdp_graphics_stats(task->rdp,values+6);
    values[10]=atomic_load(&task->time_us);values[11]=1;
}
int audit_live_output(audit_task *t,const uint8_t **data,size_t *length) {
    avio_flush(t->format->pb);
    if(t->format->pb->error<0)return avfail(t,t->format->pb->error,"Collecting fMP4 output");
    *data=t->live_output;
    *length=t->live_output_size;
    t->live_output_size=0;
    return 0;
}
int audit_run(audit_task *t) {
    int expected=0;if(!atomic_compare_exchange_strong(&t->state,&expected,1))return fail(t,"Task already executed");
    t->input=open_file(t->source);if(!t->input){fail(t,"Cannot open audit journal");goto error;}
    if(scan(t))goto error;
    t->pixels=calloc((size_t)t->canvas_w*t->canvas_h,4);t->composite=malloc((size_t)t->canvas_w*t->canvas_h*4);
    if(!t->pixels||!t->composite){fail(t,"Framebuffer allocation failed");goto error;}
    if(prepare_video(t))goto error;
    uint8_t header[32],*payload=NULL;uint64_t seq=1;int64_t time=0;int dirty=0;
    for(;;){int status=read_record(t,header,&payload,seq++,&time);if(status<0)goto error;if(!status)break;
        int type=header[5];uint32_t length=be32(header+24);status=0;
        if(atomic_load(&t->cancelled))status=fail(t,"Recording cancelled");
        else if(type==1){t->width=(int)be32(payload);t->height=(int)be32(payload+4);
            if(t->magic==RDP_MAGIC){t->rdp=rdp_graphics_new(t->width,t->height);if(!t->rdp)status=fail(t,"Cannot allocate RDP graphics state");}
            if(!status){status=capture_snapshot(t,0);t->initial_snapshot=1;}}
        else if(t->magic==RDP_MAGIC) {
            if(type==2) {
                uint32_t op=be32(payload);
                if(!status&&rdp_graphics_command(t->rdp,payload,length))status=fail(t,rdp_graphics_error(t->rdp));
                if(!status&&op==14)dirty=1;
                if(!status&&!dirty) {
                    if(rdp_graphics_compose(t->rdp,t->pixels,t->canvas_w,t->canvas_h))status=fail(t,rdp_graphics_error(t->rdp));
                    else status=commit_snapshot(t,time);
                }
            }
            else if(type==3) {
                if(rdp_graphics_compose(t->rdp,t->pixels,t->canvas_w,t->canvas_h))status=fail(t,rdp_graphics_error(t->rdp));
                if(!status)status=commit_snapshot(t,time);
                dirty=0;
            }
            else if(type==5)status=finish_snapshot(t,time);
            else if(type!=4&&type!=6)status=fail(t,"Unknown RDP audit record type");
        }
        else if(type==2){status=decode_rect(t,payload,length);dirty=1;}
        else if(type==3){if(length)status=fail(t,"Invalid FRAME");else status=commit_snapshot(t,time);dirty=0;}
        else if(type==4){if(dirty)status=fail(t,"Input inside incomplete framebuffer transaction");else if(length==6&&payload[0]==5){t->mouse_x=be16(payload+2);t->mouse_y=be16(payload+4);if(t->cursor)status=commit_snapshot(t,time);}}
        else if(type==5){if(dirty)status=fail(t,"Uncommitted framebuffer transaction");else status=finish_snapshot(t,time);}
        else if(type!=6)status=fail(t,"Unknown audit record type");
        free(payload);payload=NULL;if(status)goto error;
        atomic_store(&t->records,(long long)seq-1);atomic_store(&t->time_us,time);
    }
    int status=avcodec_send_frame(t->codec,NULL);if(status<0){avfail(t,status,"Flushing encoder");goto error;}
    if(drain(t))goto error;
    if(write_pending_packet(t,t->video_end_pts))goto error;
    status=av_write_trailer(t->format);if(status<0){avfail(t,status,"Finalizing MP4");goto error;}
    status=avio_closep(&t->format->pb);if(status<0){avfail(t,status,"Closing MP4");goto error;}
    atomic_store(&t->state,2);return 0;
error: atomic_store(&t->state,atomic_load(&t->cancelled)?4:3);return -1;
}
void audit_cancel(audit_task *t){atomic_store(&t->cancelled,1);}
void audit_progress(audit_task *t,int64_t values[4]){values[0]=atomic_load(&t->records);values[1]=atomic_load(&t->time_us);values[2]=atomic_load(&t->frames);values[3]=atomic_load(&t->state);}
const char *audit_error(audit_task *t){return t->error;}
void audit_close(audit_task *t){if(!t)return;if(t->input)fclose(t->input);if(t->inflate_ready)inflateEnd(&t->inflater);
    rdp_graphics_free(t->rdp);
    sws_freeContext(t->sws);av_frame_free(&t->frame);av_packet_free(&t->packet);av_packet_free(&t->pending_packet);avcodec_free_context(&t->codec);
    if(t->format){if(t->format->pb){
        if(t->live){av_freep(&t->format->pb->buffer);avio_context_free(&t->format->pb);}
        else avio_closep(&t->format->pb);
    }avformat_free_context(t->format);}
    free(t->live_output);
    free(t->source);free(t->output);free(t->encoder);free(t->pixels);free(t->composite);free(t->cursor);free(t->mask);free(t);}
