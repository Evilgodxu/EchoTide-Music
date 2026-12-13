// 频谱库的 JNI 桥：只搬参数，变换与频带合并都在 native。
//
// 句柄即变换现场的指针，由 Kotlin 侧每线程持有一份；destroy 之后句柄立即失效。
#include <jni.h>

#include "SpectrumFft.h"

namespace {

echotide::SpectrumScratch* fromHandle(jlong handle) {
    return reinterpret_cast<echotide::SpectrumScratch*>(handle);
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_yichao_evilgodxu_data_music_analysis_NativeSpectrum_create(
    JNIEnv* env, jclass, jfloatArray window) {
    if (window == nullptr) return 0;
    const jsize length = env->GetArrayLength(window);
    if (length != echotide::SpectrumBudget::kSampleCount) return 0;
    jfloat samples[echotide::SpectrumBudget::kSampleCount];
    env->GetFloatArrayRegion(window, 0, length, samples);
    return reinterpret_cast<jlong>(echotide::createScratch(samples, length));
}

JNIEXPORT void JNICALL
Java_com_yichao_evilgodxu_data_music_analysis_NativeSpectrum_analyse(
    JNIEnv* env, jclass, jlong handle, jfloatArray samples, jfloatArray out) {
    auto* scratch = fromHandle(handle);
    if (scratch == nullptr || samples == nullptr || out == nullptr) return;
    const jsize sampleCount = env->GetArrayLength(samples);
    const jsize rows = env->GetArrayLength(out);
    if (sampleCount != echotide::SpectrumBudget::kSampleCount || rows <= 0) return;
    jfloat windowed[echotide::SpectrumBudget::kSampleCount];
    env->GetFloatArrayRegion(samples, 0, sampleCount, windowed);
    // 频带数不超过半谱桶数，否则越界
    jfloat folded[echotide::SpectrumBudget::kBinCount + 1];
    const jsize clamped = rows < echotide::SpectrumBudget::kBinCount ? rows
                                                                    : echotide::SpectrumBudget::kBinCount;
    echotide::analyseWindow(scratch, windowed, folded, clamped);
    env->SetFloatArrayRegion(out, 0, clamped, folded);
}

JNIEXPORT void JNICALL
Java_com_yichao_evilgodxu_data_music_analysis_NativeSpectrum_destroy(
    JNIEnv*, jclass, jlong handle) {
    echotide::destroyScratch(fromHandle(handle));
}

}  // extern "C"
