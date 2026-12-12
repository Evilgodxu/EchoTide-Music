#include "PcmWriter.h"

#include <cstring>
#include <utility>

#if defined(__aarch64__)
#include <arm_neon.h>
#endif

namespace echotide {

namespace {

int32_t BytesPerSample(PcmEncoding encoding) {
    switch (encoding) {
        case PcmEncoding::kInt16:
            return 2;
        case PcmEncoding::kInt24:
            return 3;
        case PcmEncoding::kFloat:
        case PcmEncoding::kInt32:
            return 4;
    }
    // 枚举已穷举；C++23 的 unreachable 让编译器直接按此优化，不留静默的兜底值
    std::unreachable();
}

/**
 * 把位深缩放到目标字长的循环体。
 * 移位量在循环外算好：逐样本比较两个位深会让内层多一条分支与移位计算。
 */
template <typename kWrite>
inline void ForEachSample(const int32_t* const* samples, int32_t sampleCount,
                          int32_t channelCount, int32_t shift, kWrite write) {
    if (shift == 0) {
        for (int32_t index = 0; index < sampleCount; ++index) {
            for (int32_t channel = 0; channel < channelCount; ++channel) {
                write(samples[channel][index]);
            }
        }
    } else if (shift > 0) {
        for (int32_t index = 0; index < sampleCount; ++index) {
            for (int32_t channel = 0; channel < channelCount; ++channel) {
                write(samples[channel][index] >> shift);
            }
        }
    } else {
        const int32_t left = -shift;
        for (int32_t index = 0; index < sampleCount; ++index) {
            for (int32_t channel = 0; channel < channelCount; ++channel) {
                write(samples[channel][index] << left);
            }
        }
    }
}

inline void PutInt24(uint8_t* dst, int32_t value) {
    dst[0] = static_cast<uint8_t>(value & 0xFF);
    dst[1] = static_cast<uint8_t>((value >> 8) & 0xFF);
    dst[2] = static_cast<uint8_t>((value >> 16) & 0xFF);
}

/** 浮点样本按满量程转定点：先夹到 ±1，再缩放并四舍五入，超出整数范围按端点截断 */
inline int32_t Quantize(float value, int32_t bits) {
    if (value > 1.0f) value = 1.0f;
    if (value < -1.0f) value = -1.0f;
    const float scale = static_cast<float>(int64_t{1} << (bits - 1));
    const float scaled = value * scale;
    const int64_t rounded = static_cast<int64_t>(scaled + (scaled >= 0.0f ? 0.5f : -0.5f));
    const int64_t limit = (int64_t{1} << (bits - 1)) - 1;
    if (rounded > limit) return static_cast<int32_t>(limit);
    if (rounded < -limit - 1) return static_cast<int32_t>(-limit - 1);
    return static_cast<int32_t>(rounded);
}

/**
 * 浮点 → 16 位定点的批量转换，语义与逐样本 Quantize 相同：
 * 先夹到 ±1、乘满量程、按符号加减 0.5 后截断，再夹到 [-32768, 32767]。
 */
void QuantizeToInt16(const float* in, int16_t* out, int32_t count) {
#if defined(__aarch64__)
    const float32x4_t zero = vdupq_n_f32(0.0f);
    const float32x4_t one = vdupq_n_f32(1.0f);
    const float32x4_t negOne = vdupq_n_f32(-1.0f);
    const float32x4_t scale = vdupq_n_f32(32768.0f);
    const float32x4_t half = vdupq_n_f32(0.5f);
    const float32x4_t negHalf = vdupq_n_f32(-0.5f);
    const int32x4_t upper = vdupq_n_s32(32767);
    const int32x4_t lower = vdupq_n_s32(-32768);
    int32_t i = 0;
    for (; i + 8 <= count; i += 8) {
        float32x4_t a = vld1q_f32(in + i);
        float32x4_t b = vld1q_f32(in + i + 4);
        a = vminq_f32(vmaxq_f32(a, negOne), one);
        b = vminq_f32(vmaxq_f32(b, negOne), one);
        a = vmulq_f32(a, scale);
        b = vmulq_f32(b, scale);
        a = vaddq_f32(a, vbslq_f32(vcltq_f32(a, zero), negHalf, half));
        b = vaddq_f32(b, vbslq_f32(vcltq_f32(b, zero), negHalf, half));
        const int32x4_t ia = vminq_s32(vmaxq_s32(vcvtq_s32_f32(a), lower), upper);
        const int32x4_t ib = vminq_s32(vmaxq_s32(vcvtq_s32_f32(b), lower), upper);
        vst1_s16(out + i, vqmovn_s32(ia));
        vst1_s16(out + i + 4, vqmovn_s32(ib));
    }
    for (; i < count; ++i) out[i] = static_cast<int16_t>(Quantize(in[i], 16));
#else
    for (int32_t i = 0; i < count; ++i) out[i] = static_cast<int16_t>(Quantize(in[i], 16));
#endif
}

}  // namespace

int32_t PcmFrameByteCount(int32_t sampleCount, int32_t channelCount, PcmEncoding encoding) {
    return sampleCount * channelCount * BytesPerSample(encoding);
}

void WritePcm(const int32_t* const* samples, int32_t sampleCount, int32_t channelCount,
              int32_t bitDepth, PcmEncoding encoding, uint8_t* dst) {
    switch (encoding) {
        case PcmEncoding::kFloat: {
            const float scale = static_cast<float>(1LL << (bitDepth - 1));
            auto* out = reinterpret_cast<float*>(dst);
            for (int32_t index = 0; index < sampleCount; ++index) {
                for (int32_t channel = 0; channel < channelCount; ++channel) {
                    *out++ = static_cast<float>(samples[channel][index]) / scale;
                }
            }
            return;
        }
        case PcmEncoding::kInt16: {
            int16_t* out = reinterpret_cast<int16_t*>(dst);
            ForEachSample(samples, sampleCount, channelCount, bitDepth - 16,
                          [out](int32_t value) mutable { *out++ = static_cast<int16_t>(value); });
            return;
        }
        case PcmEncoding::kInt24: {
            uint8_t* cursor = dst;
            ForEachSample(samples, sampleCount, channelCount, bitDepth - 24,
                          [&cursor](int32_t value) {
                              PutInt24(cursor, value);
                              cursor += 3;
                          });
            return;
        }
        case PcmEncoding::kInt32: {
            int32_t* out = reinterpret_cast<int32_t*>(dst);
            ForEachSample(samples, sampleCount, channelCount, bitDepth - 32,
                          [out](int32_t value) mutable { *out++ = value; });
            return;
        }
    }
}

void WritePcmFloat(const float* const* samples, int32_t sampleCount, int32_t channelCount,
                   PcmEncoding encoding, uint8_t* dst) {
    switch (encoding) {
        case PcmEncoding::kFloat: {
            auto* out = reinterpret_cast<float*>(dst);
            for (int32_t index = 0; index < sampleCount; ++index) {
                for (int32_t channel = 0; channel < channelCount; ++channel) {
                    *out++ = samples[channel][index];
                }
            }
            return;
        }
        case PcmEncoding::kInt16: {
            auto* out = reinterpret_cast<int16_t*>(dst);
            for (int32_t index = 0; index < sampleCount; ++index) {
                for (int32_t channel = 0; channel < channelCount; ++channel) {
                    *out++ = static_cast<int16_t>(Quantize(samples[channel][index], 16));
                }
            }
            return;
        }
        case PcmEncoding::kInt24: {
            for (int32_t index = 0; index < sampleCount; ++index) {
                for (int32_t channel = 0; channel < channelCount; ++channel) {
                    PutInt24(dst, Quantize(samples[channel][index], 24));
                    dst += 3;
                }
            }
            return;
        }
        case PcmEncoding::kInt32: {
            auto* out = reinterpret_cast<int32_t*>(dst);
            for (int32_t index = 0; index < sampleCount; ++index) {
                for (int32_t channel = 0; channel < channelCount; ++channel) {
                    *out++ = Quantize(samples[channel][index], 32);
                }
            }
            return;
        }
    }
}

void WritePcmFloatInterleaved(const float* samples, int32_t sampleCount, int32_t channelCount,
                              PcmEncoding encoding, uint8_t* dst) {
    const int32_t total = sampleCount * channelCount;
    switch (encoding) {
        case PcmEncoding::kFloat: {
            std::memcpy(dst, samples, sizeof(float) * static_cast<size_t>(total));
            return;
        }
        case PcmEncoding::kInt16: {
            QuantizeToInt16(samples, reinterpret_cast<int16_t*>(dst), total);
            return;
        }
        case PcmEncoding::kInt24: {
            for (int32_t i = 0; i < total; ++i) {
                PutInt24(dst, Quantize(samples[i], 24));
                dst += 3;
            }
            return;
        }
        case PcmEncoding::kInt32: {
            auto* out = reinterpret_cast<int32_t*>(dst);
            for (int32_t i = 0; i < total; ++i) out[i] = Quantize(samples[i], 32);
            return;
        }
    }
}

}  // namespace echotide
