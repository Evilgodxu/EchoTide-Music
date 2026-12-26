// 频谱链路里的 PCM 侧批处理：整段降混与逐列强度归一化。
#include <cmath>
#include <cstdint>
#include <cstring>

#include "SpectrumFft.h"

namespace echotide {
namespace {

constexpr int32_t kFreqRows = 512;
constexpr float kMinRatio = 1e-9f;
constexpr float kLog10Of2 = 0.3010299956639812f;
constexpr float kDynamicRangeDb = 120.0f;
constexpr int32_t kMantissaSize = 2048;
constexpr int32_t kFractionBits = 12;
constexpr int32_t kFractionScale = 1 << kFractionBits;
constexpr int32_t kFractionMask = kFractionScale - 1;

struct DecibelTables {
    float mantissaLog[kMantissaSize + 1];
};

DecibelTables buildDecibelTables() {
    DecibelTables tables{};
    for (int32_t i = 0; i <= kMantissaSize; ++i) {
        tables.mantissaLog[i] = static_cast<float>(std::log10(1.0 + static_cast<double>(i) / kMantissaSize));
    }
    return tables;
}

const DecibelTables& decibelTables() {
    static const DecibelTables tables = buildDecibelTables();
    return tables;
}

inline float ReadSample(const uint8_t* p, int32_t encoding) {
    switch (encoding) {
        case 2: {  // ENCODING_16BIT
            const int32_t raw = static_cast<int16_t>(static_cast<uint32_t>(p[0]) |
                                                     (static_cast<uint32_t>(p[1]) << 8));
            return static_cast<float>(raw) / 32768.0f;
        }
        case 3: {  // ENCODING_8BIT
            return static_cast<float>((static_cast<int32_t>(p[0]) & 0xFF) - 128) / 128.0f;
        }
        case 4: {  // ENCODING_FLOAT
            const uint32_t bits = static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) |
                                  (static_cast<uint32_t>(p[2]) << 16) |
                                  (static_cast<uint32_t>(p[3]) << 24);
            float value;
            std::memcpy(&value, &bits, sizeof(value));
            return value;
        }
        case 21: {  // ENCODING_24BIT_PACKED
            int32_t value = static_cast<int32_t>(p[0]) | (static_cast<int32_t>(p[1]) << 8) |
                            (static_cast<int32_t>(p[2]) << 16);
            if ((value & 0x800000) != 0) value -= 0x1000000;
            return static_cast<float>(value) / 8388608.0f;
        }
        case 22: {  // ENCODING_32BIT
            const uint32_t bits = static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) |
                                  (static_cast<uint32_t>(p[2]) << 16) |
                                  (static_cast<uint32_t>(p[3]) << 24);
            int32_t value;
            std::memcpy(&value, &bits, sizeof(value));
            return static_cast<float>(value) / 2147483648.0f;
        }
        default:
            return 0.0f;
    }
}

int32_t BytesPerSample(int32_t encoding) {
    switch (encoding) {
        case 3:
            return 1;
        case 2:
            return 2;
        case 21:
            return 3;
        case 4:
        case 22:
            return 4;
        default:
            return 0;
    }
}

}  // namespace

void downmixPcm(const uint8_t* src, int32_t frames, int32_t channels, int32_t encoding,
                float* mono) {
    if (src == nullptr || mono == nullptr || frames <= 0 || channels <= 0) return;
    const int32_t bytesPerSample = BytesPerSample(encoding);
    if (bytesPerSample <= 0) return;
    const float channelScale = static_cast<float>(channels);
    if (encoding == 4 && channels == 2) {
        // 立体声浮点：连续解地址的简单循环交给编译器展开
        for (int32_t i = 0; i < frames; ++i) {
            const float left = ReadSample(src + static_cast<size_t>(i) * 8, 4);
            const float right = ReadSample(src + static_cast<size_t>(i) * 8 + 4, 4);
            mono[i] = (left + right) / channelScale;
        }
        return;
    }
    const uint8_t* cursor = src;
    for (int32_t i = 0; i < frames; ++i) {
        float acc = 0.0f;
        for (int32_t c = 0; c < channels; ++c) {
            acc += ReadSample(cursor, encoding);
            cursor += bytesPerSample;
        }
        mono[i] = acc / channelScale;
    }
}

void normaliseColumns(const float* power, int32_t columnCount, float peak, uint8_t* out) {
    if (power == nullptr || out == nullptr || columnCount <= 0 || !(peak > 0.0f)) return;
    const DecibelTables& tables = decibelTables();
    const int32_t total = columnCount * kFreqRows;
    for (int32_t i = 0; i < total; ++i) {
        const float ratio = power[i] / peak;
        const float safe = ratio < kMinRatio ? kMinRatio : ratio;
        uint32_t bits;
        std::memcpy(&bits, &safe, sizeof(bits));
        const int32_t exponent = static_cast<int32_t>((bits >> 23) & 0xFF) - 127;
        const uint32_t mantissa = bits & 0x7FFFFF;
        // 高位 11 位做查表索引，低 12 位做相邻档插值
        const uint32_t index = mantissa >> kFractionBits;
        const float fraction = static_cast<float>(mantissa & kFractionMask) / kFractionScale;
        const float base = tables.mantissaLog[index];
        const float log10Value =
            static_cast<float>(exponent) * kLog10Of2 + base +
            (tables.mantissaLog[index + 1] - base) * fraction;
        const float decibel = 10.0f * log10Value;
        const float scaled = (decibel + kDynamicRangeDb) / kDynamicRangeDb;
        const float scaledByte = scaled * 255.0f;
        int32_t level = static_cast<int32_t>(std::floor(scaledByte + 0.5f));
        if (!(scaledByte == scaledByte)) level = 0;
        if (level < 0) level = 0;
        if (level > 255) level = 255;
        out[i] = static_cast<uint8_t>(level);
    }
}

}  // namespace echotide