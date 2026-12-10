/* SMRG graphics state, independent of the live FreeRDP connection.
 * Planar RLE and YCoCg decoding follows the RDP6 codec and the FreeRDP
 * reference implementation (Apache-2.0):
 * Copyright 2013 Marc-Andre Moreau <marcandre.moreau@gmail.com>
 * Copyright 2016 Armin Novak and Thincast Technologies GmbH
 * Copyright 2014 Hewlett-Packard Development Company, L.P. (YCoCg)
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *     https://www.apache.org/licenses/LICENSE-2.0
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
#include "rdp_graphics.h"
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <libavcodec/avcodec.h>
#include <libswscale/swscale.h>

#define MAX_W 7680U
#define MAX_H 4320U
#define MAX_SURFACES 256
#define MAX_CACHES 4096
#define MEMORY_LIMIT (512U * 1024U * 1024U)
#define CACHE_LIMIT (256U * 1024U * 1024U)

typedef struct avc_context {
    uint32_t id;
    AVCodecContext *decoder;
    struct SwsContext *converter;
    struct avc_context *next;
} avc_context;
typedef struct {
    size_t references, charge;
    uint8_t pixels[];
} pixel_buffer;
typedef struct {
    uint32_t id, width, height, format, x, y, target_w, target_h;
    uint64_t order;
    uint8_t *pixels;
    pixel_buffer *buffer;
    avc_context *decoders;
} surface;
typedef struct { uint32_t id, width, height; uint8_t *pixels; } cache;
typedef struct { const uint8_t *data; size_t size, pos; int failed; } reader;
struct rdp_graphics {
    uint32_t width, height;
    surface surfaces[MAX_SURFACES];
    cache caches[MAX_CACHES];
    size_t allocated, cache_bytes, peak_allocated;
    uint64_t snapshot_detaches, snapshot_copy_bytes;
    struct rdp_graphics *committed;
    pixel_buffer *reusable;
    int dirty;
    unsigned decoder_count;
    uint64_t order;
    uint8_t *cursor;
    pixel_buffer *cursor_buffer;
    uint32_t cursor_w, cursor_h, hot_x, hot_y, mouse_x, mouse_y;
    char error[512];
};
static uint32_t be32(const uint8_t *p) { return ((uint32_t)p[0]<<24)|((uint32_t)p[1]<<16)|((uint32_t)p[2]<<8)|p[3]; }
static uint32_t le32(const uint8_t *p) { return ((uint32_t)p[3]<<24)|((uint32_t)p[2]<<16)|((uint32_t)p[1]<<8)|p[0]; }
static uint16_t le16(const uint8_t *p) { return (uint16_t)(p[0]|(p[1]<<8)); }
static const uint8_t *take(reader *r, size_t count) {
    if (count > r->size-r->pos) { r->failed=1; return NULL; }
    const uint8_t *p=r->data+r->pos; r->pos+=count; return p;
}
static uint32_t u32(reader *r) { const uint8_t *p=take(r,4); return p?be32(p):0; }
static int fail(rdp_graphics *g,const char *message) { snprintf(g->error,sizeof(g->error),"%s",message); return -1; }
static int avfail(rdp_graphics *g,int code,const char *where) {
    char detail[128]; av_strerror(code,detail,sizeof(detail));
    snprintf(g->error,sizeof(g->error),"%s: %s",where,detail); return -1;
}
static int dimensions(uint32_t w,uint32_t h) { return w&&h&&w<=MAX_W&&h<=MAX_H; }
static int pixel_format(uint32_t format) { return format==0x20||format==0x21; }
static int region(uint32_t width,uint32_t height,uint32_t l,uint32_t t,uint32_t r,uint32_t b) {
    return l<r&&t<b&&r<=width&&b<=height;
}
static surface *find_surface(rdp_graphics *g,uint32_t id) {
    if(id>UINT16_MAX)return NULL;
    for(int i=0;i<MAX_SURFACES;i++)if(g->surfaces[i].pixels&&g->surfaces[i].id==id)return &g->surfaces[i];
    return NULL;
}
static cache *find_cache(rdp_graphics *g,uint32_t id) {
    if(id>UINT16_MAX)return NULL;
    for(int i=0;i<MAX_CACHES;i++)if(g->caches[i].pixels&&g->caches[i].id==id)return &g->caches[i];
    return NULL;
}
static void free_context(rdp_graphics *g,avc_context *decoder) {
    avcodec_free_context(&decoder->decoder);sws_freeContext(decoder->converter);free(decoder);g->decoder_count--;
}
static void free_decoders(rdp_graphics *g,surface *s) {
    avc_context *p=s->decoders;
    while(p){avc_context *next=p->next;free_context(g,p);p=next;}
    s->decoders=NULL;
}
static void discard_reusable(rdp_graphics *graphics) {
    if(!graphics->reusable)return;
    graphics->allocated-=graphics->reusable->charge;
    free(graphics->reusable);graphics->reusable=NULL;
}
static void release_buffer(rdp_graphics *graphics,pixel_buffer *buffer) {
    if(!buffer||--buffer->references)return;
    if(graphics->committed&&(!graphics->reusable||graphics->reusable->charge<buffer->charge)) {
        discard_reusable(graphics);graphics->reusable=buffer;
    }else {graphics->allocated-=buffer->charge;free(buffer);}
}
static void free_surface(rdp_graphics *g,surface *s) {
    release_buffer(g,s->buffer);free_decoders(g,s);memset(s,0,sizeof(*s));
}
static void free_cache(rdp_graphics *g,cache *c) {
    if(c->pixels){size_t bytes=(size_t)c->width*c->height*4;g->allocated-=bytes;g->cache_bytes-=bytes;}
    free(c->pixels);memset(c,0,sizeof(*c));
}
static uint8_t *allocate(rdp_graphics *g,size_t size) {
    if(size>MEMORY_LIMIT-g->allocated)discard_reusable(g);
    if(size>MEMORY_LIMIT-g->allocated){fail(g,"RDP surface/cache memory limit exceeded");return NULL;}
    uint8_t *p=calloc(size,1);if(!p){fail(g,"RDP graphics allocation failed");return NULL;}
    g->allocated+=size;if(g->allocated>g->peak_allocated)g->peak_allocated=g->allocated;return p;
}
static pixel_buffer *allocate_buffer(rdp_graphics *graphics,size_t size) {
    if(graphics->reusable&&graphics->reusable->charge==sizeof(pixel_buffer)+size) {
        pixel_buffer *buffer=graphics->reusable;graphics->reusable=NULL;
        buffer->references=1;return buffer;
    }
    pixel_buffer *buffer=(pixel_buffer *)allocate(graphics,sizeof(*buffer)+size);
    if(buffer){buffer->references=1;buffer->charge=sizeof(*buffer)+size;}
    return buffer;
}
static int writable_surface(rdp_graphics *graphics,surface *target,int preserve) {
    if(target->buffer->references==1)return 0;
    size_t size=(size_t)target->width*target->height*4;
    pixel_buffer *buffer=allocate_buffer(graphics,size);if(!buffer)return -1;
    if(preserve){memcpy(buffer->pixels,target->pixels,size);graphics->snapshot_copy_bytes+=size;}
    graphics->snapshot_detaches++;
    release_buffer(graphics,target->buffer);target->buffer=buffer;target->pixels=buffer->pixels;
    return 0;
}
static void opaque(uint8_t *pixels,size_t count) { for(size_t i=0;i<count;i++)pixels[i*4+3]=255; }
static void blit(uint8_t *dst,uint32_t dw,uint32_t dx,uint32_t dy,const uint8_t *src,uint32_t sw,
                 uint32_t sx,uint32_t sy,uint32_t w,uint32_t h) {
    for(uint32_t y=0;y<h;y++)memcpy(dst+((size_t)(dy+y)*dw+dx)*4,src+((size_t)(sy+y)*sw+sx)*4,(size_t)w*4);
}
static int create_surface(rdp_graphics *g,reader *r) {
    uint32_t id=u32(r);
    uint32_t w=u32(r);
    uint32_t h=u32(r);
    uint32_t format=u32(r);
    if(r->failed||id>UINT16_MAX||!dimensions(w,h)||!pixel_format(format)||find_surface(g,id))return fail(g,"Invalid or duplicate RDP surface");
    surface *s=NULL;for(int i=0;i<MAX_SURFACES;i++)if(!g->surfaces[i].pixels){s=&g->surfaces[i];break;}
    if(!s)return fail(g,"Too many RDP surfaces");
    pixel_buffer *buffer=allocate_buffer(g,(size_t)w*h*4);if(!buffer)return -1;
    s->buffer=buffer;s->pixels=buffer->pixels;s->id=id;s->width=w;s->height=h;s->format=format;
    memset(s->pixels,255,(size_t)w*h*4);return 0;
}
static int planar_plane(reader *r,uint8_t *dst,uint32_t w,uint32_t h,int compressed) {
    size_t size=(size_t)w*h;
    if(!compressed){const uint8_t *p=take(r,size);if(!p)return -1;memcpy(dst,p,size);return 0;}
    for(uint32_t y=0;y<h;y++) {
        uint32_t x=0;int delta=0;
        while(x<w) {
            const uint8_t *p=take(r,1);if(!p)return -1;
            uint32_t raw=*p>>4,run=*p&15;
            if(run==1){run=raw+16;raw=0;}else if(run==2){run=raw+32;raw=0;}
            if(raw+run==0||raw+run>w-x)return -1;
            p=take(r,raw);if(!p)return -1;
            for(uint32_t i=0;i<raw;i++,x++) {
                delta=y?((p[i]&1)?-(int)((p[i]>>1)+1):(int)(p[i]>>1)):p[i];
                dst[(size_t)y*w+x]=(uint8_t)((y?dst[(size_t)(y-1)*w+x]:0)+delta);
            }
            for(uint32_t i=0;i<run;i++,x++)dst[(size_t)y*w+x]=(uint8_t)((y?dst[(size_t)(y-1)*w+x]:0)+delta);
        }
    }
    return 0;
}
static uint8_t clip(int v) { return (uint8_t)(v<0?0:v>255?255:v); }
static int decode_planar(rdp_graphics *g,surface *s,const uint8_t *data,size_t length,
                         uint32_t left,uint32_t top,uint32_t w,uint32_t h,uint32_t format) {
    if(length<1)return fail(g,"Truncated RDP planar header");
    uint8_t header=data[0];int cll=header&7,cs=(header&8)!=0,rle=(header&16)!=0,alpha=(header&32)==0;
    if((header&192)||(!cll&&cs))return fail(g,"Invalid RDP planar flags");
    size_t count=(size_t)w*h;uint32_t cw=cs?(w+1)/2:w,ch=cs?(h+1)/2:h;
    size_t chroma=(size_t)cw*ch,total=count*(alpha?2:1)+chroma*2;
    if(total>128U*1024U*1024U)return fail(g,"RDP planar scratch memory limit exceeded");
    uint8_t *buffer=malloc(total);if(!buffer)return fail(g,"RDP planar allocation failed");
    uint8_t *a=alpha?buffer:NULL,*red=buffer+(alpha?count:0),*green=red+count,*blue=green+chroma;
    reader r={data,length,1,0};int status=0;
    if((alpha&&planar_plane(&r,a,w,h,rle))||planar_plane(&r,red,w,h,rle)||planar_plane(&r,green,cw,ch,rle)||planar_plane(&r,blue,cw,ch,rle))status=fail(g,"Malformed RDP planar plane");
    if(!status&&r.pos!=r.size&&(rle||r.size-r.pos!=1))status=fail(g,"Trailing RDP planar bytes");
    if(!status)for(uint32_t y=0;y<h;y++)for(uint32_t x=0;x<w;x++) {
        size_t i=(size_t)y*w+x,c=(size_t)(cs?y/2:y)*cw+(cs?x/2:x);
        uint8_t *p=s->pixels+((size_t)(top+y)*s->width+left+x)*4;
        if(!cll){p[0]=blue[c];p[1]=green[c];p[2]=red[i];}
        else {
            int cg=(int8_t)(uint8_t)(blue[c]<<(cll-1)),co=(int8_t)(uint8_t)(green[c]<<(cll-1));
            int yy=red[i],t=yy-cg;p[0]=clip(t+co);p[1]=clip(yy+cg);p[2]=clip(t-co);
        }
        p[3]=(alpha&&format==0x21)?a[i]:255;
    }
    free(buffer);return status;
}
static int decode_avc420(rdp_graphics *g,surface *s,const uint8_t *data,size_t length,uint32_t context) {
    if(length<4)return fail(g,"Truncated RDP AVC420 metadata");
    uint32_t count=le32(data);
    if(count>(length-4)/10)return fail(g,"Invalid RDP AVC420 region count");
    size_t offset=4+(size_t)count*10;
    if(offset==length||length-offset>INT_MAX)return fail(g,"Missing RDP AVC420 bitstream");
    for(uint32_t i=0;i<count;i++) {
        const uint8_t *p=data+4+(size_t)i*8;
        if(!region(s->width,s->height,le16(p),le16(p+2),le16(p+4),le16(p+6)))return fail(g,"RDP AVC420 region outside surface");
    }
    avc_context *decoder=s->decoders;
    while(decoder&&decoder->id!=context)decoder=decoder->next;
    if(!decoder) {
        if(g->decoder_count>=256)return fail(g,"Too many RDP H.264 decoder contexts");
        decoder=calloc(1,sizeof(*decoder));if(!decoder)return fail(g,"H.264 context allocation failed");
        decoder->id=context;decoder->next=s->decoders;s->decoders=decoder;g->decoder_count++;
        const AVCodec *codec=avcodec_find_decoder(AV_CODEC_ID_H264);if(!codec)return fail(g,"H.264 decoder unavailable");
        decoder->decoder=avcodec_alloc_context3(codec);if(!decoder->decoder)return fail(g,"H.264 decoder allocation failed");
        decoder->decoder->thread_count=1;decoder->decoder->flags|=AV_CODEC_FLAG_LOW_DELAY;decoder->decoder->max_pixels=(int64_t)MAX_W*MAX_H;
        int result=avcodec_open2(decoder->decoder,codec,NULL);if(result<0)return avfail(g,result,"Opening RDP H.264 decoder");
    }
    AVPacket *packet=av_packet_alloc();AVFrame *frame=av_frame_alloc();
    if(!packet||!frame){av_packet_free(&packet);av_frame_free(&frame);return fail(g,"RDP H.264 frame allocation failed");}
    int result=av_new_packet(packet,(int)(length-offset));
    if(result>=0){memcpy(packet->data,data+offset,length-offset);result=avcodec_send_packet(decoder->decoder,packet);}
    av_packet_free(&packet);
    if(result<0){av_frame_free(&frame);return avfail(g,result,"Submitting RDP H.264 packet");}
    result=avcodec_receive_frame(decoder->decoder,frame);
    if(result<0){av_frame_free(&frame);return avfail(g,result,"Decoding RDP H.264 frame");}
    if(frame->width<(int)s->width||frame->height<(int)s->height||frame->width>(int)MAX_W||frame->height>(int)MAX_H||frame->decode_error_flags) {
        av_frame_free(&frame);return fail(g,"Invalid or damaged RDP H.264 frame dimensions");
    }
    size_t bytes=(size_t)frame->width*frame->height*4;
    if(bytes>128U*1024U*1024U){av_frame_free(&frame);return fail(g,"RDP H.264 scratch memory limit exceeded");}
    uint8_t *pixels=malloc(bytes);if(!pixels){av_frame_free(&frame);return fail(g,"RDP H.264 pixels allocation failed");}
    decoder->converter=sws_getCachedContext(decoder->converter,frame->width,frame->height,(enum AVPixelFormat)frame->format,
                                      frame->width,frame->height,AV_PIX_FMT_BGRA,SWS_POINT,NULL,NULL,NULL);
    int status=0;
    if(!decoder->converter)status=fail(g,"Cannot convert RDP H.264 pixels");
    if(!status) {
        int colorspace=frame->colorspace==AVCOL_SPC_BT709?SWS_CS_ITU709:SWS_CS_ITU601;
        const int *coeff=sws_getCoefficients(colorspace);
        sws_setColorspaceDetails(decoder->converter,coeff,frame->color_range==AVCOL_RANGE_JPEG,coeff,1,0,1<<16,1<<16);
        uint8_t *planes[4]={pixels,NULL,NULL,NULL};int strides[4]={frame->width*4,0,0,0};
        if(sws_scale(decoder->converter,(const uint8_t *const*)frame->data,frame->linesize,0,frame->height,planes,strides)!=frame->height)status=fail(g,"RDP H.264 pixel conversion failed");
        if(!status)for(uint32_t i=0;i<count;i++) {
            const uint8_t *p=data+4+(size_t)i*8;uint32_t l=le16(p),t=le16(p+2),r=le16(p+4),b=le16(p+6);
            blit(s->pixels,s->width,l,t,pixels,(uint32_t)frame->width,l,t,r-l,b-t);
        }
    }
    free(pixels);av_frame_unref(frame);
    if(!status) {
        result=avcodec_receive_frame(decoder->decoder,frame);
        if(result!=AVERROR(EAGAIN)&&result!=AVERROR_EOF)status=fail(g,"RDP AVC420 packet produced ambiguous extra frames");
    }
    av_frame_free(&frame);return status;
}
static int surface_command(rdp_graphics *g,reader *r) {
    uint32_t id=u32(r);
    uint32_t codec=u32(r);
    uint32_t context=u32(r);
    uint32_t format=u32(r);
    uint32_t l=u32(r);
    uint32_t t=u32(r);
    uint32_t rr=u32(r);
    uint32_t b=u32(r);
    uint32_t w=u32(r);
    uint32_t h=u32(r);
    uint32_t length=u32(r);
    const uint8_t *data=take(r,length);surface *s=find_surface(g,id);
    if(r->failed||!s||!pixel_format(format)||!region(s->width,s->height,l,t,rr,b)||w!=rr-l||h!=b-t)return fail(g,"Invalid RDP surface command region");
    if(codec!=0&&codec!=10&&codec!=11)return fail(g,"Unsupported RDP graphics codec in audit journal");
    if(writable_surface(g,s,codec==11||l||t||w!=s->width||h!=s->height))return -1;
    if(codec==0) {
        if(length!=(size_t)w*h*4)return fail(g,"Invalid uncompressed RDP surface length");
        blit(s->pixels,s->width,l,t,data,w,0,0,w,h);
        if(format==0x20)for(uint32_t y=0;y<h;y++)opaque(s->pixels+((size_t)(t+y)*s->width+l)*4,w);
        return 0;
    }
    if(codec==10)return decode_planar(g,s,data,length,l,t,w,h,s->format);
    if(codec==11)return decode_avc420(g,s,data,length,context);
    return fail(g,"Unsupported RDP graphics codec in audit journal");
}
static int solid_fill(rdp_graphics *g,reader *r) {
    surface *s=find_surface(g,u32(r));
    uint32_t color=u32(r);
    uint32_t count=u32(r);
    if(r->failed||!s||!count||count>65536||count>(r->size-r->pos)/16)return fail(g,"Invalid RDP fill");
    int preserve=count!=1||be32(r->data+r->pos)||be32(r->data+r->pos+4)
            ||be32(r->data+r->pos+8)!=s->width||be32(r->data+r->pos+12)!=s->height;
    if(writable_surface(g,s,preserve))return -1;
    uint8_t pixel[4]={(uint8_t)(color>>24),(uint8_t)(color>>16),(uint8_t)(color>>8),(uint8_t)color};
    if(s->format==0x20)pixel[3]=255;
    for(uint32_t i=0;i<count;i++) {
        uint32_t l=u32(r);
        uint32_t t=u32(r);
        uint32_t rr=u32(r);
        uint32_t b=u32(r);
        if(!region(s->width,s->height,l,t,rr,b))return fail(g,"RDP fill outside surface");
        for(uint32_t y=t;y<b;y++)for(uint32_t x=l;x<rr;x++)memcpy(s->pixels+((size_t)y*s->width+x)*4,pixel,4);
    }
    return 0;
}
static int copy_surface(rdp_graphics *g,reader *r) {
    surface *src=find_surface(g,u32(r));
    surface *dst=find_surface(g,u32(r));
    uint32_t l=u32(r);
    uint32_t t=u32(r);
    uint32_t rr=u32(r);
    uint32_t b=u32(r);
    uint32_t count=u32(r);
    if(r->failed||!src||!dst||!region(src->width,src->height,l,t,rr,b)||!count||count>65536||count>(r->size-r->pos)/8)return fail(g,"Invalid RDP surface copy");
    uint32_t w=rr-l,h=b-t;size_t bytes=(size_t)w*h*4;
    if(bytes>128U*1024U*1024U)return fail(g,"RDP copy scratch memory limit exceeded");
    uint8_t *snapshot=malloc(bytes);if(!snapshot)return fail(g,"RDP copy allocation failed");
    blit(snapshot,w,0,0,src->pixels,src->width,l,t,w,h);
    if(writable_surface(g,dst,1)){free(snapshot);return -1;}
    int status=0;
    for(uint32_t i=0;i<count;i++) {
        uint32_t x=u32(r);
        uint32_t y=u32(r);
        if(x>dst->width||y>dst->height||w>dst->width-x||h>dst->height-y){status=fail(g,"RDP copy outside destination");break;}
        blit(dst->pixels,dst->width,x,y,snapshot,w,0,0,w,h);
        if(dst->format==0x20)for(uint32_t row=0;row<h;row++)opaque(dst->pixels+((size_t)(y+row)*dst->width+x)*4,w);
    }
    free(snapshot);return status;
}
static int store_cache(rdp_graphics *g,reader *r) {
    surface *s=find_surface(g,u32(r));
    uint32_t id=u32(r);
    uint32_t l=u32(r);
    uint32_t t=u32(r);
    uint32_t rr=u32(r);
    uint32_t b=u32(r);
    if(r->failed||!s||id>UINT16_MAX||!region(s->width,s->height,l,t,rr,b))return fail(g,"Invalid RDP cache store");
    cache *c=find_cache(g,id);
    if(c)free_cache(g,c);else for(int i=0;i<MAX_CACHES;i++)if(!g->caches[i].pixels){c=&g->caches[i];break;}
    if(!c)return fail(g,"Too many RDP cache entries");
    uint32_t w=rr-l,h=b-t;size_t bytes=(size_t)w*h*4;
    if(bytes>CACHE_LIMIT-g->cache_bytes)return fail(g,"RDP graphics cache memory limit exceeded");
    uint8_t *pixels=allocate(g,bytes);if(!pixels)return -1;
    g->cache_bytes+=bytes;c->pixels=pixels;c->id=id;c->width=w;c->height=h;blit(pixels,w,0,0,s->pixels,s->width,l,t,w,h);return 0;
}
static int blit_cache(rdp_graphics *g,reader *r) {
    cache *c=find_cache(g,u32(r));surface *s=find_surface(g,u32(r));uint32_t count=u32(r);
    if(r->failed||!c||!s||!count||count>65536||count>(r->size-r->pos)/8)return fail(g,"Invalid RDP cache blit");
    if(writable_surface(g,s,1))return -1;
    for(uint32_t i=0;i<count;i++) {
        uint32_t x=u32(r);
        uint32_t y=u32(r);
        if(x>s->width||y>s->height||c->width>s->width-x||c->height>s->height-y)return fail(g,"RDP cache blit outside surface");
        blit(s->pixels,s->width,x,y,c->pixels,c->width,0,0,c->width,c->height);
        if(s->format==0x20)for(uint32_t row=0;row<c->height;row++)opaque(s->pixels+((size_t)(y+row)*s->width+x)*4,c->width);
    }
    return 0;
}
static int set_cursor(rdp_graphics *g,reader *r) {
    uint32_t w=u32(r);
    uint32_t h=u32(r);
    uint32_t hot_x=u32(r);
    uint32_t hot_y=u32(r);
    uint32_t length=u32(r);
    const uint8_t *pixels=take(r,length);
    if(r->failed||w>512||h>512||(!w)!=(!h)||length!=(size_t)w*h*4||(w&&(hot_x>=w||hot_y>=h)))return fail(g,"Invalid RDP cursor");
    pixel_buffer *buffer=length?allocate_buffer(g,length):NULL;if(length&&!buffer)return -1;
    if(length)memcpy(buffer->pixels,pixels,length);
    release_buffer(g,g->cursor_buffer);g->cursor_buffer=buffer;g->cursor=buffer?buffer->pixels:NULL;
    g->cursor_w=w;g->cursor_h=h;g->hot_x=hot_x;g->hot_y=hot_y;return 0;
}
rdp_graphics *rdp_graphics_new(int width,int height) {
    if(width<1||height<1||!dimensions((uint32_t)width,(uint32_t)height))return NULL;
    rdp_graphics *g=calloc(1,sizeof(*g));if(g){g->width=(uint32_t)width;g->height=(uint32_t)height;g->dirty=1;}return g;
}
int rdp_graphics_command(rdp_graphics *g,const uint8_t *data,size_t size) {
    reader r={data,size,0,0};uint32_t op=u32(&r);int status=0;
    if(r.failed)return fail(g,"Truncated RDP graphics command");
    switch(op) {
        case 1: {
            uint32_t w=u32(&r);
            uint32_t h=u32(&r);
            if(r.failed||!dimensions(w,h)){status=fail(g,"Invalid RDP desktop reset");break;}
            g->width=w;g->height=h;
            /* MS-RDPEGFX RESET preserves existing surfaces and mappings. */
            for(int i=0;i<MAX_SURFACES;i++) {
                surface *s=&g->surfaces[i];
                if(s->pixels) {
                    if(writable_surface(g,s,0)){status=-1;break;}
                    memset(s->pixels,255,(size_t)s->width*s->height*4);
                }
                free_decoders(g,s);
            }
            break;
        }
        case 2: status=create_surface(g,&r);break;
        case 3: {
            surface *s=find_surface(g,u32(&r));if(!s)status=fail(g,"Deleting unknown RDP surface");else free_surface(g,s);break;
        }
        case 4: {
            surface *s=find_surface(g,u32(&r));
            uint32_t x=u32(&r);
            uint32_t y=u32(&r);
            uint32_t w=u32(&r);
            uint32_t h=u32(&r);
            if(r.failed||!s||x>MAX_W||y>MAX_H||(!w)!=(!h)||(w&&!dimensions(w,h))){status=fail(g,"Invalid RDP surface mapping");break;}
            s->x=x;s->y=y;s->target_w=w?w:s->width;s->target_h=h?h:s->height;s->order=++g->order;break;
        }
        case 5: status=surface_command(g,&r);break;
        case 6: status=solid_fill(g,&r);break;
        case 7: status=copy_surface(g,&r);break;
        case 8: status=store_cache(g,&r);break;
        case 9: status=blit_cache(g,&r);break;
        case 10: { cache *c=find_cache(g,u32(&r));if(c)free_cache(g,c);else status=fail(g,"Evicting unknown RDP cache entry");break; }
        case 11: {
            surface *s=find_surface(g,u32(&r));uint32_t id=u32(&r);
            if(!s)status=fail(g,"Unknown RDP encoding context surface");
            else {
                avc_context **link=&s->decoders;
                while(*link&&(*link)->id!=id)link=&(*link)->next;
                if(*link){avc_context *decoder=*link;*link=decoder->next;free_context(g,decoder);}
            }
            break;
        }
        case 12: status=set_cursor(g,&r);break;
        case 13: {
            g->mouse_x=u32(&r);g->mouse_y=u32(&r);if(g->mouse_x>=g->width||g->mouse_y>=g->height)status=fail(g,"Invalid RDP pointer position");break;
        }
        case 14: (void)u32(&r);(void)u32(&r);break;
        default: status=fail(g,"Unknown RDP graphics command opcode");break;
    }
    if(!status&&(r.failed||r.pos!=r.size))status=fail(g,"Invalid RDP graphics command length");
    if(!status&&op!=8&&op!=10&&op!=11&&op!=14)g->dirty=1;
    return status;
}
void rdp_graphics_dimensions(const rdp_graphics *g,int *width,int *height) {
    *width=(int)g->width;
    *height=(int)g->height;
}
int rdp_graphics_compose(rdp_graphics *g,uint8_t *pixels,int width,int height) {
    if(width<(int)g->width||height<(int)g->height)return fail(g,"RDP desktop exceeds recording canvas");
    surface *background=NULL;
    for(int index=0;index<MAX_SURFACES;index++) {
        surface *candidate=&g->surfaces[index];
        if(candidate->pixels&&candidate->order&&(!background||candidate->order<background->order))background=candidate;
    }
    if(width!=(int)g->width||height!=(int)g->height||!background||background->format!=0x20
            ||background->x||background->y||background->target_w<g->width||background->target_h<g->height) {
        memset(pixels,0,(size_t)width*height*4);opaque(pixels,(size_t)width*height);
    }
    uint64_t previous=0;
    for(int n=0;n<MAX_SURFACES;n++) {
        surface *s=NULL;
        for(int i=0;i<MAX_SURFACES;i++) {
            surface *candidate=&g->surfaces[i];
            if(candidate->pixels&&candidate->order>previous&&(!s||candidate->order<s->order))s=candidate;
        }
        if(!s)break;
        previous=s->order;
        uint32_t w=s->x<g->width?g->width-s->x:0,h=s->y<g->height?g->height-s->y:0;
        if(w>s->target_w)w=s->target_w;
        if(h>s->target_h)h=s->target_h;
        if(s->format==0x20&&s->target_w==s->width&&s->target_h==s->height) {
            for(uint32_t y=0;y<h;y++) {
                uint8_t *dst=pixels+((size_t)(s->y+y)*width+s->x)*4;
                memcpy(dst,s->pixels+(size_t)y*s->width*4,(size_t)w*4);
                opaque(dst,w);
            }
            continue;
        }
        for(uint32_t y=0;y<h;y++)for(uint32_t x=0;x<w;x++) {
            uint32_t sx=(uint32_t)((uint64_t)x*s->width/s->target_w),sy=(uint32_t)((uint64_t)y*s->height/s->target_h);
            const uint8_t *source=s->pixels+((size_t)sy*s->width+sx)*4;uint8_t *dst=pixels+((size_t)(s->y+y)*width+s->x+x)*4;
            if(s->format==0x20||source[3]==255)memcpy(dst,source,3);
            else for(int c=0;c<3;c++)dst[c]=(uint8_t)((source[c]*source[3]+dst[c]*(255-source[3])+127)/255);
            dst[3]=255;
        }
    }
    if(g->cursor)for(uint32_t y=0;y<g->cursor_h;y++)for(uint32_t x=0;x<g->cursor_w;x++) {
        int dx=(int)g->mouse_x-(int)g->hot_x+(int)x,dy=(int)g->mouse_y-(int)g->hot_y+(int)y;
        if(dx<0||dy<0||dx>=(int)g->width||dy>=(int)g->height)continue;
        const uint8_t *source=g->cursor+((size_t)y*g->cursor_w+x)*4;uint8_t *dst=pixels+((size_t)dy*width+dx)*4;
        for(int c=0;c<3;c++)dst[c]=(uint8_t)((source[c]*source[3]+dst[c]*(255-source[3])+127)/255);
    }
    return 0;
}
const char *rdp_graphics_error(const rdp_graphics *g) { return g->error; }
static void clear_committed(rdp_graphics *graphics) {
    if(!graphics->committed)return;
    for(int index=0;index<MAX_SURFACES;index++)release_buffer(graphics,graphics->committed->surfaces[index].buffer);
    release_buffer(graphics,graphics->committed->cursor_buffer);
}
int rdp_graphics_commit(rdp_graphics *graphics) {
    if(!graphics->dirty)return 0;
    if(!graphics->committed) {
        graphics->committed=(rdp_graphics *)allocate(graphics,sizeof(*graphics));
        if(!graphics->committed)return -1;
    }
    clear_committed(graphics);
    rdp_graphics *view=graphics->committed;
    view->width=graphics->width;view->height=graphics->height;view->order=graphics->order;
    for(int index=0;index<MAX_SURFACES;index++) {
        view->surfaces[index]=graphics->surfaces[index];
        view->surfaces[index].decoders=NULL;
        if(view->surfaces[index].buffer)view->surfaces[index].buffer->references++;
    }
    view->cursor_buffer=graphics->cursor_buffer;
    if(view->cursor_buffer)view->cursor_buffer->references++;
    view->cursor=graphics->cursor;view->cursor_w=graphics->cursor_w;view->cursor_h=graphics->cursor_h;
    view->hot_x=graphics->hot_x;view->hot_y=graphics->hot_y;view->mouse_x=graphics->mouse_x;view->mouse_y=graphics->mouse_y;
    graphics->dirty=0;
    return 1;
}
void rdp_graphics_committed_dimensions(const rdp_graphics *graphics,int *width,int *height) {
    rdp_graphics_dimensions(graphics->committed,width,height);
}
int rdp_graphics_compose_committed(rdp_graphics *graphics,uint8_t *pixels,int width,int height) {
    if(!graphics->committed)return fail(graphics,"Missing committed RDP graphics state");
    return rdp_graphics_compose(graphics->committed,pixels,width,height)?fail(graphics,graphics->committed->error):0;
}
void rdp_graphics_stats(const rdp_graphics *graphics,int64_t values[4]) {
    values[0]=(int64_t)graphics->snapshot_detaches;values[1]=(int64_t)graphics->snapshot_copy_bytes;
    values[2]=(int64_t)graphics->allocated;values[3]=(int64_t)graphics->peak_allocated;
}
void rdp_graphics_free(rdp_graphics *g) {
    if(!g)return;
    clear_committed(g);free(g->committed);g->committed=NULL;
    for(int i=0;i<MAX_SURFACES;i++)free_surface(g,&g->surfaces[i]);
    for(int i=0;i<MAX_CACHES;i++)free_cache(g,&g->caches[i]);
    release_buffer(g,g->cursor_buffer);discard_reusable(g);free(g);
}
