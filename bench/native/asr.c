// TinyASR C API v10 for the bench. Unlike the v0.1 bridge it takes the language and, if asked, gives the engine a clock.
// The engine owns each JSON string until its next call, so the bytes are copied here. Nothing goes to logcat.
#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include "tinyasr.h"

#define JNI(name) JNICALL Java_vn_voicepebble_bench_Asr_##name
#define PTR(type, h) ((type *)(intptr_t)(h))

static jbyteArray copy(JNIEnv *env, const char *text) {
    if (!text) return NULL;
    size_t n = strlen(text);
    if (n > INT32_MAX) return NULL;
    jbyteArray result = (*env)->NewByteArray(env, (jsize)n);
    if (result) (*env)->SetByteArrayRegion(env, result, 0, (jsize)n, (const jbyte *)text);
    return result;
}

// The reason of the engine, cut if it is longer than the array. The rest of the array is zero already.
static void tell(JNIEnv *env, jbyteArray why, const char *text) {
    size_t n = strlen(text), room = (size_t)(*env)->GetArrayLength(env, why);
    (*env)->SetByteArrayRegion(env, why, 0, (jsize)(n < room ? n : room), (const jbyte *)text);
}

static double seconds(void) {
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    return (double)now.tv_sec + (double)now.tv_nsec / 1e9;
}

// Outside the Java heap, whose limit is smaller than a model on some phones.
JNIEXPORT jobject JNI(allocate)(JNIEnv *env, jclass cls, jint size) {
    void *memory = size > 0 ? malloc((size_t)size) : NULL;
    if (!memory) return NULL;
    jobject buffer = (*env)->NewDirectByteBuffer(env, memory, size);
    if (!buffer) free(memory);
    return buffer;
}

JNIEXPORT void JNI(release)(JNIEnv *env, jclass cls, jobject buffer) { free((*env)->GetDirectBufferAddress(env, buffer)); }

JNIEXPORT jint JNI(version)(JNIEnv *env, jclass cls) { return (jint)tinyasr_version(); }

JNIEXPORT jlong JNI(load)(JNIEnv *env, jclass cls, jobject model, jobject vad, jbyteArray why) {
    char reason[256] = "";
    tinyasr_models *result = tinyasr_load(
        (*env)->GetDirectBufferAddress(env, model), (size_t)(*env)->GetDirectBufferCapacity(env, model),
        (*env)->GetDirectBufferAddress(env, vad), (size_t)(*env)->GetDirectBufferCapacity(env, vad), reason, sizeof reason);
    if (!result) tell(env, why, reason);
    return (jlong)(intptr_t)result;
}

JNIEXPORT void JNI(unload)(JNIEnv *env, jclass cls, jlong model) { tinyasr_free(PTR(tinyasr_models, model)); }

// Beam 4 and no low-CPU mode, as in v0.1. Without a clock the engine guesses how long it takes, which is what v0.1 does.
JNIEXPORT jlong JNI(begin)(JNIEnv *env, jclass cls, jlong model, jboolean live, jstring lang, jboolean clock, jbyteArray why) {
    const char *code = (*env)->GetStringUTFChars(env, lang, NULL);
    if (!code) return 0;
    tinyasr_models *m = PTR(tinyasr_models, model);
    char reason[256] = "";
    jlong result = live ? (jlong)(intptr_t)tinyasr_session_new(m, code, clock ? seconds : NULL, 4, 0, reason, sizeof reason)
                        : (jlong)(intptr_t)tinyasr_file_new(m, code, 4, reason, sizeof reason);
    if (!result) tell(env, why, reason);
    (*env)->ReleaseStringUTFChars(env, lang, code);
    return result;
}

JNIEXPORT jbyteArray JNI(feed)(JNIEnv *env, jclass cls, jlong handle, jboolean live, jfloatArray samples, jint count) {
    if (count < 0 || count > (*env)->GetArrayLength(env, samples)) return NULL;
    jfloat *pcm = (*env)->GetFloatArrayElements(env, samples, NULL);
    if (!pcm) return NULL;
    const char *json = NULL;
    if (live) json = tinyasr_session_push(PTR(tinyasr_session, handle), pcm, (size_t)count);
    else tinyasr_file_push(PTR(tinyasr_file, handle), pcm, (size_t)count);
    (*env)->ReleaseFloatArrayElements(env, samples, pcm, JNI_ABORT);
    return copy(env, json);
}

JNIEXPORT jbyteArray JNI(end)(JNIEnv *env, jclass cls, jlong handle, jboolean live) {
    if (live) return copy(env, tinyasr_session_finish(PTR(tinyasr_session, handle)));
    tinyasr_file_finish(PTR(tinyasr_file, handle));
    return NULL;
}

JNIEXPORT jbyteArray JNI(next)(JNIEnv *env, jclass cls, jlong handle) {
    return copy(env, tinyasr_file_next(PTR(tinyasr_file, handle)));
}

JNIEXPORT void JNI(destroy)(JNIEnv *env, jclass cls, jlong handle, jboolean live) {
    if (live) tinyasr_session_free(PTR(tinyasr_session, handle));
    else tinyasr_file_free(PTR(tinyasr_file, handle));
}
