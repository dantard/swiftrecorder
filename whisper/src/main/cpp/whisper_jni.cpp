// JNI bridge to whisper.cpp for ws.pomelo.whisper.WhisperNative.
#include <jni.h>
#include <whisper.h>

#include <algorithm>
#include <string>
#include <thread>

namespace {
struct Cancellation {
    JNIEnv *env;
    jobject flag;
    jmethodID get;
};

// Called before each 30 s encoder window: returning false aborts the transcription.
bool beginEncoder(whisper_context *, whisper_state *, void *data) {
    const auto &cancellation = *static_cast<const Cancellation *>(data);
    return !cancellation.env->CallBooleanMethod(cancellation.flag, cancellation.get);
}

void fail(JNIEnv *env, const char *message) {
    env->ThrowNew(env->FindClass("java/io/IOException"), message);
}
}

extern "C" JNIEXPORT jlong JNICALL
Java_ws_pomelo_whisper_WhisperNative_loadModel(JNIEnv *env, jclass, jstring modelPath) {
    const char *path = env->GetStringUTFChars(modelPath, nullptr);
    if (path == nullptr) {
        return 0;
    }
    auto params = whisper_context_default_params();
    params.use_gpu = false;
    auto *context = whisper_init_from_file_with_params(path, params);
    env->ReleaseStringUTFChars(modelPath, path);
    if (!context) {
        fail(env, "Could not load the Whisper model");
    }
    return reinterpret_cast<jlong>(context);
}

extern "C" JNIEXPORT void JNICALL
Java_ws_pomelo_whisper_WhisperNative_releaseModel(JNIEnv *, jclass, jlong handle) {
    whisper_free(reinterpret_cast<whisper_context *>(handle));
}

// Returns the transcript as UTF-8 bytes (JNI's NewStringUTF expects modified UTF-8).
extern "C" JNIEXPORT jbyteArray JNICALL
Java_ws_pomelo_whisper_WhisperNative_transcribe(
        JNIEnv *env, jclass, jlong handle, jfloatArray audio, jint count, jstring language,
        jint audioCtx, jint threads, jobject cancelled) {
    auto *context = reinterpret_cast<whisper_context *>(handle);
    jmethodID getFlag = env->GetMethodID(env->GetObjectClass(cancelled), "get", "()Z");
    if (getFlag == nullptr) {
        return nullptr;
    }
    Cancellation cancellation{env, cancelled, getFlag};

    std::string languageCode = "auto";
    if (language != nullptr) {
        const char *chars = env->GetStringUTFChars(language, nullptr);
        if (chars == nullptr) {
            return nullptr;
        }
        languageCode = chars;
        env->ReleaseStringUTFChars(language, chars);
    }

    float *samples = env->GetFloatArrayElements(audio, nullptr);
    if (samples == nullptr) {
        return nullptr;
    }
    auto params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.encoder_begin_callback = beginEncoder;
    params.encoder_begin_callback_user_data = &cancellation;
    params.no_context = true;
    params.language = languageCode.c_str();
    // 0 = whisper's full 30 s window; smaller = only that many encoder frames (50 per second).
    params.audio_ctx = audioCtx;
    params.n_threads = threads > 0
            ? threads
            : static_cast<int>(std::clamp(std::thread::hardware_concurrency(), 1u, 4u));
    params.print_progress = false;
    params.print_realtime = false;
    params.print_timestamps = false;
    whisper_reset_timings(context);
    const int result = whisper_full(context, params, samples, std::min(count, env->GetArrayLength(audio)));
    env->ReleaseFloatArrayElements(audio, samples, JNI_ABORT);
    if (result != 0) {
        fail(env, "Whisper inference failed");
        return nullptr;
    }

    std::string text;
    for (int segment = 0; segment < whisper_full_n_segments(context); ++segment) {
        text += whisper_full_get_segment_text(context, segment);
    }
    const auto size = static_cast<jsize>(text.size());
    jbyteArray transcript = env->NewByteArray(size);
    if (transcript != nullptr && size > 0) {
        env->SetByteArrayRegion(transcript, 0, size, reinterpret_cast<const jbyte *>(text.data()));
    }
    return transcript;
}

// Timings of the last transcribe call: [encode, decode, batch decode, prompt, sampling] in ms.
extern "C" JNIEXPORT jfloatArray JNICALL
Java_ws_pomelo_whisper_WhisperNative_lastTimings(JNIEnv *env, jclass, jlong handle) {
    const auto *t = whisper_get_timings(reinterpret_cast<whisper_context *>(handle));
    jfloatArray result = env->NewFloatArray(5);
    if (t != nullptr && result != nullptr) {
        const float values[5] = {t->encode_ms, t->decode_ms, t->batchd_ms, t->prompt_ms, t->sample_ms};
        env->SetFloatArrayRegion(result, 0, 5, values);
    }
    return result;
}
