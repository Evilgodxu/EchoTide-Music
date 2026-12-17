// 频谱变换核：一窗实数样本 → 各频带平均功率。
// 只用 C++23 与 NEON，不依赖 libc++ 的额外基础设施（异常、RTTI、std 容器）。
#pragma once

#include <cstdint>

namespace echotide {

/** 变换预算：单窗最终落在 512 个频带上 */
struct SpectrumBudget {
    /** 实数样本数，固定 2048：跳步 1024、半谱 1025 桶 */
    static constexpr int32_t kSampleCount = 2048;
    /** 打包后的复数长度 */
    static constexpr int32_t kComplexCount = kSampleCount / 2;
    /** 半谱桶数，含直流与奈奎斯特 */
    static constexpr int32_t kBinCount = kComplexCount + 1;
};

/**
 * 一窗的变换现场：输入打包与变换都就地复用这两个缓冲。
 * 每个分析线程持有独立一份，不共享。
 */
struct SpectrumScratch {
    alignas(16) float re[SpectrumBudget::kComplexCount];
    alignas(16) float im[SpectrumBudget::kComplexCount];
    alignas(16) float power[SpectrumBudget::kBinCount];
    /** 汉宁窗，创建时复制一份 */
    alignas(16) float window[SpectrumBudget::kSampleCount];
};

/** 创建变换现场，窗口长度不符返回空 */
SpectrumScratch* createScratch(const float* window, int32_t sampleCount);

/** 释放变换现场 */
void destroyScratch(SpectrumScratch* scratch);

/**
 * 加窗、实数 FFT、功率合并。
 * rows 为输出频带数，out 由调用方提供（长度不小于 rows）。
 */
void analyseWindow(SpectrumScratch* scratch, const float* samples, float* out, int32_t rows);

/**
 * 交错 PCM 降混为单声道浮点：mono[i] = (Σ 各声道样本) / channels。
 * encoding 取 Kotlin 侧 PcmFormat 的编码常量；算式与 Kotlin 侧逐位一致。
 * 输出长度须不小于 frames，src 长度须覆盖 frames * channels 个样本。
 */
void downmixPcm(const uint8_t* src, int32_t frames, int32_t channels, int32_t encoding,
                float* mono);

/**
 * 把平铺的功率列（每列 512 行）按整列峰值归一化成 0..255 强度档，
 * 口径同 Kotlin 侧 DecibelTable.level；power 与 out 均按列连续存放。
 */
void normaliseColumns(const float* power, int32_t columnCount, float peak, uint8_t* out);

}  // namespace echotide
