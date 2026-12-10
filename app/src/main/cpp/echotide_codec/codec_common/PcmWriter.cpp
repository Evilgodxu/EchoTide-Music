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

}  // namespace echotide
