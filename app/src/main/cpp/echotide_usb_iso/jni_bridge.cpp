// 等时输出的 JNI 桥：只做参数搬运与句柄转换，不含任何传输逻辑。
//
// 句柄即 UsbIsoStream 对象的指针，由 Kotlin 侧持有；close 之后句柄立即失效，
// 调用方必须在同一处保证不会再使用它。
#include <jni.h>

#include <cstddef>

#include "UsbIsoStream.h"

namespace {

UsbIsoStream* fromHandle(jlong handle) {
    return reinterpret_cast<UsbIsoStream*>(handle);
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_yichao_evilgodxu_data_music_playback_usb_UsbIsoNative_open(
        JNIEnv* env, jclass clazz, jint fd, jint outEndpoint, jint frameBytes, jint maxPacketBytes,
        jint feedbackEndpoint, jint feedbackMaxPacketBytes, jint sampleRate, jint interval,
        jint packetsPerUrb, jint urbCount, jint inFlightTargetMs, jint ringBytes,
        jint subslotBytes) {
    (void) env;
    (void) clazz;
    UsbIsoStream::Config config;
    config.fd = fd;
    config.outEndpoint = uint8_t(outEndpoint);
    config.frameBytes = frameBytes;
    config.subslotBytes = subslotBytes;
    config.maxPacketBytes = maxPacketBytes;
    config.feedbackEndpoint = uint8_t(feedbackEndpoint);
    config.feedbackMaxPacketBytes = feedbackMaxPacketBytes;
    config.sampleRate = sampleRate;
    config.interval = interval;
    config.packetsPerUrb = packetsPerUrb;
    config.urbCount = urbCount;
    config.inFlightTargetMs = inFlightTargetMs;
    config.ringBytes = ringBytes;

    UsbIsoStream* stream = UsbIsoStream::create(config);
    return reinterpret_cast<jlong>(stream);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_yichao_evilgodxu_data_music_playback_usb_UsbIsoNative_write(
        JNIEnv* env, jclass clazz, jlong handle, jobject pcm, jint offset, jint bytes,
        jint waitBudgetMs) {
    (void) clazz;
    UsbIsoStream* stream = fromHandle(handle);
    if (stream == nullptr || bytes <= 0) return -1;
    auto* base = static_cast<uint8_t*>(env->GetDirectBufferAddress(pcm));
    if (base == nullptr) return -1;
    const long written = stream->write(base + offset, size_t(bytes), waitBudgetMs);
    return jint(written);
}

extern "C" JNIEXPORT void JNICALL
Java_com_yichao_evilgodxu_data_music_playback_usb_UsbIsoNative_drain(
        JNIEnv* env, jclass clazz, jlong handle) {
    (void) env;
    (void) clazz;
    if (UsbIsoStream* stream = fromHandle(handle)) stream->drain();
}

extern "C" JNIEXPORT void JNICALL
Java_com_yichao_evilgodxu_data_music_playback_usb_UsbIsoNative_flushRing(
        JNIEnv* env, jclass clazz, jlong handle) {
    (void) env;
    (void) clazz;
    if (UsbIsoStream* stream = fromHandle(handle)) stream->flushRing();
}

extern "C" JNIEXPORT void JNICALL
Java_com_yichao_evilgodxu_data_music_playback_usb_UsbIsoNative_setPaused(
        JNIEnv* env, jclass clazz, jlong handle, jboolean paused) {
    (void) env;
    (void) clazz;
    if (UsbIsoStream* stream = fromHandle(handle)) stream->setPaused(paused != JNI_FALSE);
}

extern "C" JNIEXPORT void JNICALL
Java_com_yichao_evilgodxu_data_music_playback_usb_UsbIsoNative_fadeOutAndSettle(
        JNIEnv* env, jclass clazz, jlong handle, jint silenceMs, jint timeoutMs) {
    (void) env;
    (void) clazz;
    if (UsbIsoStream* stream = fromHandle(handle)) stream->fadeOutAndSettle(silenceMs, timeoutMs);
}

extern "C" JNIEXPORT void JNICALL
Java_com_yichao_evilgodxu_data_music_playback_usb_UsbIsoNative_stop(
        JNIEnv* env, jclass clazz, jlong handle) {
    (void) env;
    (void) clazz;
    if (UsbIsoStream* stream = fromHandle(handle)) stream->stop();
}

extern "C" JNIEXPORT void JNICALL
Java_com_yichao_evilgodxu_data_music_playback_usb_UsbIsoNative_close(
        JNIEnv* env, jclass clazz, jlong handle) {
    (void) env;
    (void) clazz;
    // 析构中会停止送流并收回在飞 URB，故关闭无需先调 stop
    UsbIsoStream::destroy(fromHandle(handle));
}

extern "C" JNIEXPORT void JNICALL
Java_com_yichao_evilgodxu_data_music_playback_usb_UsbIsoNative_stats(
        JNIEnv* env, jclass clazz, jlong handle, jlongArray out) {
    (void) clazz;
    // 顺序与 Kotlin 侧 Stats 的构造一一对应：送出帧数、欠载次数、丢帧、短包、零包、错误 URB、
// 传输未核验、负载审计通过、负载恒定毫秒
    constexpr int kValueCount = 9;
    if (out == nullptr || env->GetArrayLength(out) < kValueCount) return;
    jlong values[kValueCount] = {0, 0, 0, 0, 0, 0, 0, 0, 0};
    if (UsbIsoStream* stream = fromHandle(handle)) {
        const UsbIsoStream::Stats stats = stream->stats();
        values[0] = jlong(stats.framesPlayed);
        values[1] = jlong(stats.underruns);
        values[2] = jlong(stats.lostFrames);
        values[3] = jlong(stats.shortPackets);
        values[4] = jlong(stats.zeroPackets);
        values[5] = jlong(stats.failedUrbs);
        values[6] = stats.transportUnverified ? 1 : 0;
        values[7] = stats.payloadVerified ? 1 : 0;
        values[8] = jlong(stats.payloadConstantMs);
    }
    // 由调用方复用同一数组：这个方法按渲染时序每轮被问几次，每次新建再回填等于把 JNI 变成热点
    env->SetLongArrayRegion(out, 0, kValueCount, values);
}
