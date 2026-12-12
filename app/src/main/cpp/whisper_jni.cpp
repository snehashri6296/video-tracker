// Minimal JNI bridge to whisper.cpp for the offline subtitle engine.
#include <jni.h>
#include <string>
#include "whisper.h"

extern "C" JNIEXPORT jlong JNICALL
Java_com_sneha_videotracker_subs_WhisperJni_init(JNIEnv *env, jclass, jstring path) {
    const char *p = env->GetStringUTFChars(path, nullptr);
    whisper_context_params cp = whisper_context_default_params();
    cp.use_gpu = false;
    whisper_context *ctx = nullptr;
    try { ctx = whisper_init_from_file_with_params(p, cp); } catch (...) { ctx = nullptr; }
    env->ReleaseStringUTFChars(path, p);
    return reinterpret_cast<jlong>(ctx);
}

extern "C" JNIEXPORT void JNICALL
Java_com_sneha_videotracker_subs_WhisperJni_free(JNIEnv *, jclass, jlong ctx) {
    if (ctx) whisper_free(reinterpret_cast<whisper_context *>(ctx));
}

/** Returns [language, "t0ms\tt1ms\ttext", ...] or null on failure. */
extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_sneha_videotracker_subs_WhisperJni_full(JNIEnv *env, jclass, jlong handle, jfloatArray samples, jboolean translate, jint threads) {
    auto *ctx = reinterpret_cast<whisper_context *>(handle);
    if (!ctx || !samples) return nullptr;
    jsize n0 = env->GetArrayLength(samples);
    if (n0 < 1600) return nullptr; // < 0.1 s
    whisper_full_params p = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    p.translate = translate;
    p.language = "auto";
    p.n_threads = threads;
    p.no_context = true;
    p.print_progress = false; p.print_realtime = false; p.print_special = false; p.print_timestamps = false;
    p.suppress_blank = true;
    jsize n = env->GetArrayLength(samples);
    jfloat *data = env->GetFloatArrayElements(samples, nullptr);
    if (!data) return nullptr;
    int rc = -1;
    try { rc = whisper_full(ctx, p, data, n); } catch (...) { rc = -2; }
    env->ReleaseFloatArrayElements(samples, data, JNI_ABORT);
    if (rc != 0) return nullptr;
    int segs = whisper_full_n_segments(ctx);
    jobjectArray out = env->NewObjectArray(segs + 1, env->FindClass("java/lang/String"), nullptr);
    const char *lang = whisper_lang_str(whisper_full_lang_id(ctx));
    env->SetObjectArrayElement(out, 0, env->NewStringUTF(lang ? lang : ""));
    for (int i = 0; i < segs; i++) {
        std::string s = std::to_string(whisper_full_get_segment_t0(ctx, i) * 10) + "\t" +
                        std::to_string(whisper_full_get_segment_t1(ctx, i) * 10) + "\t" + whisper_full_get_segment_text(ctx, i);
        jstring js = env->NewStringUTF(s.c_str());
        env->SetObjectArrayElement(out, i + 1, js);
        env->DeleteLocalRef(js);
    }
    return out;
}
