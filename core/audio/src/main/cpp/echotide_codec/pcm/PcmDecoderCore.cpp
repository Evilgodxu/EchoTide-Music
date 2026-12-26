#include "PcmDecoderCore.h"

#include <cmath>
#include <cstdlib>
#include <cstring>
#include <new>

#include "../codec_common/CodecStatus.h"

namespace echotide {
namespace {

constexpr int32_t kIma4BlockBytes = 34;
constexpr int32_t kIma4FramesPerUnit = 64;
constexpr int32_t kIma4MaxStepIndex = 88;

constexpr int32_t kIma4IndexTable[16] = {
    -1, -1, -1, -1, 2, 4, 6, 8, -1, -1, -1, -1, 2, 4, 6, 8,
};

constexpr int32_t kIma4StepTable[89] = {
    7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31,
    34, 37, 41, 45, 50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143,
    157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658,
    724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024,
    3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
    15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767,
};

constexpr int32_t DecodeUlaw(int32_t byte) {
    const int32_t u = (~byte) & 0xFF;
    const int32_t sign = u & 0x80;
    const int32_t exponent = (u >> 4) & 0x07;
    const int32_t mantissa = u & 0x0F;
    const int32_t magnitude = (((mantissa << 3) + 0x84) << exponent) - 0x84;
    return sign != 0 ? -magnitude : magnitude;
}

constexpr int32_t DecodeAlaw(int32_t byte) {
    const int32_t a = byte ^ 0x55;
    int32_t value = (a & 0x0F) << 4;
    const int32_t segment = (a & 0x70) >> 4;
    if (segment == 0) {
        value += 8;
    } else if (segment == 1) {
        value += 0x108;
    } else {
        value += 0x108;
        value = value << (segment - 1);
    }
    return (a & 0x80) != 0 ? value : -value;
}

struct G711Tables {
    int16_t ulaw[256];
    int16_t alaw[256];
};

constexpr G711Tables BuildG711Tables() {
    G711Tables tables{};
    for (int32_t i = 0; i < 256; ++i) {
        tables.ulaw[i] = static_cast<int16_t>(DecodeUlaw(i));
        tables.alaw[i] = static_cast<int16_t>(DecodeAlaw(i));
    }
    return tables;
}

constexpr G711Tables kG711Tables = BuildG711Tables();

// 左对齐 32 位整型与目标编码之间的换算，口径同 Kotlin 侧 PcmConversion
inline int32_t FloatToPcm32(float value) {
    if (value < 0.0f) {
        const float scaled = -value * -2147483648.0f;
        if (!(scaled == scaled)) return 0;
        if (scaled <= -2147483648.0f) return INT32_MIN;
        if (scaled >= 2147483648.0f) return INT32_MAX;
        return static_cast<int32_t>(scaled);
    }
    const float scaled = value * 2147483647.0f;
    if (!(scaled == scaled)) return 0;
    if (scaled >= 2147483648.0f) return INT32_MAX;
    if (scaled <= -2147483648.0f) return INT32_MIN;
    return static_cast<int32_t>(scaled);
}

inline int32_t DoubleToPcm32(double value) {
    const double scaled = value * 2147483648.0;
    if (!(scaled == scaled)) return 0;
    const double rounded = std::floor(scaled + 0.5);
    if (rounded > 2147483647.0) return INT32_MAX;
    if (rounded < -2147483648.0) return INT32_MIN;
    return static_cast<int32_t>(rounded);
}

inline float Pcm32ToFloat(int32_t pcm32) {
    if (pcm32 < 0) {
        return -static_cast<float>(pcm32) / static_cast<float>(INT32_MIN);
    }
    return static_cast<float>(pcm32) / static_cast<float>(INT32_MAX);
}

inline float ReadLeFloat(const uint8_t* p) {
    const uint32_t bits = static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) |
                          (static_cast<uint32_t>(p[2]) << 16) | (static_cast<uint32_t>(p[3]) << 24);
    float value;
    std::memcpy(&value, &bits, sizeof(value));
    return value;
}

inline uint32_t ReadLe32(const uint8_t* p) {
    return static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) |
           (static_cast<uint32_t>(p[2]) << 16) | (static_cast<uint32_t>(p[3]) << 24);
}

inline uint64_t ReadLe64(const uint8_t* p) {
    uint64_t value = 0;
    for (int32_t i = 0; i < 8; ++i) {
        value |= static_cast<uint64_t>(p[i]) << (i * 8);
    }
    return value;
}

inline uint64_t ByteSwap64(uint64_t value) {
    return ((value & 0x00000000000000FFULL) << 56) | ((value & 0x000000000000FF00ULL) << 40) |
           ((value & 0x0000000000FF0000ULL) << 24) | ((value & 0x00000000FF000000ULL) << 8) |
           ((value & 0x000000FF00000000ULL) >> 8) | ((value & 0x0000FF0000000000ULL) >> 24) |
           ((value & 0x00FF000000000000ULL) >> 40) | ((value & 0xFF00000000000000ULL) >> 56);
}

inline int32_t ReadFloatAsPcm32(float value) {
    if (value < -1.0f) value = -1.0f;
    if (value > 1.0f) value = 1.0f;
    return FloatToPcm32(value);
}

inline int32_t ReadDoubleAsPcm32(double value) {
    if (value < -1.0) value = -1.0;
    if (value > 1.0) value = 1.0;
    return DoubleToPcm32(value);
}

// 每个源格式的字节数
template <PcmSourceFormat kFormat>
constexpr int32_t SourceBytes() {
    if constexpr (kFormat == PcmSourceFormat::kPcm8 || kFormat == PcmSourceFormat::kPcm8Signed) {
        return 1;
    } else if constexpr (kFormat == PcmSourceFormat::kPcm16 || kFormat == PcmSourceFormat::kPcm16Big) {
        return 2;
    } else if constexpr (kFormat == PcmSourceFormat::kPcm24 || kFormat == PcmSourceFormat::kPcm24Big) {
        return 3;
    } else if constexpr (kFormat == PcmSourceFormat::kPcmDouble ||
                         kFormat == PcmSourceFormat::kPcmDoubleBig) {
        return 8;
    } else {
        return 4;
    }
}

// 读一个源样本为左对齐 32 位整型，逐位对齐 PcmConversion.readAs32BitIntPcm
template <PcmSourceFormat kFormat>
inline int32_t ReadSample(const uint8_t* p) {
    if constexpr (kFormat == PcmSourceFormat::kPcm8) {
        return static_cast<int32_t>((static_cast<uint32_t>(p[0] & 0xFF) - 128u) << 24);
    } else if constexpr (kFormat == PcmSourceFormat::kPcm8Signed) {
        return static_cast<int32_t>(static_cast<uint32_t>(static_cast<int32_t>(p[0])) << 24);
    } else if constexpr (kFormat == PcmSourceFormat::kPcm16) {
        return static_cast<int32_t>((static_cast<uint32_t>(p[0]) << 16) |
                                    (static_cast<uint32_t>(p[1]) << 24));
    } else if constexpr (kFormat == PcmSourceFormat::kPcm16Big) {
        return static_cast<int32_t>((static_cast<uint32_t>(p[0]) << 24) |
                                    (static_cast<uint32_t>(p[1]) << 16));
    } else if constexpr (kFormat == PcmSourceFormat::kPcm24) {
        return static_cast<int32_t>((static_cast<uint32_t>(p[0]) << 8) |
                                    (static_cast<uint32_t>(p[1]) << 16) |
                                    (static_cast<uint32_t>(p[2]) << 24));
    } else if constexpr (kFormat == PcmSourceFormat::kPcm24Big) {
        return static_cast<int32_t>((static_cast<uint32_t>(p[0]) << 24) |
                                    (static_cast<uint32_t>(p[1]) << 16) |
                                    (static_cast<uint32_t>(p[2]) << 8));
    } else if constexpr (kFormat == PcmSourceFormat::kPcm32) {
        return static_cast<int32_t>(ReadLe32(p));
    } else if constexpr (kFormat == PcmSourceFormat::kPcm32Big) {
        return static_cast<int32_t>((static_cast<uint32_t>(p[0]) << 24) |
                                    (static_cast<uint32_t>(p[1]) << 16) |
                                    (static_cast<uint32_t>(p[2]) << 8) |
                                    static_cast<uint32_t>(p[3]));
    } else if constexpr (kFormat == PcmSourceFormat::kPcmFloat) {
        return ReadFloatAsPcm32(ReadLeFloat(p));
    } else if constexpr (kFormat == PcmSourceFormat::kPcmFloatBig) {
        const uint32_t bits = ((static_cast<uint32_t>(p[0]) << 24) |
                               (static_cast<uint32_t>(p[1]) << 16) |
                               (static_cast<uint32_t>(p[2]) << 8) |
                               static_cast<uint32_t>(p[3]));
        float value;
        std::memcpy(&value, &bits, sizeof(value));
        return ReadFloatAsPcm32(value);
    } else if constexpr (kFormat == PcmSourceFormat::kPcmDouble) {
        const uint64_t bits = ReadLe64(p);
        double value;
        std::memcpy(&value, &bits, sizeof(value));
        return ReadDoubleAsPcm32(value);
    } else {
        const uint64_t bits = ByteSwap64(ReadLe64(p));
        double value;
        std::memcpy(&value, &bits, sizeof(value));
        return ReadDoubleAsPcm32(value);
    }
}

template <PcmEncoding kEncoding>
inline void StoreSample(uint8_t*& dst, int32_t pcm32) {
    if constexpr (kEncoding == PcmEncoding::kInt16) {
        dst[0] = static_cast<uint8_t>((pcm32 >> 16) & 0xFF);
        dst[1] = static_cast<uint8_t>((pcm32 >> 24) & 0xFF);
        dst += 2;
    } else if constexpr (kEncoding == PcmEncoding::kInt24) {
        dst[0] = static_cast<uint8_t>((pcm32 >> 8) & 0xFF);
        dst[1] = static_cast<uint8_t>((pcm32 >> 16) & 0xFF);
        dst[2] = static_cast<uint8_t>((pcm32 >> 24) & 0xFF);
        dst += 3;
    } else if constexpr (kEncoding == PcmEncoding::kInt32) {
        dst[0] = static_cast<uint8_t>(pcm32 & 0xFF);
        dst[1] = static_cast<uint8_t>((pcm32 >> 8) & 0xFF);
        dst[2] = static_cast<uint8_t>((pcm32 >> 16) & 0xFF);
        dst[3] = static_cast<uint8_t>((pcm32 >> 24) & 0xFF);
        dst += 4;
    } else {
        const float value = Pcm32ToFloat(pcm32);
        uint32_t bits;
        std::memcpy(&bits, &value, sizeof(bits));
        dst[0] = static_cast<uint8_t>(bits & 0xFF);
        dst[1] = static_cast<uint8_t>((bits >> 8) & 0xFF);
        dst[2] = static_cast<uint8_t>((bits >> 16) & 0xFF);
        dst[3] = static_cast<uint8_t>((bits >> 24) & 0xFF);
        dst += 4;
    }
}

template <PcmSourceFormat kFormat, PcmEncoding kEncoding>
void WriteLinearTyped(const uint8_t* input, int32_t totalSamples, uint8_t* dst) {
    constexpr int32_t kBytes = SourceBytes<kFormat>();
    uint8_t* cursor = dst;
    for (int32_t i = 0; i < totalSamples; ++i) {
        StoreSample<kEncoding>(cursor, ReadSample<kFormat>(input));
        input += kBytes;
    }
}

template <PcmSourceFormat kFormat>
void WriteLinear(const uint8_t* input, int32_t totalSamples, PcmEncoding encoding, uint8_t* dst) {
    switch (encoding) {
        case PcmEncoding::kFloat:
            WriteLinearTyped<kFormat, PcmEncoding::kFloat>(input, totalSamples, dst);
            break;
        case PcmEncoding::kInt16:
            WriteLinearTyped<kFormat, PcmEncoding::kInt16>(input, totalSamples, dst);
            break;
        case PcmEncoding::kInt24:
            WriteLinearTyped<kFormat, PcmEncoding::kInt24>(input, totalSamples, dst);
            break;
        case PcmEncoding::kInt32:
            WriteLinearTyped<kFormat, PcmEncoding::kInt32>(input, totalSamples, dst);
            break;
    }
}

template <PcmEncoding kEncoding>
void WriteShortsTyped(const int16_t* samples, int32_t totalSamples, uint8_t* dst) {
    uint8_t* cursor = dst;
    for (int32_t i = 0; i < totalSamples; ++i) {
        const int32_t pcm32 = static_cast<int32_t>(
            static_cast<uint32_t>(static_cast<uint16_t>(samples[i])) << 16);
        StoreSample<kEncoding>(cursor, pcm32);
    }
}

void WriteShorts(const int16_t* samples, int32_t totalSamples, PcmEncoding encoding, uint8_t* dst) {
    switch (encoding) {
        case PcmEncoding::kFloat:
            WriteShortsTyped<PcmEncoding::kFloat>(samples, totalSamples, dst);
            break;
        case PcmEncoding::kInt16:
            WriteShortsTyped<PcmEncoding::kInt16>(samples, totalSamples, dst);
            break;
        case PcmEncoding::kInt24:
            WriteShortsTyped<PcmEncoding::kInt24>(samples, totalSamples, dst);
            break;
        case PcmEncoding::kInt32:
            WriteShortsTyped<PcmEncoding::kInt32>(samples, totalSamples, dst);
            break;
    }
}

}  // namespace

PcmDecoderCore::PcmDecoderCore(int32_t sourceFormat, int32_t channelCount)
    : sourceFormat_(sourceFormat), channelCount_(channelCount) {
    switch (static_cast<PcmSourceFormat>(sourceFormat)) {
        case PcmSourceFormat::kPcm8:
        case PcmSourceFormat::kPcm8Signed:
            sourceBytes_ = 1;
            linear_ = true;
            break;
        case PcmSourceFormat::kPcm16:
        case PcmSourceFormat::kPcm16Big:
            sourceBytes_ = 2;
            linear_ = true;
            break;
        case PcmSourceFormat::kPcm24:
        case PcmSourceFormat::kPcm24Big:
            sourceBytes_ = 3;
            linear_ = true;
            break;
        case PcmSourceFormat::kPcm32:
        case PcmSourceFormat::kPcm32Big:
        case PcmSourceFormat::kPcmFloat:
        case PcmSourceFormat::kPcmFloatBig:
            sourceBytes_ = 4;
            linear_ = true;
            break;
        case PcmSourceFormat::kPcmDouble:
        case PcmSourceFormat::kPcmDoubleBig:
            sourceBytes_ = 8;
            linear_ = true;
            break;
        case PcmSourceFormat::kUlaw:
        case PcmSourceFormat::kAlaw:
            sourceBytes_ = 1;
            linear_ = false;
            break;
        case PcmSourceFormat::kIma4:
            sourceBytes_ = 0;
            linear_ = false;
            break;
        default:
            sourceBytes_ = 0;
            linear_ = false;
            break;
    }
    frameBytes_ = sourceBytes_ * channelCount_;
}

PcmDecoderCore::~PcmDecoderCore() {
    std::free(input_);
    std::free(samples_);
    std::free(imaPredictor_);
    std::free(imaStepIndex_);
}

PcmDecoderCore* PcmDecoderCore::create(int32_t sourceFormat, int32_t channelCount) {
    if (sourceFormat < static_cast<int32_t>(PcmSourceFormat::kPcm8) ||
        sourceFormat > static_cast<int32_t>(PcmSourceFormat::kIma4)) {
        return nullptr;
    }
    if (channelCount <= 0 || channelCount > 64) return nullptr;
    void* storage = std::malloc(sizeof(PcmDecoderCore));
    if (storage == nullptr) return nullptr;
    auto* core = new (storage) PcmDecoderCore(sourceFormat, channelCount);
    if (!core->linear_) {
        core->imaPredictor_ = static_cast<int32_t*>(std::calloc(static_cast<size_t>(channelCount),
                                                                sizeof(int32_t)));
        core->imaStepIndex_ = static_cast<int32_t*>(std::calloc(static_cast<size_t>(channelCount),
                                                                sizeof(int32_t)));
        if (core->imaPredictor_ == nullptr || core->imaStepIndex_ == nullptr) {
            core->~PcmDecoderCore();
            std::free(core);
            return nullptr;
        }
    }
    return core;
}

int32_t PcmDecoderCore::usableInputBytes(int32_t length) const {
    if (!linear_ || length <= 0 || frameBytes_ <= 0) return 0;
    return (length / frameBytes_) * frameBytes_;
}

uint8_t* PcmDecoderCore::writableInput(int32_t bytes) {
    if (!ensureInput(bytes)) return nullptr;
    return input_;
}

int32_t PcmDecoderCore::decodeInput(int32_t bytes) {
    if (!linear_ || bytes <= 0 || frameBytes_ <= 0) {
        sampleCount_ = 0;
        return 0;
    }
    sampleCount_ = bytes / frameBytes_;
    return sampleCount_;
}

int32_t PcmDecoderCore::clear() {
    sampleCount_ = 0;
    return 0;
}

bool PcmDecoderCore::ensureInput(int32_t bytes) {
    if (bytes <= inputCapacity_) return input_ != nullptr;
    const int32_t next = bytes > inputCapacity_ * 2 ? bytes : inputCapacity_ * 2;
    auto* grown = static_cast<uint8_t*>(std::realloc(input_, static_cast<size_t>(next)));
    if (grown == nullptr) return false;
    input_ = grown;
    inputCapacity_ = next;
    return true;
}

bool PcmDecoderCore::ensureShorts(int32_t samples) {
    if (samples <= samplesCapacity_) return samples_ != nullptr;
    const int32_t next = samples > samplesCapacity_ * 2 ? samples : samplesCapacity_ * 2;
    auto* grown = static_cast<int16_t*>(std::realloc(samples_, sizeof(int16_t) * static_cast<size_t>(next)));
    if (grown == nullptr) return false;
    samples_ = grown;
    samplesCapacity_ = next;
    return true;
}

int16_t PcmDecoderCore::expandNibble(int32_t channel, int32_t nibble) {
    const int32_t step = kIma4StepTable[imaStepIndex_[channel]];
    int32_t diff = step >> 3;
    if ((nibble & 4) != 0) diff += step;
    if ((nibble & 2) != 0) diff += step >> 1;
    if ((nibble & 1) != 0) diff += step >> 2;
    const int32_t predictor = imaPredictor_[channel];
    int32_t next = (nibble & 8) != 0 ? predictor - diff : predictor + diff;
    if (next < -32768) next = -32768;
    if (next > 32767) next = 32767;
    imaPredictor_[channel] = next;
    int32_t stepIndex = imaStepIndex_[channel] + kIma4IndexTable[nibble];
    if (stepIndex < 0) stepIndex = 0;
    if (stepIndex > kIma4MaxStepIndex) stepIndex = kIma4MaxStepIndex;
    imaStepIndex_[channel] = stepIndex;
    return static_cast<int16_t>(next);
}

int32_t PcmDecoderCore::decodeCompressed(const uint8_t* data, int32_t length) {
    if (linear_ || data == nullptr || length <= 0) {
        sampleCount_ = 0;
        return 0;
    }
    const int32_t format = sourceFormat_;
    if (format == static_cast<int32_t>(PcmSourceFormat::kUlaw) ||
        format == static_cast<int32_t>(PcmSourceFormat::kAlaw)) {
        const int32_t frames = length / channelCount_;
        if (frames <= 0) {
            sampleCount_ = 0;
            return 0;
        }
        const int32_t total = frames * channelCount_;
        if (!ensureShorts(total)) return kOutputTooSmall;
        const int16_t* table = format == static_cast<int32_t>(PcmSourceFormat::kUlaw)
                                   ? kG711Tables.ulaw
                                   : kG711Tables.alaw;
        for (int32_t i = 0; i < total; ++i) {
            samples_[i] = table[data[i]];
        }
        sampleCount_ = frames;
        return frames;
    }
    // IMA4：一次可喂入多个 34 字节/声道的 64 帧块
    const int32_t blockBytes = kIma4BlockBytes * channelCount_;
    const int32_t units = length / blockBytes;
    if (units <= 0) {
        sampleCount_ = 0;
        return 0;
    }
    const int32_t totalFrames = units * kIma4FramesPerUnit;
    if (!ensureShorts(totalFrames * channelCount_)) return kOutputTooSmall;
    for (int32_t unit = 0; unit < units; ++unit) {
        const uint8_t* unitData = data + unit * blockBytes;
        const int32_t base = unit * kIma4FramesPerUnit * channelCount_;
        for (int32_t channel = 0; channel < channelCount_; ++channel) {
            const uint8_t* block = unitData + channel * kIma4BlockBytes;
            const int32_t rawHeader = (static_cast<int32_t>(block[0]) << 8) | block[1];
            const int32_t signedHeader = static_cast<int16_t>(rawHeader);
            const int32_t headerStep = signedHeader & 0x7F;
            const int32_t headerPredictor = signedHeader & ~0x7F;
            int32_t diff = headerPredictor - imaPredictor_[channel];
            if (diff < 0) diff = -diff;
            const bool sameState = imaStepIndex_[channel] == headerStep && diff <= 0x7F;
            if (!sameState) {
                imaStepIndex_[channel] = headerStep;
                imaPredictor_[channel] = headerPredictor;
            }
            if (imaStepIndex_[channel] > kIma4MaxStepIndex) return kHeaderOutOfRange;
            int32_t outIndex = base + channel;
            for (int32_t m = 0; m < kIma4FramesPerUnit; m += 2) {
                const int32_t packed = block[2 + (m / 2)];
                samples_[outIndex] = expandNibble(channel, packed & 0x0F);
                outIndex += channelCount_;
                samples_[outIndex] = expandNibble(channel, (packed >> 4) & 0x0F);
                outIndex += channelCount_;
            }
        }
    }
    sampleCount_ = totalFrames;
    return totalFrames;
}

void PcmDecoderCore::writePcm(PcmEncoding encoding, uint8_t* dst) const {
    if (sampleCount_ <= 0 || dst == nullptr) return;
    const int32_t total = sampleCount_ * channelCount_;
    if (!linear_) {
        WriteShorts(samples_, total, encoding, dst);
        return;
    }
    switch (static_cast<PcmSourceFormat>(sourceFormat_)) {
        case PcmSourceFormat::kPcm8:
            WriteLinear<PcmSourceFormat::kPcm8>(input_, total, encoding, dst);
            break;
        case PcmSourceFormat::kPcm8Signed:
            WriteLinear<PcmSourceFormat::kPcm8Signed>(input_, total, encoding, dst);
            break;
        case PcmSourceFormat::kPcm16:
            WriteLinear<PcmSourceFormat::kPcm16>(input_, total, encoding, dst);
            break;
        case PcmSourceFormat::kPcm16Big:
            WriteLinear<PcmSourceFormat::kPcm16Big>(input_, total, encoding, dst);
            break;
        case PcmSourceFormat::kPcm24:
            WriteLinear<PcmSourceFormat::kPcm24>(input_, total, encoding, dst);
            break;
        case PcmSourceFormat::kPcm24Big:
            WriteLinear<PcmSourceFormat::kPcm24Big>(input_, total, encoding, dst);
            break;
        case PcmSourceFormat::kPcm32:
            WriteLinear<PcmSourceFormat::kPcm32>(input_, total, encoding, dst);
            break;
        case PcmSourceFormat::kPcm32Big:
            WriteLinear<PcmSourceFormat::kPcm32Big>(input_, total, encoding, dst);
            break;
        case PcmSourceFormat::kPcmFloat:
            WriteLinear<PcmSourceFormat::kPcmFloat>(input_, total, encoding, dst);
            break;
        case PcmSourceFormat::kPcmFloatBig:
            WriteLinear<PcmSourceFormat::kPcmFloatBig>(input_, total, encoding, dst);
            break;
        case PcmSourceFormat::kPcmDouble:
            WriteLinear<PcmSourceFormat::kPcmDouble>(input_, total, encoding, dst);
            break;
        case PcmSourceFormat::kPcmDoubleBig:
            WriteLinear<PcmSourceFormat::kPcmDoubleBig>(input_, total, encoding, dst);
            break;
        default:
            break;
    }
}

}  // namespace echotide