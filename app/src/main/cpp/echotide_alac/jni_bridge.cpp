// ALAC 解码核的 JNI 桥：只做参数搬运，不含解码逻辑。
//
// 句柄即 DecoderCore 对象的指针，由 Kotlin 侧持有；destroy 之后句柄立即失效，
// 调用方必须在同一处保证不会再使用它。
#include <jni.h>

#include "AlacDecoderCore.h"

namespace {

echoalac::DecoderCore* fromHandle(jlong handle) {
    return reinterpret_cast<echoalac::DecoderCore*>(handle);
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_yichao_evilgodxu_data_music_playback_alac_AlacNative_create(
        JNIEnv* env, jobject thiz, jint frameLength, jint bitDepth, jint pb, jint mb, jint kb,
        jint channelCount) {
    (void) env;
    (void) thiz;
    echoalac::Config config;
    config.frameLength = frameLength;
    config.bitDepth = bitDepth;
    config.pb = pb;
    config.mb = mb;
    config.kb = kb;
    config.channelCount = channelCount;
    return reinterpret_cast<jlong>(new echoalac::DecoderCore(config));
}

extern "C" JNIEXPORT jint JNICALL
Java_com_yichao_evilgodxu_data_music_playback_alac_AlacNative_decode(
        JNIEnv* env, jobject thiz, jlong handle, jbyteArray data, jint length) {
    (void) thiz;
    echoalac::DecoderCore* core = fromHandle(handle);
    if (core == nullptr || length <= 0) return echoalac::kEmptyFrame;
    // 直接写入解码核的帧缓冲，免去一次中转拷贝
    auto* target = reinterpret_cast<jbyte*>(core->writableInput(length));
    env->GetByteArrayRegion(data, 0, length, target);
    return core->decodeInput(length);
}

extern "C" JNIEXPORT void JNICALL
Java_com_yichao_evilgodxu_data_music_playback_alac_AlacNative_copyChannel(
        JNIEnv* env, jobject thiz, jlong handle, jint index, jintArray out, jint count) {
    (void) thiz;
    echoalac::DecoderCore* core = fromHandle(handle);
    if (core == nullptr || count <= 0) return;
    env->SetIntArrayRegion(out, 0, count, core->channel(index));
}

extern "C" JNIEXPORT void JNICALL
Java_com_yichao_evilgodxu_data_music_playback_alac_AlacNative_destroy(
        JNIEnv* env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    delete fromHandle(handle);
}
