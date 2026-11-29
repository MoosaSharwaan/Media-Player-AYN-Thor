// JNI for SpeechNative (D58): one call that reads the sound, listens and reports back.
#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "speech_core.h"

typedef struct {
    JNIEnv *env;
    jobject listener;
    jmethodID progress, segment, language, cancelled;
    int broken;
} bridge;

/*
 * Never a JNI call with an exception pending: a debuggable app (every release so far) has
 * CheckJNI on, which ends the process for it. An exception from the listener is cleared and
 * counts as Stop.
 */
static int failed(bridge *b) {
    if (!(*b->env)->ExceptionCheck(b->env)) return 0;
    (*b->env)->ExceptionClear(b->env);
    b->broken = 1;
    return 1;
}

/*
 * Whisper's text is UTF-8 that can be cut mid-character or hold 4-byte characters, which
 * NewStringUTF (modified UTF-8) rejects, fatally under CheckJNI. Bytes go over as they are and
 * Kotlin decodes them.
 */
static jbyteArray bytes_of(bridge *b, const char *text) {
    jsize n = text ? (jsize) strlen(text) : 0;
    jbyteArray a = (*b->env)->NewByteArray(b->env, n);
    if (failed(b) || !a) return NULL;
    if (n > 0) (*b->env)->SetByteArrayRegion(b->env, a, 0, n, (const jbyte *) text);
    if (failed(b)) { (*b->env)->DeleteLocalRef(b->env, a); return NULL; }
    return a;
}

static void on_progress(void *u, int stage, int percent) {
    bridge *b = u;
    if (b->broken) return;
    (*b->env)->CallVoidMethod(b->env, b->listener, b->progress, stage, percent);
    failed(b);
}

static void on_segment(void *u, int64_t a, int64_t z, const char *text) {
    bridge *b = u;
    if (b->broken) return;
    jbyteArray s = bytes_of(b, text);
    if (!s) return;
    (*b->env)->CallVoidMethod(b->env, b->listener, b->segment, (jlong) a, (jlong) z, s);
    failed(b);
    (*b->env)->DeleteLocalRef(b->env, s);
}

static void on_language(void *u, const char *code) {
    bridge *b = u;
    if (b->broken) return;
    jbyteArray s = bytes_of(b, code);
    if (!s) return;
    (*b->env)->CallVoidMethod(b->env, b->listener, b->language, s);
    failed(b);
    (*b->env)->DeleteLocalRef(b->env, s);
}

static int on_cancelled(void *u) {
    bridge *b = u;
    if (b->broken) return 1;
    jboolean stop = (*b->env)->CallBooleanMethod(b->env, b->listener, b->cancelled);
    if (failed(b)) return 1;
    return stop ? 1 : 0;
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
        (*env)->GetMethodID(env, lc, "onSegmentBytes", "(JJ[B)V"),
        (*env)->GetMethodID(env, lc, "onLanguageBytes", "([B)V"),
        (*env)->GetMethodID(env, lc, "isCancelled", "()Z"),
        0,
    };
    if (!b.progress || !b.segment || !b.language || !b.cancelled) { (*env)->ExceptionClear(env); return SP_FAILED; }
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
