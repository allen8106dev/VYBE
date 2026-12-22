#include <jni.h>
#include <stdint.h>
#include <lame/lame.h>

JNIEXPORT jlong JNICALL Java_com_allen_vybe_Mp3Encoder_open(JNIEnv *env, jobject self, jint rate, jint channels) {
    lame_t encoder = lame_init();
    if (!encoder) return 0;
    if (lame_set_num_channels(encoder, channels) < 0 ||
        lame_set_in_samplerate(encoder, rate) < 0 ||
        lame_set_brate(encoder, channels == 1 ? 96 : 192) < 0 ||
        lame_set_bWriteVbrTag(encoder, 0) < 0 ||
        lame_init_params(encoder) < 0) {
        lame_close(encoder);
        return 0;
    }
    return (jlong)(intptr_t)encoder;
}

JNIEXPORT jint JNICALL Java_com_allen_vybe_Mp3Encoder_encode(JNIEnv *env, jobject self,
        jlong handle, jshortArray pcm, jint samples, jbyteArray output) {
    lame_t encoder = (lame_t)(intptr_t)handle;
    int channels = lame_get_num_channels(encoder);
    int capacity = (*env)->GetArrayLength(env, output);
    if (samples < 0 || samples > (*env)->GetArrayLength(env, pcm) || samples % channels) return -1;
    jbyte *out = (*env)->GetByteArrayElements(env, output, NULL);
    if (!out) return -1;
    int result;
    if (!samples) {
        result = lame_encode_flush(encoder, (unsigned char *)out, capacity);
    } else {
        jshort *in = (*env)->GetShortArrayElements(env, pcm, NULL);
        if (!in) { (*env)->ReleaseByteArrayElements(env, output, out, JNI_ABORT); return -1; }
        result = channels == 2
            ? lame_encode_buffer_interleaved(encoder, in, samples / 2, (unsigned char *)out, capacity)
            : lame_encode_buffer(encoder, in, in, samples, (unsigned char *)out, capacity);
        (*env)->ReleaseShortArrayElements(env, pcm, in, JNI_ABORT);
    }
    (*env)->ReleaseByteArrayElements(env, output, out, 0);
    return result;
}

JNIEXPORT void JNICALL Java_com_allen_vybe_Mp3Encoder_close(JNIEnv *env, jobject self, jlong handle) {
    lame_close((lame_t)(intptr_t)handle);
}
