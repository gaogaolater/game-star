#include "libretro.h"
#include <android/native_window_jni.h>
#include <android/log.h>
#include <aaudio/AAudio.h>
#include <dlfcn.h>
#include <jni.h>
#include <stdatomic.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

// All core entry points run on the player's emulation thread. Only input and the
// audio ring are shared with the UI and AAudio callback.
#define JNI(name) Java_io_game4_pocket_Player_##name
static void *library, *rom;
static ANativeWindow *window;
static AAudioStream *stream;
static enum retro_pixel_format format;
static struct retro_system_av_info av;
static char system_dir[1024], save_dir[1024], ram_path[1200], game_path[2048];
static bool loaded, initialized, network_game;
static atomic_uint buttons, pending_presses, head, tail;
static unsigned polled_buttons, second_buttons;
static bool dos_mode;
static retro_keyboard_event_t keyboard_event;
static const unsigned dos_keys[12]={RETROK_ESCAPE,RETROK_SPACE,RETROK_TAB,RETROK_RETURN,RETROK_UP,RETROK_DOWN,RETROK_LEFT,RETROK_RIGHT,RETROK_RETURN,RETROK_ESCAPE,RETROK_y,RETROK_n};
enum { RING = 16384 };
static int16_t audio[RING][2];
static unsigned width, height, rotation;
typedef struct {
    char *key, *label, *choices;
    const char *value;
    unsigned count;
} CoreOption;
static CoreOption *options;
static size_t option_count;
static bool options_changed;
static bool geometry_changed;
static atomic_bool muted;
static JavaVM *vm;
static jclass player_class;
static jmethodID saved_option;

static const char *find_choice(CoreOption *o, const char *value) {
    const char *p=o->choices;
    for (unsigned i=0;i<o->count;i++,p+=strlen(p)+1)
        if (!strcmp(p,value)) return p;
    return NULL;
}
static void clear_options(void) {
    for (size_t i=0;i<option_count;i++) {
        free(options[i].key); free(options[i].label); free(options[i].choices);
    }
    free(options); options=NULL; option_count=0;
}
static bool register_options(const struct retro_variable *vars) {
    JNIEnv *e=NULL;
    if ((*vm)->GetEnv(vm,(void **)&e,JNI_VERSION_1_6)!=JNI_OK) return false;
    size_t n=0;
    while (vars && vars[n].key) ++n;
    CoreOption *list=n?calloc(n,sizeof(*list)):NULL;
    if (n && !list) return false;
    clear_options(); options=list;
    for (size_t i=0;i<n;i++) {
        const char *def=vars[i].value, *sep=def?strstr(def,"; "):NULL;
        if (!sep || !sep[2]) continue;
        CoreOption *o=&options[option_count++];
        o->key=strdup(vars[i].key); o->label=strndup(def,sep-def); o->choices=strdup(sep+2);
        if (!o->key || !o->label || !o->choices) { clear_options(); return false; }
        o->count=1;
        for (char *p=o->choices;*p;p++) if (*p=='|') { *p=0; o->count++; }
        o->value=o->choices;
        jstring key=(*e)->NewStringUTF(e,o->key);
        jstring stored=(jstring)(*e)->CallStaticObjectMethod(e,player_class,saved_option,key);
        (*e)->DeleteLocalRef(e,key);
        if (stored) {
            const char *s=(*e)->GetStringUTFChars(e,stored,NULL);
            if (s) {
                const char *choice=find_choice(o,s);
                if (choice) o->value=choice;
                (*e)->ReleaseStringUTFChars(e,stored,s);
            }
            (*e)->DeleteLocalRef(e,stored);
        }
    }
    return true;
}

#define API(X) X(set_environment) X(set_video_refresh) X(set_audio_sample) X(set_audio_sample_batch) X(set_input_poll) X(set_input_state) X(init) X(deinit) X(get_system_info) X(get_system_av_info) X(load_game) X(unload_game) X(run) X(serialize_size) X(serialize) X(unserialize) X(get_memory_data) X(get_memory_size) X(set_controller_port_device)
#define DECL(name) static __typeof__(retro_##name) *core_##name;
API(DECL)

static void core_log(enum retro_log_level level,const char *fmt,...) {
    if (level < RETRO_LOG_WARN) return;
    va_list args;
    va_start(args,fmt);
    __android_log_vprint(level==RETRO_LOG_ERROR?ANDROID_LOG_ERROR:ANDROID_LOG_WARN,"Game4Core",fmt,args);
    va_end(args);
}

static bool environment(unsigned cmd, void *data) {
    switch (cmd) {
    case RETRO_ENVIRONMENT_SET_KEYBOARD_CALLBACK:
        keyboard_event=((struct retro_keyboard_callback *)data)->callback;return true;
    case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT:
        format = *(enum retro_pixel_format *)data;
        return format == RETRO_PIXEL_FORMAT_RGB565 || format == RETRO_PIXEL_FORMAT_XRGB8888 || format == RETRO_PIXEL_FORMAT_0RGB1555;
    case RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY: *(const char **)data = system_dir; return true;
    case RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY: *(const char **)data = save_dir; return true;
    case RETRO_ENVIRONMENT_GET_LOG_INTERFACE:
        ((struct retro_log_callback *)data)->log=core_log; return true;
    case RETRO_ENVIRONMENT_GET_CAN_DUPE: *(bool *)data = true; return true;
    case RETRO_ENVIRONMENT_GET_INPUT_BITMASKS: return true;
    case RETRO_ENVIRONMENT_GET_AUDIO_VIDEO_ENABLE: *(int *)data = 3; return true;
    case RETRO_ENVIRONMENT_GET_LANGUAGE: *(unsigned *)data = RETRO_LANGUAGE_ENGLISH; return true;
    case RETRO_ENVIRONMENT_GET_CORE_OPTIONS_VERSION: *(unsigned *)data = 0; return true;
    case RETRO_ENVIRONMENT_SET_VARIABLES: return register_options(data);
    case RETRO_ENVIRONMENT_GET_VARIABLE: {
        struct retro_variable *v = data;
        for (size_t i=0; i<option_count; ++i) if (!strcmp(v->key, options[i].key)) {
            v->value = options[i].value; return true;
        }
        v->value = NULL; return false;
    }
    case RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE: *(bool *)data = options_changed; options_changed=false; return true;
    case RETRO_ENVIRONMENT_SET_ROTATION: rotation = *(unsigned *)data & 3; geometry_changed=true; return true;
    case RETRO_ENVIRONMENT_SET_GEOMETRY: av.geometry = *(struct retro_game_geometry *)data; geometry_changed=true; return true;
    case RETRO_ENVIRONMENT_SET_INPUT_DESCRIPTORS:
    case RETRO_ENVIRONMENT_SET_CONTROLLER_INFO: return true;
    default: return false;
    }
}
static unsigned take_input(void) {
    return atomic_exchange(&pending_presses, 0) | atomic_load(&buttons);
}
static void poll(void) {
    if (network_game) return;
    // Keep taps shorter than one emulated frame visible to the next input poll.
    unsigned old=polled_buttons;
    polled_buttons = take_input();
    if(dos_mode && keyboard_event)for(unsigned i=0;i<12;i++)if((old^polled_buttons)&(1u<<i))
        keyboard_event((polled_buttons&(1u<<i))!=0,dos_keys[i],0,0);
}
static int16_t input(unsigned port, unsigned device, unsigned index, unsigned id) {
    (void)index;
    if(dos_mode){
        if(device==RETRO_DEVICE_KEYBOARD)for(unsigned i=0;i<12;i++)if(id==dos_keys[i] && (polled_buttons&(1u<<i)))return 1;
        return 0;
    }
    if (port > (network_game ? 1u : 0u) || (device & RETRO_DEVICE_MASK) != RETRO_DEVICE_JOYPAD) return 0;
    unsigned mask = port ? second_buttons : polled_buttons;
    return id == RETRO_DEVICE_ID_JOYPAD_MASK ? (int16_t)mask : (id < 16 && (mask & (1u << id)));
}
static void video(const void *pixels, unsigned w, unsigned h, size_t pitch) {
    if (!window || !pixels || !w || !h) return;
    unsigned dw = rotation & 1 ? h : w, dh = rotation & 1 ? w : h;
    int f = format == RETRO_PIXEL_FORMAT_XRGB8888 ? WINDOW_FORMAT_RGBX_8888 : WINDOW_FORMAT_RGB_565;
    if (dw != width || dh != height || ANativeWindow_getFormat(window) != f) {
        if (ANativeWindow_setBuffersGeometry(window, dw, dh, f)) return;
        width = dw; height = dh;
    }
    ANativeWindow_Buffer b;
    if (ANativeWindow_lock(window, &b, NULL)) return;
    if (b.width >= (int)dw && b.height >= (int)dh && b.format == f) {
        for (unsigned y=0; y<h; ++y) {
            const void *row = (const char *)pixels + y*pitch;
            if (!rotation && format == RETRO_PIXEL_FORMAT_RGB565) {
                memcpy((uint16_t *)b.bits+y*b.stride, row, w*2); continue;
            }
            for (unsigned x=0; x<w; ++x) {
                unsigned dx=x, dy=y;
                if (rotation == 1) { dx=y; dy=w-1-x; }
                if (rotation == 2) { dx=w-1-x; dy=h-1-y; }
                if (rotation == 3) { dx=h-1-y; dy=x; }
                size_t off = dy*b.stride + dx;
                if (format == RETRO_PIXEL_FORMAT_XRGB8888) {
                    uint32_t p=((const uint32_t *)row)[x];
                    ((uint32_t *)b.bits)[off] = 0xff000000u | ((p & 255)<<16) | (p & 0xff00) | ((p>>16)&255);
                } else {
                    uint16_t p=((const uint16_t *)row)[x];
                    ((uint16_t *)b.bits)[off] = format == RETRO_PIXEL_FORMAT_RGB565 ? p : ((p&0x7fe0)<<1)|(p&0x3f);
                }
            }
        }
    }
    ANativeWindow_unlockAndPost(window);
}
static size_t samples(const int16_t *p, size_t n) {
    unsigned end=atomic_load(&head), start=atomic_load(&tail);
    size_t count = RING-(end-start);
    if (count>n) count=n;
    for (size_t i=0;i<count;++i) memcpy(audio[(end+i)%RING],p+2*i,4);
    atomic_store(&head,end+count);
    return n;
}
static void sample(int16_t l, int16_t r) { int16_t p[2]={l,r}; samples(p,1); }
static aaudio_data_callback_result_t sound(AAudioStream *s, void *ctx, void *out, int32_t n) {
    (void)s; (void)ctx;
    unsigned start=atomic_load(&tail), count=atomic_load(&head)-start;
    if (count>(unsigned)n) count=n;
    for (unsigned i=0;i<count;++i) memcpy((int16_t *)out+2*i,audio[(start+i)%RING],4);
    memset((int16_t *)out+2*count,0,(n-count)*4);
    if (atomic_load(&muted)) memset(out,0,(size_t)n*4);
    atomic_store(&tail,start+count);
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}
static void open_sound(void) {
    AAudioStreamBuilder *b=NULL;
    if (AAudio_createStreamBuilder(&b)!=AAUDIO_OK) return;
    AAudioStreamBuilder_setFormat(b,AAUDIO_FORMAT_PCM_I16);
    AAudioStreamBuilder_setChannelCount(b,2);
    AAudioStreamBuilder_setSampleRate(b,(int)(av.timing.sample_rate+0.5));
    AAudioStreamBuilder_setPerformanceMode(b,AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    AAudioStreamBuilder_setDataCallback(b,sound,NULL);
    if (AAudioStreamBuilder_openStream(b,&stream)==AAUDIO_OK) AAudioStream_requestStart(stream);
    AAudioStreamBuilder_delete(b);
}
static bool read_exact(const char *path, void *out, size_t n) {
    FILE *fp=fopen(path,"rb"); if (!fp) return false;
    bool ok=fread(out,1,n,fp)==n; fclose(fp); return ok;
}
static bool write_atomic(const char *path,const void *p,size_t n) {
    char tmp[1250]; if(snprintf(tmp,sizeof(tmp),"%s.tmp",path)>=(int)sizeof(tmp)) return false;
    FILE *fp=fopen(tmp,"wb"); if (!fp) return false;
    bool ok=fwrite(p,1,n,fp)==n;
    if (fclose(fp)) ok=false;
    if (ok && !rename(tmp,path)) return true;
    unlink(tmp); return false;
}
static void flush_ram(void) {
    if (!loaded || network_game) return;
    size_t n=core_get_memory_size(RETRO_MEMORY_SAVE_RAM);
    void *p=core_get_memory_data(RETRO_MEMORY_SAVE_RAM);
    if (p && n) write_atomic(ram_path,p,n);
}
static void copy_string(JNIEnv *e,jstring src,char *dest,size_t n) {
    const char *s=(*e)->GetStringUTFChars(e,src,NULL);
    snprintf(dest,n,"%s",s); (*e)->ReleaseStringUTFChars(e,src,s);
}
JNIEXPORT jstring JNICALL JNI(start)(JNIEnv *e,jclass c,jstring lib,jstring file,jstring dir,jstring saves,jstring slot,jboolean online) {
    char libpath[1024], base[1024];
    (*e)->GetJavaVM(e,&vm);
    player_class=(*e)->NewGlobalRef(e,c);
    saved_option=(*e)->GetStaticMethodID(e,c,"savedOption","(Ljava/lang/String;)Ljava/lang/String;");
    copy_string(e,lib,libpath,sizeof(libpath)); copy_string(e,file,game_path,sizeof(game_path));
    copy_string(e,dir,system_dir,sizeof(system_dir)); copy_string(e,saves,save_dir,sizeof(save_dir));
    copy_string(e,slot,base,sizeof(base));
    snprintf(ram_path,sizeof(ram_path),"%s.srm",base);
    network_game=online;
    library=dlopen(libpath,RTLD_NOW|RTLD_LOCAL);
    dos_mode=strstr(libpath,"libdosbox_pure.so")!=NULL;
    if (!library) { __android_log_print(ANDROID_LOG_ERROR,"Game4","%s",dlerror()); return (*e)->NewStringUTF(e,"无法加载模拟器核心"); }
#define BIND(name) if (!(core_##name=dlsym(library,"retro_" #name))) return (*e)->NewStringUTF(e,"模拟器核心接口不完整");
    API(BIND)
    core_set_environment(environment); core_set_video_refresh(video); core_set_audio_sample(sample);
    core_set_audio_sample_batch(samples); core_set_input_poll(poll); core_set_input_state(input);
    core_init(); initialized=true;
    struct retro_system_info info={0}; core_get_system_info(&info);
    struct retro_game_info game={.path=game_path};
    if (!info.need_fullpath) {
        FILE *fp=fopen(game_path,"rb"); if (!fp) return (*e)->NewStringUTF(e,"无法读取游戏文件");
        fseek(fp,0,SEEK_END); long len=ftell(fp); rewind(fp);
        rom=len>0?malloc(len):NULL;
        bool ok=rom && fread(rom,1,len,fp)==(size_t)len; fclose(fp);
        if (!ok) return (*e)->NewStringUTF(e,"游戏文件为空或内存不足");
        game.data=rom; game.size=len;
    }
    if (!core_load_game(&game)) return (*e)->NewStringUTF(e,"核心无法打开这个 ROM，请检查平台、文件及配套数据");
    loaded=true; core_set_controller_port_device(0,RETRO_DEVICE_JOYPAD); core_get_system_av_info(&av);
    if (network_game) core_set_controller_port_device(1,RETRO_DEVICE_JOYPAD);
    else {
        size_t n=core_get_memory_size(RETRO_MEMORY_SAVE_RAM); void *p=core_get_memory_data(RETRO_MEMORY_SAVE_RAM);
        if (n && p) read_exact(ram_path,p,n);
    }
    open_sound(); return NULL;
}
JNIEXPORT void JNICALL JNI(surface)(JNIEnv *e,jclass c,jobject surf) {
    (void)c; if (window) ANativeWindow_release(window);
    window=surf?ANativeWindow_fromSurface(e,surf):NULL; width=height=0;
}
JNIEXPORT void JNICALL JNI(mute)(JNIEnv *e,jclass c,jboolean on) {
    (void)e;(void)c; atomic_store(&muted,on);
}
static void put_string(JNIEnv *e,jobjectArray row,jsize index,const char *value) {
    jstring s=(*e)->NewStringUTF(e,value);
    (*e)->SetObjectArrayElement(e,row,index,s); (*e)->DeleteLocalRef(e,s);
}
JNIEXPORT jobjectArray JNICALL JNI(listOptions)(JNIEnv *e,jclass c) {
    (void)c;
    jclass strings=(*e)->FindClass(e,"[Ljava/lang/String;"), string=(*e)->FindClass(e,"java/lang/String");
    jobjectArray rows=(*e)->NewObjectArray(e,option_count,strings,NULL);
    for (size_t i=0;i<option_count;i++) {
        CoreOption *o=&options[i];
        jobjectArray row=(*e)->NewObjectArray(e,o->count+3,string,NULL);
        put_string(e,row,0,o->key); put_string(e,row,1,o->label); put_string(e,row,2,o->value);
        const char *p=o->choices;
        for (unsigned j=0;j<o->count;j++,p+=strlen(p)+1) put_string(e,row,j+3,p);
        (*e)->SetObjectArrayElement(e,rows,i,row); (*e)->DeleteLocalRef(e,row);
    }
    return rows;
}
JNIEXPORT jboolean JNICALL JNI(selectOption)(JNIEnv *e,jclass c,jstring key,jstring value) {
    (void)c;
    const char *k=(*e)->GetStringUTFChars(e,key,NULL), *v=(*e)->GetStringUTFChars(e,value,NULL);
    bool found=false;
    for (size_t i=0;i<option_count;i++) if (!strcmp(k,options[i].key)) {
        const char *choice=find_choice(&options[i],v);
        if (choice) { options_changed |= options[i].value!=choice; options[i].value=choice; found=true; }
        break;
    }
    (*e)->ReleaseStringUTFChars(e,key,k); (*e)->ReleaseStringUTFChars(e,value,v);
    return found;
}
JNIEXPORT void JNICALL JNI(inputMask)(JNIEnv *e,jclass c,jint m) {
    (void)e;(void)c; unsigned old=atomic_exchange(&buttons,m);
    atomic_fetch_or(&pending_presses,(unsigned)m & ~old);
}
JNIEXPORT jint JNICALL JNI(takeInput)(JNIEnv *e,jclass c) {
    (void)e;(void)c; return (jint)take_input();
}
JNIEXPORT jdouble JNICALL JNI(rate)(JNIEnv *e,jclass c) { (void)e;(void)c; return av.timing.fps; }
JNIEXPORT jfloat JNICALL JNI(aspect)(JNIEnv *e,jclass c) {
    (void)e;(void)c; float a=av.geometry.aspect_ratio;
    if (!(a>0) && av.geometry.base_height) a=(float)av.geometry.base_width/av.geometry.base_height;
    if (!(a>0)) a=4.0f/3.0f; return rotation&1 ? 1/a : a;
}
JNIEXPORT jfloat JNICALL JNI(frame)(JNIEnv *e,jclass c,jint first,jint second) {
    if (network_game) {
        polled_buttons=(unsigned)first;
        second_buttons=(unsigned)second;
    }
    if (loaded) core_run();
    if (!geometry_changed) return 0;
    geometry_changed=false; return JNI(aspect)(e,c);
}
JNIEXPORT jboolean JNICALL JNI(state)(JNIEnv *e,jclass c,jboolean save,jstring file) {
    (void)c; if (!loaded || network_game) return false;
    size_t n=core_serialize_size(); if (!n || n>128*1024*1024) return false;
    void *p=malloc(n); if (!p) return false;
    const char *path=(*e)->GetStringUTFChars(e,file,NULL);
    if(!path){free(p);return false;}
    bool ok=save ? core_serialize(p,n) && write_atomic(path,p,n) : read_exact(path,p,n) && core_unserialize(p,n);
    (*e)->ReleaseStringUTFChars(e,file,path);
    free(p); return ok;
}
JNIEXPORT void JNICALL JNI(suspend)(JNIEnv *e,jclass c,jboolean on) {
    (void)e;(void)c; if (on) flush_ram();
    if (stream) { if(on) AAudioStream_requestPause(stream); else AAudioStream_requestStart(stream); }
}
JNIEXPORT void JNICALL JNI(stop)(JNIEnv *e,jclass c) {
    flush_ram(); if(stream){AAudioStream_close(stream);stream=NULL;}
    if(loaded) core_unload_game(); if(initialized) core_deinit();
    clear_options(); if(player_class) (*e)->DeleteGlobalRef(e,player_class); player_class=NULL;
    loaded=initialized=false; free(rom); rom=NULL;
    JNI(surface)(e,c,NULL);
    // Some cores keep process-wide state. Player runs in a disposable process.
}
