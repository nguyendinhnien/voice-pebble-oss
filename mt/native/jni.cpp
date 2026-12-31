// Cầu JNI cho vn.voicepebble.mt.Translator. Chuỗi đi qua dạng byte UTF-8 chuẩn, không dùng modified UTF-8.
#include <jni.h>

#include <new>

#include "translator.h"

namespace {

using vpmt::Code;

void raise(JNIEnv* env, Code code, const char* message) {
  if (env->ExceptionCheck()) return;
  jclass type = env->FindClass("vn/voicepebble/mt/Translator$MtException");
  if (!type) return;
  jmethodID constructor = env->GetMethodID(type, "<init>", "(ILjava/lang/String;)V");
  if (!constructor) return;
  jstring text = env->NewStringUTF(message);
  if (!text) return;
  auto error = static_cast<jthrowable>(env->NewObject(type, constructor, static_cast<jint>(code), text));
  if (error) env->Throw(error);
}

// Thông điệp của thư viện ngoài có thể chứa đường dẫn hay nội dung, nên không đưa lên Java.
template <typename Body>
auto guarded(JNIEnv* env, Body body) -> decltype(body()) {
  try {
    return body();
  } catch (const vpmt::Error& e) {
    raise(env, e.code, e.what());
  } catch (const std::bad_alloc&) {
    raise(env, Code::kNative, "out of memory");
  } catch (const std::exception&) {
    raise(env, Code::kNative, "engine");
  } catch (...) {
    raise(env, Code::kNative, "unknown");
  }
  return {};
}

std::string bytes(JNIEnv* env, jbyteArray array) {
  std::string out(static_cast<size_t>(env->GetArrayLength(array)), '\0');
  env->GetByteArrayRegion(array, 0, static_cast<jsize>(out.size()), reinterpret_cast<jbyte*>(&out[0]));
  return out;
}

vpmt::Translator* self(jlong handle) { return reinterpret_cast<vpmt::Translator*>(handle); }

}  // namespace

extern "C" {

JNIEXPORT jstring JNICALL Java_vn_voicepebble_mt_Translator_nativeEngine(JNIEnv* env, jclass) {
  return env->NewStringUTF(vpmt::engine_name());
}

JNIEXPORT jlong JNICALL Java_vn_voicepebble_mt_Translator_nativeLoad(JNIEnv* env, jclass, jbyteArray dir) {
  return guarded(env, [&]() -> jlong { return reinterpret_cast<jlong>(new vpmt::Translator(bytes(env, dir))); });
}

JNIEXPORT jbyteArray JNICALL Java_vn_voicepebble_mt_Translator_nativeTranslate(JNIEnv* env, jclass, jlong handle,
                                                                               jbyteArray source, jlongArray stats) {
  return guarded(env, [&]() -> jbyteArray {
    const vpmt::Result result = self(handle)->translate(bytes(env, source));
    const jlong values[] = {result.source_tokens, result.target_tokens, result.truncated, result.tokenize_ns,
                            result.infer_ns, result.detokenize_ns, result.total_ns};
    env->SetLongArrayRegion(stats, 0, 7, values);
    const auto length = static_cast<jsize>(result.text.size());
    jbyteArray text = env->NewByteArray(length);
    if (text) env->SetByteArrayRegion(text, 0, length, reinterpret_cast<const jbyte*>(result.text.data()));
    return text;
  });
}

JNIEXPORT void JNICALL Java_vn_voicepebble_mt_Translator_nativeCancel(JNIEnv*, jclass, jlong handle) {
  self(handle)->cancel();
}

JNIEXPORT void JNICALL Java_vn_voicepebble_mt_Translator_nativeFree(JNIEnv*, jclass, jlong handle) {
  delete self(handle);
}

}  // extern "C"
