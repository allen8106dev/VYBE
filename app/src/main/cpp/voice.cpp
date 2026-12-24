#include <jni.h>
#include <whisper.h>
#include <vector>
#include <string>
#include <algorithm>

extern "C" JNIEXPORT jlong JNICALL
Java_com_allen_vybe_WhisperEngine_open(JNIEnv *env, jobject, jstring path) {
    const char *file = env->GetStringUTFChars(path, nullptr);
    if (!file) return 0;
    auto options = whisper_context_default_params();
    options.use_gpu = false;
    auto ctx = whisper_init_from_file_with_params(file, options);
    env->ReleaseStringUTFChars(path, file);
    return reinterpret_cast<jlong>(ctx);
}

extern "C" JNIEXPORT void JNICALL
Java_com_allen_vybe_WhisperEngine_release(JNIEnv *, jobject, jlong ptr) {
    if (ptr) whisper_free(reinterpret_cast<whisper_context *>(ptr));
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_allen_vybe_WhisperEngine_decode(JNIEnv *env, jobject, jlong ptr, jshortArray audio, jint threads) {
    auto ctx = reinterpret_cast<whisper_context *>(ptr);
    const int n = env->GetArrayLength(audio);
    if (!ctx || n < 4000 || n > 16 * 16000) return nullptr;
    std::vector<jshort> pcm(n);
    env->GetShortArrayRegion(audio, 0, n, pcm.data());
    std::vector<float> samples(n);
    for (int i = 0; i < n; ++i) samples[i] = pcm[i] / 32768.f;
    auto p = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    p.n_threads = std::clamp<int>(threads, 1, 4);
    p.translate = false;
    p.language = "auto";
    p.print_progress = p.print_realtime = p.print_timestamps = p.print_special = false;
    p.no_context = p.no_timestamps = p.single_segment = true;
    p.suppress_blank = p.suppress_nst = true;
    p.temperature_inc = 0;
    p.greedy.best_of = 1;
    p.max_tokens = 64;
    if (whisper_full(ctx, p, samples.data(), n) != 0 || whisper_full_n_segments(ctx) != 1) return nullptr;
    if (whisper_full_get_segment_no_speech_prob(ctx, 0) > .60f) return nullptr;
    float confidence = 0;
    int tokens = 0;
    for (int i=0; i<whisper_full_n_tokens(ctx,0); ++i) {
        if (whisper_full_get_token_id(ctx,0,i) >= whisper_token_eot(ctx)) continue;
        confidence += whisper_full_get_token_p(ctx,0,i);
        ++tokens;
    }
    if (!tokens || confidence / tokens < .48f) return nullptr;
    std::string text(whisper_full_get_segment_text(ctx, 0));
    auto bytes = env->NewByteArray(text.size());
    if (bytes) env->SetByteArrayRegion(bytes, 0, text.size(), reinterpret_cast<const jbyte *>(text.data()));
    return bytes;
}
