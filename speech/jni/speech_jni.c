// JNI for SpeechNative (D58): one call that reads the sound, listens and reports back.
#include <jni.h>
#include <stdlib.h>
#include <unistd.h>

#include "speech_core.h"

typedef struct {
    JNIEnv *env;
    jobject listener;
    jmethodID progress, segment, language, cancelled;
} bridge;

static void on_progress(void *u, int stage, int percent) {
    bridge *b = u;
    (*b->env)->CallVoidMethod(b->env, b->listener, b->progress, stage, percent);
}

static void on_segment(void *u, int64_t a, int64_t z, const char *text) {
    bridge *b = u;
    jstring s = (*b->env)->NewStringUTF(b->env, text ? text : "");
    if ((*b->env)->ExceptionCheck(b->env)) { (*b->env)->ExceptionClear(b->env); return; } // text that isn't valid UTF-8
    (*b->env)->CallVoidMethod(b->env, b->listener, b->segment, (jlong) a, (jlong) z, s);
    (*b->env)->DeleteLocalRef(b->env, s);
}

static void on_language(void *u, const char *code) {
    bridge *b = u;
    jstring s = (*b->env)->NewStringUTF(b->env, code ? code : "");
    (*b->env)->CallVoidMethod(b->env, b->listener, b->language, s);
    (*b->env)->DeleteLocalRef(b->env, s);
}

static int on_cancelled(void *u) {
    bridge *b = u;
    return (*b->env)->CallBooleanMethod(b->env, b->listener, b->cancelled) ? 1 : 0;
}

static const char *chars(JNIEnv *env, jstring s) { return s ? (*env)->GetStringUTFChars(env, s, NULL) : NULL; }
static void release(JNIEnv *env, jstring s, const char *c) { if (s && c) (*env)->ReleaseStringUTFChars(env, s, c); }

JNIEXPORT jint JNICALL
Java_com_msharwaan_exoplayer_speech_SpeechNative_run(JNIEnv *env, jclass cls, jint fd, jstring trackLanguages,
        jstring spokenLanguage, jstring model, jstring vad, jboolean translate, jint threads, jobject listener) {
    (void) cls;
    jclass lc = (*env)->GetObjectClass(env, listener);
    bridge b = {
        env, listener,
        (*env)->GetMethodID(env, lc, "onProgress", "(II)V"),
        (*env)->GetMethodID(env, lc, "onSegment", "(JJLjava/lang/String;)V"),
        (*env)->GetMethodID(env, lc, "onLanguage", "(Ljava/lang/String;)V"),
        (*env)->GetMethodID(env, lc, "isCancelled", "()Z"),
    };
    if (!b.progress || !b.segment || !b.language || !b.cancelled) return SP_FAILED;
    sp_callbacks cb = { &b, on_progress, on_segment, on_language, on_cancelled };

    const char *langs = chars(env, trackLanguages), *spoken = chars(env, spokenLanguage);
    const char *model_path = chars(env, model), *vad_path = chars(env, vad);
    float *pcm = NULL;
    int n = 0;
    int r = sp_decode_audio(fd, langs, &pcm, &n, &cb);
    if (r == SP_OK) r = sp_transcribe(pcm, n, model_path, vad_path, spoken, translate, threads, &cb);
    free(pcm);
    release(env, trackLanguages, langs);
    release(env, spokenLanguage, spoken);
    release(env, model, model_path);
    release(env, vad, vad_path);
    return r;
}
