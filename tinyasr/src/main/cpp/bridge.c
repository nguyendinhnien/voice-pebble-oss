// C API v10. Each pointer lives behind a synchronized Java instance method.
// Rust owns the JSON until its next call. Copy bytes here (standard UTF-8,
// not JNI's modified UTF-8), never send events or native errors to logcat.
#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include "tinyasr.h"

#define JNI(name) JNICALL Java_vn_voicepebble_tinyasr_TinyAsr_##name
#define PTR(type, h) ((type *)(intptr_t)(h))

static jbyteArray copy_json(JNIEnv *env, const char *str) {
    if (!str) return NULL;
    size_t n = strlen(str);
    if (n > INT32_MAX) return NULL;
    jbyteArray result = (*env)->NewByteArray(env, (jsize)n);
    if (result) (*env)->SetByteArrayRegion(env, result, 0, (jsize)n, (const jbyte *)str);
    return result;
}

JNIEXPORT jobject JNI(allocate)(JNIEnv *env, jclass cls, jint size) {
    void *ptr = malloc(size);
    if (!ptr) return NULL;
    jobject buf = (*env)->NewDirectByteBuffer(env, ptr, size);
    if (!buf) free(ptr);
    return buf;
}

JNIEXPORT void JNI(release)(JNIEnv *env, jclass cls, jobject buf) {
    free((*env)->GetDirectBufferAddress(env, buf));
}

JNIEXPORT jlong JNI(load)(JNIEnv *env, jclass cls, jobject model, jobject vad) {
    if (tinyasr_version() != 10) return 0;
    return (jlong)(intptr_t)tinyasr_load(
        (*env)->GetDirectBufferAddress(env, model), (*env)->GetDirectBufferCapacity(env, model),
        (*env)->GetDirectBufferAddress(env, vad), (*env)->GetDirectBufferCapacity(env, vad),
        NULL, 0);
}

JNIEXPORT void JNI(unload)(JNIEnv *env, jclass cls, jlong model) {
    tinyasr_free(PTR(tinyasr_models, model));
}

JNIEXPORT jlong JNI(begin)(JNIEnv *env, jclass cls, jlong model, jboolean live) {
    tinyasr_models *m = PTR(tinyasr_models, model);
    if (live) return (jlong)(intptr_t)tinyasr_session_new(m, "vi", NULL, 4, 0, NULL, 0);
    return (jlong)(intptr_t)tinyasr_file_new(m, "vi", 4, NULL, 0);
}

JNIEXPORT jbyteArray JNI(feed)(JNIEnv *env, jclass cls, jlong handle, jboolean live,
                               jfloatArray samples, jint count) {
    jfloat *pcm = (*env)->GetFloatArrayElements(env, samples, NULL);
    if (!pcm) return NULL;
    const char *json = NULL;
    if (live) json = tinyasr_session_push(PTR(tinyasr_session, handle), pcm, count);
    else tinyasr_file_push(PTR(tinyasr_file, handle), pcm, count);
    (*env)->ReleaseFloatArrayElements(env, samples, pcm, JNI_ABORT);
    return copy_json(env, json);
}

JNIEXPORT jbyteArray JNI(end)(JNIEnv *env, jclass cls, jlong handle, jboolean live) {
    if (live) return copy_json(env, tinyasr_session_finish(PTR(tinyasr_session, handle)));
    tinyasr_file_finish(PTR(tinyasr_file, handle));
    return NULL;
}

JNIEXPORT jbyteArray JNI(next)(JNIEnv *env, jclass cls, jlong handle) {
    return copy_json(env, tinyasr_file_next(PTR(tinyasr_file, handle)));
}

JNIEXPORT void JNI(destroy)(JNIEnv *env, jclass cls, jlong handle, jboolean live) {
    if (live) tinyasr_session_free(PTR(tinyasr_session, handle));
    else tinyasr_file_free(PTR(tinyasr_file, handle));
}
