#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <stdatomic.h>
#include "audit_core.h"

/* Registry serializes lifecycle changes and prevents stale/fabricated handles from becoming pointers. */
typedef struct entry { jlong id; audit_task *task; int active; struct entry *next; } entry;
static entry *tasks;
static atomic_flag lock = ATOMIC_FLAG_INIT;
static jlong serial;
static void acquire(void){while(atomic_flag_test_and_set_explicit(&lock,memory_order_acquire)){} }
static void release(void){atomic_flag_clear_explicit(&lock,memory_order_release);}
static void exception(JNIEnv *env,const char *message){jclass type=(*env)->FindClass(env,"java/io/IOException");if(type)(*env)->ThrowNew(env,type,message);}
static entry *lookup(jlong id){for(entry *e=tasks;e;e=e->next)if(e->id==id)return e;return NULL;}
#define JNI_METHOD(name) Java_com_monitoring_fortress_audit_nativevideo_NativeVncRecorder_##name
#define LIVE_METHOD(name) Java_com_monitoring_fortress_audit_nativevideo_NativeRdpLiveRecorder_##name
JNIEXPORT jint JNICALL JNI_METHOD(abiVersion)(JNIEnv *env,jclass cls){(void)env;(void)cls;return 2;}
JNIEXPORT jint JNICALL JNI_METHOD(rdpAbiVersion)(JNIEnv *env,jclass cls){(void)env;(void)cls;return 2;}

JNIEXPORT jlong JNICALL LIVE_METHOD(openNative)(JNIEnv *env,jclass cls,jint width,jint height) {
    (void)cls;
    audit_task *task=audit_live_open(width,height);
    if(!task)exception(env,"Cannot initialize live RDP encoder");
    return (jlong)(intptr_t)task;
}
JNIEXPORT void JNICALL LIVE_METHOD(commandNative)(JNIEnv *env,jclass cls,jlong handle,jbyteArray record,jlong time) {
    (void)cls;
    audit_task *task=(audit_task *)(intptr_t)handle;
    jsize length=(*env)->GetArrayLength(env,record);
    if(length<36){exception(env,"Truncated live RDP command");return;}
    jbyte *bytes=(*env)->GetByteArrayElements(env,record,NULL);
    if(!bytes)return;
    int status=audit_live_command(task,(const uint8_t *)bytes+32,(size_t)length-32,time);
    (*env)->ReleaseByteArrayElements(env,record,bytes,JNI_ABORT);
    if(status)exception(env,audit_error(task));
}
JNIEXPORT void JNICALL LIVE_METHOD(frameNative)(JNIEnv *env,jclass cls,jlong handle,jint frame,jlong time) {
    (void)cls;
    audit_task *task=(audit_task *)(intptr_t)handle;
    if(audit_live_frame(task,(uint32_t)frame,time))exception(env,audit_error(task));
}
JNIEXPORT void JNICALL LIVE_METHOD(advanceNative)(JNIEnv *env,jclass cls,jlong handle,jlong time,jboolean finish) {
    (void)cls;
    audit_task *task=(audit_task *)(intptr_t)handle;
    if(audit_live_advance(task,time,finish!=0))exception(env,audit_error(task));
}
JNIEXPORT jbyteArray JNICALL LIVE_METHOD(outputNative)(JNIEnv *env,jclass cls,jlong handle) {
    (void)cls;
    audit_task *task=(audit_task *)(intptr_t)handle;
    const uint8_t *bytes;
    size_t length;
    if(audit_live_output(task,&bytes,&length)){exception(env,audit_error(task));return NULL;}
    if(!length)return NULL;
    jbyteArray output=(*env)->NewByteArray(env,(jsize)length);
    if(output)(*env)->SetByteArrayRegion(env,output,0,(jsize)length,(const jbyte *)bytes);
    return output;
}
JNIEXPORT jlongArray JNICALL LIVE_METHOD(samplingStatsNative)(JNIEnv *env,jclass cls,jlong handle) {
    (void)cls;
    int64_t values[12];
    audit_live_stats((audit_task *)(intptr_t)handle,values);
    jlong converted[12];
    for(int index=0;index<12;index++)converted[index]=(jlong)values[index];
    jlongArray result=(*env)->NewLongArray(env,12);
    if(result)(*env)->SetLongArrayRegion(env,result,0,12,converted);
    return result;
}
JNIEXPORT void JNICALL LIVE_METHOD(closeNative)(JNIEnv *env,jclass cls,jlong handle) {
    (void)env;
    (void)cls;
    audit_close((audit_task *)(intptr_t)handle);
}

/* Java UTF-16 strings are explicitly converted to standard UTF-8, including non-BMP paths. */
static char *utf8(JNIEnv *env,jstring value){if(!value)return NULL;jsize n=(*env)->GetStringLength(env,value);const jchar *chars=(*env)->GetStringChars(env,value,NULL);if(!chars)return NULL;
    char *bytes=malloc((size_t)n*3+1);if(!bytes){(*env)->ReleaseStringChars(env,value,chars);return NULL;}size_t p=0;
    for(jsize i=0;i<n;i++){uint32_t c=chars[i];if(c==0){free(bytes);bytes=NULL;break;}
        if(c>=0xd800&&c<=0xdbff&&i+1<n&&chars[i+1]>=0xdc00&&chars[i+1]<=0xdfff){c=0x10000+((c-0xd800)<<10)+(chars[++i]-0xdc00);}
        else if(c>=0xd800&&c<=0xdfff){free(bytes);bytes=NULL;break;}
        if(c<0x80)bytes[p++]=(char)c;else if(c<0x800){bytes[p++]=(char)(0xc0|(c>>6));bytes[p++]=(char)(0x80|(c&63));}
        else if(c<0x10000){bytes[p++]=(char)(0xe0|(c>>12));bytes[p++]=(char)(0x80|((c>>6)&63));bytes[p++]=(char)(0x80|(c&63));}
        else{bytes[p++]=(char)(0xf0|(c>>18));bytes[p++]=(char)(0x80|((c>>12)&63));bytes[p++]=(char)(0x80|((c>>6)&63));bytes[p++]=(char)(0x80|(c&63));}}
    (*env)->ReleaseStringChars(env,value,chars);if(bytes)bytes[p]=0;return bytes;}

static jlongArray verify(JNIEnv *env,jstring path,jlong expected,int fixed_fps) {
    char *p=utf8(env,path),error[512];int64_t values[5];
    if(!p){exception(env,"Invalid MP4 path");return NULL;}
    int status=audit_verify(p,(int64_t)expected,fixed_fps,values,error,sizeof(error));free(p);
    if(status){exception(env,error);return NULL;}
    jlong converted[5];for(int i=0;i<5;i++)converted[i]=(jlong)values[i];
    jlongArray result=(*env)->NewLongArray(env,5);if(result)(*env)->SetLongArrayRegion(env,result,0,5,converted);return result;}
JNIEXPORT jlongArray JNICALL JNI_METHOD(verifyNative)(JNIEnv *env,jclass cls,jstring path,jlong expected){(void)cls;
    return verify(env,path,expected,0);}
JNIEXPORT jlongArray JNICALL JNI_METHOD(verifyFixedRateNative)(JNIEnv *env,jclass cls,jstring path,jlong expected,jint fps){(void)cls;
    return verify(env,path,expected,fps);}

JNIEXPORT jlong JNICALL JNI_METHOD(open)(JNIEnv *env,jclass cls,jstring source,jstring output,jint fps,jint bitrate,jstring encoder){(void)cls;
    char *s=utf8(env,source),*o=utf8(env,output),*c=utf8(env,encoder);audit_task *task=s&&o&&c?audit_open(s,o,fps,bitrate,c):NULL;free(s);free(o);free(c);
    if(!task){exception(env,"Invalid VNC recorder parameters or allocation failure");return 0;}
    entry *e=calloc(1,sizeof(*e));if(!e){audit_close(task);exception(env,"Cannot allocate task handle");return 0;}
    acquire();e->id=++serial;e->task=task;e->next=tasks;tasks=e;release();return e->id;}
JNIEXPORT void JNICALL JNI_METHOD(runNative)(JNIEnv *env,jclass cls,jlong id){(void)cls;acquire();entry *e=lookup(id);
    if(!e||e->active){release();exception(env,"Invalid or already running recording handle");return;}e->active=1;release();
    int result=audit_run(e->task);if(result)exception(env,audit_error(e->task));acquire();e->active=0;release();}
JNIEXPORT jlongArray JNICALL JNI_METHOD(progressNative)(JNIEnv *env,jclass cls,jlong id){(void)cls;int64_t values[4];acquire();entry *e=lookup(id);
    if(!e){release();exception(env,"Invalid recording handle");return NULL;}audit_progress(e->task,values);release();
    jlong result[4];for(int i=0;i<4;i++)result[i]=(jlong)values[i];jlongArray array=(*env)->NewLongArray(env,4);if(array)(*env)->SetLongArrayRegion(env,array,0,4,result);return array;}
JNIEXPORT void JNICALL JNI_METHOD(cancelNative)(JNIEnv *env,jclass cls,jlong id){(void)cls;acquire();entry *e=lookup(id);if(e)audit_cancel(e->task);release();if(!e)exception(env,"Invalid recording handle");}
JNIEXPORT void JNICALL JNI_METHOD(closeNative)(JNIEnv *env,jclass cls,jlong id){(void)cls;acquire();entry **link=&tasks;while(*link&&(*link)->id!=id)link=&(*link)->next;entry *e=*link;
    if(!e||e->active){release();exception(env,"Cannot release invalid or running recording handle");return;}*link=e->next;release();audit_close(e->task);free(e);}
