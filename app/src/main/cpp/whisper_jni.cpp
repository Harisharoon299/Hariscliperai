#include <jni.h>
#include <atomic>
#include <cstring>
#include "whisper.h"

static std::atomic<int> g_progress{0};
static std::atomic<bool> g_abort{false};

static void progress_cb(struct whisper_context *, struct whisper_state *, int p, void *) {
    g_progress.store(p);
}

static bool abort_cb(void *) {
    return g_abort.load();
}

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_haris_clipai_ai_WhisperLib_initContext(JNIEnv *env, jobject, jstring path) {
    const char *p = env->GetStringUTFChars(path, nullptr);
    struct whisper_context_params cp = whisper_context_default_params();
    cp.use_gpu = false;
    struct whisper_context *ctx = whisper_init_from_file_with_params(p, cp);
    env->ReleaseStringUTFChars(path, p);
    return (jlong) ctx;
}

JNIEXPORT void JNICALL
Java_com_haris_clipai_ai_WhisperLib_freeContext(JNIEnv *, jobject, jlong ctx) {
    if (ctx != 0) whisper_free((struct whisper_context *) ctx);
}

JNIEXPORT jint JNICALL
Java_com_haris_clipai_ai_WhisperLib_transcribe(JNIEnv *env, jobject, jlong ctxPtr, jint threads,
                                               jstring language, jfloatArray samples) {
    struct whisper_context *ctx = (struct whisper_context *) ctxPtr;
    if (ctx == nullptr) return -100;

    g_progress.store(0);
    g_abort.store(false);

    const char *lang = env->GetStringUTFChars(language, nullptr);
    jfloat *data = env->GetFloatArrayElements(samples, nullptr);
    jsize n = env->GetArrayLength(samples);

    struct whisper_full_params wp = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    wp.print_realtime = false;
    wp.print_progress = false;
    wp.print_timestamps = false;
    wp.print_special = false;
    wp.translate = false;
    wp.language = lang;
    wp.detect_language = false;
    wp.n_threads = threads;
    wp.no_context = true;
    wp.single_segment = false;
    // One word per segment gives word-level timing for karaoke-style captions.
    wp.token_timestamps = true;
    wp.max_len = 1;
    wp.split_on_word = true;
    wp.progress_callback = progress_cb;
    wp.progress_callback_user_data = nullptr;
    wp.abort_callback = abort_cb;
    wp.abort_callback_user_data = nullptr;

    int rc = whisper_full(ctx, wp, data, (int) n);

    env->ReleaseFloatArrayElements(samples, data, JNI_ABORT);
    env->ReleaseStringUTFChars(language, lang);
    return rc;
}

JNIEXPORT jint JNICALL
Java_com_haris_clipai_ai_WhisperLib_progress(JNIEnv *, jobject) {
    return g_progress.load();
}

JNIEXPORT void JNICALL
Java_com_haris_clipai_ai_WhisperLib_requestAbort(JNIEnv *, jobject) {
    g_abort.store(true);
}

JNIEXPORT jint JNICALL
Java_com_haris_clipai_ai_WhisperLib_segmentCount(JNIEnv *, jobject, jlong ctx) {
    return whisper_full_n_segments((struct whisper_context *) ctx);
}

// Returned as raw UTF-8 bytes: a token boundary can split a multi-byte character,
// and passing invalid UTF-8 to NewStringUTF can crash the VM.
JNIEXPORT jbyteArray JNICALL
Java_com_haris_clipai_ai_WhisperLib_segmentText(JNIEnv *env, jobject, jlong ctx, jint i) {
    const char *t = whisper_full_get_segment_text((struct whisper_context *) ctx, i);
    size_t len = t ? strlen(t) : 0;
    jbyteArray arr = env->NewByteArray((jsize) len);
    if (len > 0) env->SetByteArrayRegion(arr, 0, (jsize) len, (const jbyte *) t);
    return arr;
}

JNIEXPORT jlong JNICALL
Java_com_haris_clipai_ai_WhisperLib_segmentStart(JNIEnv *, jobject, jlong ctx, jint i) {
    return (jlong) whisper_full_get_segment_t0((struct whisper_context *) ctx, i);
}

JNIEXPORT jlong JNICALL
Java_com_haris_clipai_ai_WhisperLib_segmentEnd(JNIEnv *, jobject, jlong ctx, jint i) {
    return (jlong) whisper_full_get_segment_t1((struct whisper_context *) ctx, i);
}

}  // extern "C"
