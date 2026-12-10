#include "PcmWriter.h"

#include <cstring>
#include <utility>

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

/** 两种字长间平移：源更宽截断，更窄补齐 */
inline int32_t Rescale(int32_t value, int32_t fromBits, int32_t toBits) {
    return fromBits > toBits ? value >> (fromBits - toBits) : value << (toBits - fromBits);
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
            auto* out = reinterpret_cast<int16_t*>(dst);
            for (int32_t index = 0; index < sampleCount; ++index) {
                for (int32_t channel = 0; channel < channelCount; ++channel) {
                    *out++ = static_cast<int16_t>(Rescale(samples[channel][index], bitDepth, 16));
                }
            }
            return;
        }
        case PcmEncoding::kInt24: {
            for (int32_t index = 0; index < sampleCount; ++index) {
                for (int32_t channel = 0; channel < channelCount; ++channel) {
                    PutInt24(dst, Rescale(samples[channel][index], bitDepth, 24));
                    dst += 3;
                }
            }
            return;
        }
        case PcmEncoding::kInt32: {
            auto* out = reinterpret_cast<int32_t*>(dst);
            for (int32_t index = 0; index < sampleCount; ++index) {
                for (int32_t channel = 0; channel < channelCount; ++channel) {
                    *out++ = Rescale(samples[channel][index], bitDepth, 32);
                }
            }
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
            auto* out = reinterpret_cast<int16_t*>(dst);
            for (int32_t i = 0; i < total; ++i) out[i] = static_cast<int16_t>(Quantize(samples[i], 16));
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
