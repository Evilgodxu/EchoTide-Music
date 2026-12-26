// 频谱库的 JNI 桥：只搬参数，变换与频带合并都在 native。
//
// 句柄即变换现场的指针，由 Kotlin 侧每线程持有一份；destroy 之后句柄立即失效。
#include <jni.h>

#include <cstdint>
#include <cstdlib>

#include "LoudnessCore.h"
#include "SpectrumFft.h"

namespace {

echotide::SpectrumScratch* fromHandle(jlong handle) {
    return reinterpret_cast<echotide::SpectrumScratch*>(handle);
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_yichao_evilgodxu_core_audio_analysis_NativeSpectrum_create(
    JNIEnv* env, jclass, jfloatArray window) {
    if (window == nullptr) return 0;
    const jsize length = env->GetArrayLength(window);
    if (length != echotide::SpectrumBudget::kSampleCount) return 0;
    jfloat samples[echotide::SpectrumBudget::kSampleCount];
    env->GetFloatArrayRegion(window, 0, length, samples);
    return reinterpret_cast<jlong>(echotide::createScratch(samples, length));
}

JNIEXPORT void JNICALL
Java_com_yichao_evilgodxu_core_audio_analysis_NativeSpectrum_analyse(
    JNIEnv* env, jclass, jlong handle, jfloatArray samples, jfloatArray out) {
    auto* scratch = fromHandle(handle);
    if (scratch == nullptr || samples == nullptr || out == nullptr) return;
    const jsize sampleCount = env->GetArrayLength(samples);
    const jsize rows = env->GetArrayLength(out);
    if (sampleCount != echotide::SpectrumBudget::kSampleCount || rows <= 0) return;
    auto* samplePtr = static_cast<jfloat*>(env->GetPrimitiveArrayCritical(samples, nullptr));
    if (samplePtr == nullptr) return;
    auto* outPtr = static_cast<jfloat*>(env->GetPrimitiveArrayCritical(out, nullptr));
    if (outPtr == nullptr) {
        env->ReleasePrimitiveArrayCritical(samples, samplePtr, JNI_ABORT);
        return;
    }
    // 频带数不超过半谱桶数，否则越界
    const jsize clamped = rows < echotide::SpectrumBudget::kBinCount ? rows
                                                                    : echotide::SpectrumBudget::kBinCount;
    echotide::analyseWindow(scratch, samplePtr, outPtr, clamped);
    env->ReleasePrimitiveArrayCritical(out, outPtr, 0);
    env->ReleasePrimitiveArrayCritical(samples, samplePtr, JNI_ABORT);
}

JNIEXPORT void JNICALL
Java_com_yichao_evilgodxu_core_audio_analysis_NativeSpectrum_downmix(
    JNIEnv* env, jclass, jbyteArray src, jint byteCount, jint frames, jint channels,
    jint encoding, jfloatArray mono) {
    if (src == nullptr || mono == nullptr || frames <= 0 || channels <= 0 || byteCount <= 0) return;
    if (env->GetArrayLength(src) < byteCount || env->GetArrayLength(mono) < frames) return;
    auto* srcPtr = static_cast<jbyte*>(env->GetPrimitiveArrayCritical(src, nullptr));
    if (srcPtr == nullptr) return;
    auto* monoPtr = static_cast<jfloat*>(env->GetPrimitiveArrayCritical(mono, nullptr));
    if (monoPtr == nullptr) {
        env->ReleasePrimitiveArrayCritical(src, srcPtr, JNI_ABORT);
        return;
    }
    echotide::downmixPcm(reinterpret_cast<const uint8_t*>(srcPtr), frames, channels, encoding,
                         monoPtr);
    env->ReleasePrimitiveArrayCritical(mono, monoPtr, 0);
    env->ReleasePrimitiveArrayCritical(src, srcPtr, JNI_ABORT);
}

JNIEXPORT void JNICALL
Java_com_yichao_evilgodxu_core_audio_analysis_NativeSpectrum_normalise(
    JNIEnv* env, jclass, jfloatArray power, jint powerOffset, jint columns, jfloat peak,
    jbyteArray out, jint outOffset) {
    if (power == nullptr || out == nullptr || columns <= 0) return;
    const jsize powerCount = columns * 512;
    if (powerOffset < 0 || outOffset < 0 || env->GetArrayLength(power) < powerOffset + powerCount ||
        env->GetArrayLength(out) < outOffset + powerCount) {
        return;
    }
    auto* powerPtr = static_cast<jfloat*>(env->GetPrimitiveArrayCritical(power, nullptr));
    if (powerPtr == nullptr) return;
    auto* outPtr = static_cast<jbyte*>(env->GetPrimitiveArrayCritical(out, nullptr));
    if (outPtr == nullptr) {
        env->ReleasePrimitiveArrayCritical(power, powerPtr, JNI_ABORT);
        return;
    }
    echotide::normaliseColumns(powerPtr + powerOffset, columns, peak,
                               reinterpret_cast<uint8_t*>(outPtr) + outOffset);
    env->ReleasePrimitiveArrayCritical(out, outPtr, 0);
    env->ReleasePrimitiveArrayCritical(power, powerPtr, JNI_ABORT);
}

JNIEXPORT void JNICALL
Java_com_yichao_evilgodxu_core_audio_analysis_NativeSpectrum_accumulate(
    JNIEnv* env, jclass, jfloatArray pending, jfloatArray frame, jfloat scale) {
    if (pending == nullptr || frame == nullptr) return;
    const jsize count = env->GetArrayLength(pending);
    if (count <= 0 || env->GetArrayLength(frame) < count) return;
    auto* acc = static_cast<jfloat*>(env->GetPrimitiveArrayCritical(pending, nullptr));
    if (acc == nullptr) return;
    auto* src = static_cast<jfloat*>(env->GetPrimitiveArrayCritical(frame, nullptr));
    if (src == nullptr) {
        env->ReleasePrimitiveArrayCritical(pending, acc, JNI_ABORT);
        return;
    }
    for (jsize i = 0; i < count; ++i) {
        acc[i] += (src[i] - acc[i]) * scale;
    }
    env->ReleasePrimitiveArrayCritical(frame, src, JNI_ABORT);
    env->ReleasePrimitiveArrayCritical(pending, acc, 0);
}

JNIEXPORT void JNICALL
Java_com_yichao_evilgodxu_core_audio_analysis_NativeSpectrum_destroy(
    JNIEnv*, jclass, jlong handle) {
    echotide::destroyScratch(fromHandle(handle));
}

// —— 响度计量 ——

JNIEXPORT jlong JNICALL
Java_com_yichao_evilgodxu_core_audio_analysis_NativeLoudness_create(
    JNIEnv* env, jclass, jint sampleRate, jint channels, jdoubleArray weights) {
    if (weights == nullptr) return 0;
    const jsize count = env->GetArrayLength(weights);
    double* copied = nullptr;
    if (count > 0) {
        copied = static_cast<double*>(std::malloc(sizeof(double) * static_cast<size_t>(count)));
        if (copied == nullptr) return 0;
        env->GetDoubleArrayRegion(weights, 0, count, copied);
    }
    auto* core = echotide::LoudnessCore::create(sampleRate, channels, copied, count);
    std::free(copied);
    return reinterpret_cast<jlong>(core);
}

JNIEXPORT jboolean JNICALL
Java_com_yichao_evilgodxu_core_audio_analysis_NativeLoudness_acceptPcm(
    JNIEnv* env, jclass, jlong handle, jobject buffer, jint offset, jint frames, jint encoding) {
    auto* core = reinterpret_cast<echotide::LoudnessCore*>(handle);
    if (core == nullptr || buffer == nullptr || offset < 0 || frames <= 0) return JNI_FALSE;
    auto* data = static_cast<uint8_t*>(env->GetDirectBufferAddress(buffer));
    if (data == nullptr) return JNI_FALSE;
    core->acceptPcm(data + offset, frames, encoding);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_yichao_evilgodxu_core_audio_analysis_NativeLoudness_result(
    JNIEnv* env, jclass, jlong handle, jdoubleArray out) {
    auto* core = reinterpret_cast<echotide::LoudnessCore*>(handle);
    if (core == nullptr || out == nullptr || env->GetArrayLength(out) < 3) return JNI_FALSE;
    double values[3] = {0.0, 0.0, 0.0};
    if (!core->result(values)) return JNI_FALSE;
    env->SetDoubleArrayRegion(out, 0, 3, values);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_yichao_evilgodxu_core_audio_analysis_NativeLoudness_destroy(
    JNIEnv*, jclass, jlong handle) {
    auto* core = reinterpret_cast<echotide::LoudnessCore*>(handle);
    if (core == nullptr) return;
    core->~LoudnessCore();
    std::free(core);
}

}  // extern "C"
