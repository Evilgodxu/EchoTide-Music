// ALAC 帧解码核实现。
//
// 与 Kotlin 实现（alac/AlacFrameDecoder 及其熵解码/预测器）逐位等价：
// JVM 的 Int 溢出即回绕、shr 即算术右移，本文件依赖 -fwrapv 与编译器对算术右移的定义，
// 改动循环时不要用会重新结合表达式的写法。
#include "AlacDecoderCore.h"

#include <cstring>

namespace echoalac {

namespace {

constexpr int32_t kChannelsPerPair = 2;

/** 预测阶数占 5 位，系数缓冲按 32 个设 */
constexpr int32_t kMaxCoefficients = 32;

constexpr int32_t kNoShiftRegion = -1;

/** 一阶线性外推：不带系数，逐样本差分累加 */
constexpr int32_t kFirstOrderMode = 31;

// 语法元素类型
constexpr uint32_t kIdSce = 0;
constexpr uint32_t kIdCpe = 1;
constexpr uint32_t kIdLfe = 3;
constexpr uint32_t kIdEnd = 7;

constexpr int32_t kTagBits = 3;
constexpr int32_t kElementInstanceTagBits = 4;
constexpr int32_t kUnusedHeaderBits = 12;
constexpr int32_t kElementFlagsBits = 4;
constexpr int32_t kFrameSampleCountBits = 32;

// 自适应 Golomb 熵解码常量
constexpr uint32_t kMeanShift = 9;
constexpr uint32_t kOneInFixedPoint = 1u << kMeanShift;
constexpr uint32_t kMeanFractionShift = 2;
constexpr uint32_t kZeroRunBaseBits = 24;
constexpr uint32_t kZeroRunMeanOffset = 1u << (kMeanShift - kMeanFractionShift - 3);
constexpr uint32_t kZeroRunMeanShift = kMeanShift - kMeanFractionShift - 1;
constexpr uint32_t kMaxPrefix = 9;
constexpr uint32_t kZeroRunEscapeBits = 16;
constexpr uint32_t kZeroRunLimit = 0xFFFF;
constexpr uint32_t kMeanClampThreshold = 0xFFFF;

/** 位流尾部补零的字节数：4 字节窗口的最大越界量与容错余量 */
constexpr int32_t kInputPadding = 8;

inline int32_t TruncateToWord(int32_t value, int32_t bits) {
    const int32_t shift = 32 - bits;
    if (shift <= 0) return value;
    return static_cast<int32_t>(static_cast<uint32_t>(value) << shift) >> shift;
}

inline int32_t SignOf(int32_t value) {
    return (value > 0) - (value < 0);
}

inline int32_t LeadingZeros(uint32_t value) {
    return value == 0 ? 32 : __builtin_clz(value);
}

}  // namespace

// —— 位流 ——

uint32_t DecoderCore::BitReader::peek(int32_t count) const {
    if (count <= 0) return 0;
    const int32_t bitOffset = pos & 7;
    if (pos >= 0 && pos + count <= sizeBits) {
        // 尾部补齐 8 字节，0..7 位偏移下的 32 位取位都落在缓冲内
        uint64_t word;
        std::memcpy(&word, data + (pos >> 3), sizeof(word));
        word = __builtin_bswap64(word);
        const uint32_t mask = count == 32 ? 0xFFFFFFFFu : ((1u << count) - 1u);
        return static_cast<uint32_t>(word >> (64 - bitOffset - count)) & mask;
    }
    // 越界与尾部：逐位取，缺失的位按 0 补（不读残留字节，同 Kotlin 实现）
    uint32_t result = 0;
    for (int32_t index = 0; index < count; ++index) {
        const int32_t bit = pos + index;
        uint32_t bitValue = 0;
        if (bit >= 0 && bit < sizeBits) {
            bitValue = (data[bit >> 3] >> (7 - (bit & 7))) & 1u;
        }
        result = (result << 1) | bitValue;
    }
    return result;
}

uint32_t DecoderCore::BitReader::read(int32_t count) {
    const uint32_t value = peek(count);
    pos += count;
    return value;
}

// —— 熵解码 ——

int32_t DecoderCore::LeadingOnes(const BitReader& reader) {
    return LeadingZeros(~reader.peek(32));
}

uint32_t DecoderCore::ReadScalar(BitReader& reader, uint32_t multiplier,
                                int32_t remainderBits, int32_t escapeBitWidth) {
    const int32_t prefix = LeadingOnes(reader);
    if (prefix >= static_cast<int32_t>(kMaxPrefix)) {
        reader.skip(kMaxPrefix);
        return reader.read(escapeBitWidth);
    }
    reader.skip(prefix + 1);
    if (remainderBits == 1) return static_cast<uint32_t>(prefix);
    const uint32_t remainder = reader.peek(remainderBits);
    reader.skip(remainderBits - 1);
    const uint32_t base = static_cast<uint32_t>(prefix) * multiplier;
    // 余数 0/1 时那一位不属于本字段，位流上已由上面的少跳一位归还
    if (remainder < 2) return base;
    reader.skip(1);
    return base + (remainder - 1);
}

uint32_t DecoderCore::ReadZeroRun(BitReader& reader, uint32_t multiplier,
                                  int32_t remainderBits) {
    const int32_t prefix = LeadingOnes(reader);
    if (prefix >= static_cast<int32_t>(kMaxPrefix)) {
        reader.skip(kMaxPrefix);
        return reader.read(kZeroRunEscapeBits);
    }
    reader.skip(prefix + 1);
    const uint32_t remainder = reader.peek(remainderBits);
    reader.skip(remainderBits);
    uint32_t result = static_cast<uint32_t>(prefix) * multiplier + remainder - 1u;
    if (remainder < 2) {
        result -= (remainder - 1u);
        reader.skip(-1);
    }
    return result;
}

int32_t DecoderCore::EntropyDecode(BitReader& reader, int32_t* out, int32_t sampleCount,
                                   int32_t escapeBitWidth, uint32_t initialMean,
                                   uint32_t meanScale, uint32_t meanLimitShift) {
    const uint32_t meanLimitMask = (1u << meanLimitShift) - 1u;
    uint32_t mean = initialMean;
    uint32_t zeroMode = 0;
    int32_t produced = 0;
    while (produced < sampleCount) {
        const uint32_t meanValue = mean >> kMeanShift;
        int32_t k = 31 - LeadingZeros(meanValue + 3u);
        if (static_cast<uint32_t>(k) > meanLimitShift) k = static_cast<int32_t>(meanLimitShift);
        const uint32_t n = ReadScalar(reader, (1u << k) - 1u, k, escapeBitWidth);

        // 最低位为符号位：奇负偶正
        const uint32_t encoded = n + zeroMode;
        const uint32_t magnitude = (encoded + 1u) >> 1;
        out[produced] = (encoded & 1u) != 0 ? -static_cast<int32_t>(magnitude)
                                            : static_cast<int32_t>(magnitude);
        produced++;

        mean = meanScale * encoded + mean - ((meanScale * mean) >> kMeanShift);
        if (n > kMeanClampThreshold) mean = kMeanClampThreshold;

        zeroMode = 0;
        if ((mean << kMeanFractionShift) < kOneInFixedPoint && produced < sampleCount) {
            zeroMode = 1;
            int32_t zeroRunShift = LeadingZeros(mean) - static_cast<int32_t>(kZeroRunBaseBits) +
                                   static_cast<int32_t>((mean + kZeroRunMeanOffset) >>
                                                        kZeroRunMeanShift);
            // 均值低于 1.0 才进这里，实测落在 1..8；夹住只为杜绝移位越界
            if (zeroRunShift < 0) zeroRunShift = 0;
            if (zeroRunShift > 31) zeroRunShift = 31;
            const uint32_t runBits = ((1u << zeroRunShift) - 1u) & meanLimitMask;
            const uint32_t run = ReadZeroRun(reader, runBits, zeroRunShift);
            if (static_cast<int64_t>(produced) + static_cast<int64_t>(run) > sampleCount) {
                return kZeroRunOverflow;
            }
            for (uint32_t index = 0; index < run; ++index) out[produced++] = 0;
            if (run >= kZeroRunLimit) zeroMode = 0;
            mean = 0;
        }
    }
    return kOk;
}

// —— 预测 ——

void DecoderCore::RestorePredictor(const int32_t* residual, int32_t* out, int32_t count,
                                   int32_t* coefs, int32_t numActive, int32_t channelBits,
                                   int32_t denominatorShift) {
    out[0] = residual[0];
    if (numActive == 0) {
        // 无系数即残差本身就是样本
        if (count > 1 && residual != out) {
            std::memcpy(out + 1, residual + 1, sizeof(int32_t) * static_cast<size_t>(count - 1));
        }
        return;
    }
    if (numActive == kFirstOrderMode) {
        int32_t previous = out[0];
        for (int32_t index = 1; index < count; ++index) {
            previous = TruncateToWord(residual[index] + previous, channelBits);
            out[index] = previous;
        }
        return;
    }

    const int32_t denominatorHalf = 1 << (denominatorShift - 1);

    // 前若干样本没有足够历史，退化为差分累加
    for (int32_t index = 1; index <= numActive; ++index) {
        out[index] = TruncateToWord(residual[index] + out[index - 1], channelBits);
    }

    const int32_t distance = numActive + 1;
    for (int32_t index = distance; index < count; ++index) {
        const int32_t reference = out[index - distance];
        int32_t sum = 0;
        for (int32_t tap = 0; tap < numActive; ++tap) {
            sum += coefs[tap] * (out[index - 1 - tap] - reference);
        }
        const int32_t residualValue = residual[index];
        const int32_t error =
                residualValue + reference + ((sum + denominatorHalf) >> denominatorShift);
        out[index] = TruncateToWord(error, channelBits);

        // 系数按残差符号微调，误差耗尽即停
        const int32_t errorSign = SignOf(residualValue);
        if (errorSign == 0) continue;
        int32_t remainingError = residualValue;
        for (int32_t tap = numActive - 1; tap >= 0; --tap) {
            const int32_t difference = reference - out[index - 1 - tap];
            const int32_t step = SignOf(difference);
            // 系数按 16 位存取，回写须截断，与编码端一致
            coefs[tap] = static_cast<int16_t>(coefs[tap] - SignOf(step * errorSign));
            const int32_t applied = errorSign > 0 ? step : -step;
            remainingError -= (numActive - tap) * ((applied * difference) >> denominatorShift);
            if (errorSign > 0 && remainingError <= 0) break;
            if (errorSign < 0 && remainingError >= 0) break;
        }
    }
}

// —— 解码核 ——

DecoderCore::DecoderCore(const Config& config)
    : frameLength_(config.frameLength),
      bitDepth_(config.bitDepth),
      pb_(config.pb),
      mb_(config.mb),
      kb_(config.kb),
      channelCount_(config.channelCount),
      sampleCount_(0) {
    channels_ = new int32_t*[channelCount_];
    for (int32_t index = 0; index < channelCount_; ++index) {
        channels_[index] = new int32_t[frameLength_]();
    }
    residual_ = new int32_t[frameLength_]();
    mixedLeft_ = new int32_t[frameLength_]();
    mixedRight_ = new int32_t[frameLength_]();
    extraLowBits_ = new int32_t[frameLength_ * kChannelsPerPair]();
    leftCoefficients_ = new int32_t[kMaxCoefficients]();
    rightCoefficients_ = new int32_t[kMaxCoefficients]();

    inputCapacity_ = frameLength_ * channelCount_ * 4 + kInputPadding;
    input_ = new uint8_t[inputCapacity_]();
}

DecoderCore::~DecoderCore() {
    for (int32_t index = 0; index < channelCount_; ++index) {
        delete[] channels_[index];
    }
    delete[] channels_;
    delete[] residual_;
    delete[] mixedLeft_;
    delete[] mixedRight_;
    delete[] extraLowBits_;
    delete[] leftCoefficients_;
    delete[] rightCoefficients_;
    delete[] input_;
}

void DecoderCore::ensureCapacity(int32_t bytes) {
    const int64_t needed = static_cast<int64_t>(bytes) + kInputPadding;
    if (needed <= inputCapacity_) return;
    auto* grown = new uint8_t[needed]();
    delete[] input_;
    input_ = grown;
    inputCapacity_ = static_cast<int32_t>(needed);
}

uint8_t* DecoderCore::writableInput(int32_t length) {
    ensureCapacity(length);
    // 尾部补零：位流越界读到的就是这些 0
    std::memset(input_ + length, 0, static_cast<size_t>(kInputPadding));
    return input_;
}

int32_t DecoderCore::decode(const uint8_t* data, int32_t length) {
    if (length <= 0) return kEmptyFrame;
    std::memcpy(writableInput(length), data, static_cast<size_t>(length));
    return decodeInput(length);
}

int32_t DecoderCore::decodeInput(int32_t length) {
    if (length <= 0) return kEmptyFrame;
    BitReader reader{input_, length * 8, 0};
    int32_t channelIndex = 0;
    sampleCount_ = 0;
    while (true) {
        if (reader.pos >= reader.sizeBits) return kStreamTruncated;
        const int32_t status = decodeElement(reader, channelIndex);
        if (status != kOk) return status;
        if (channelIndex >= channelCount_) return sampleCount_;
    }
}

int32_t DecoderCore::decodeElement(BitReader& reader, int32_t& channelIndex) {
    switch (reader.read(kTagBits)) {
        case kIdSce:
        case kIdLfe: {
            const int32_t status = decodeSingleChannelElement(reader, channelIndex);
            if (status != kOk) return status;
            channelIndex += 1;
            return kOk;
        }
        case kIdCpe: {
            // 声道放不下整个元素时忽略，元素与声道并非一一对应
            if (channelIndex + kChannelsPerPair <= channelCount_) {
                const int32_t status = decodeChannelPairElement(reader, channelIndex);
                if (status != kOk) return status;
                channelIndex += kChannelsPerPair;
            }
            return kOk;
        }
        case kIdEnd:
            // 结束元素后只剩填充位，本帧起止由容器给出
            channelIndex = channelCount_;
            return kOk;
        default:
            return kUnsupportedElement;
    }
}

int32_t DecoderCore::decodeSingleChannelElement(BitReader& reader, int32_t channelIndex) {
    reader.skip(kElementInstanceTagBits);
    reader.skip(kUnusedHeaderBits);
    const int32_t headerByte = static_cast<int32_t>(reader.read(kElementFlagsBits));
    const int32_t bytesShifted = (headerByte >> 1) & 0x03;
    if (bytesShifted == 3) return kIllegalShiftBytes;
    const bool partial = ((headerByte >> 3) & 0x07) != 0;
    const bool escape = (headerByte & 0x01) != 0;

    const int32_t samples = partial ? static_cast<int32_t>(reader.read(kFrameSampleCountBits))
                                    : frameLength_;
    if (samples < 1 || samples > frameLength_) return kSampleCountOutOfRange;
    sampleCount_ = samples;

    const int32_t channelBits = bitDepth_ - bytesShifted * 8;
    if (channelBits < 1 || channelBits > 32) return kChannelBitsOutOfRange;

    int32_t* target = channels_[channelIndex];
    if (escape) {
        readUncompressed(reader, samples, channelBits, false);
        for (int32_t index = 0; index < samples; ++index) {
            target[index] = TruncateToWord(mixedLeft_[index], bitDepth_);
        }
        return kOk;
    }

    reader.read(8);  // 解相关权重
    reader.read(8);  // 解相关移位量，单声道读到即弃

    ChannelParameters parameters{};
    const int32_t status = readChannelParameters(reader, samples, leftCoefficients_, &parameters);
    if (status != kOk) return status;
    const int32_t shiftStart = skipExtraLowBits(reader, bytesShifted, samples);
    const int32_t residualStatus = readResiduals(reader, samples, channelBits, parameters);
    if (residualStatus != kOk) return residualStatus;
    RestorePredictor(residual_, mixedLeft_, samples, leftCoefficients_, parameters.numActive,
                     channelBits, parameters.denominatorShift);
    readExtraLowBits(reader, shiftStart, bytesShifted, samples);

    for (int32_t index = 0; index < samples; ++index) {
        target[index] = TruncateToWord(
                combineExtraLowBits(mixedLeft_[index], index, bytesShifted, escape), bitDepth_);
    }
    return kOk;
}

int32_t DecoderCore::decodeChannelPairElement(BitReader& reader, int32_t channelIndex) {
    reader.skip(kElementInstanceTagBits);
    reader.skip(kUnusedHeaderBits);
    const int32_t headerByte = static_cast<int32_t>(reader.read(kElementFlagsBits));
    const int32_t bytesShifted = (headerByte >> 1) & 0x03;
    if (bytesShifted == 3) return kIllegalShiftBytes;
    const bool partial = ((headerByte >> 3) & 0x07) != 0;
    const bool escape = (headerByte & 0x01) != 0;

    const int32_t samples = partial ? static_cast<int32_t>(reader.read(kFrameSampleCountBits))
                                    : frameLength_;
    if (samples < 1 || samples > frameLength_) return kSampleCountOutOfRange;
    sampleCount_ = samples;

    int32_t* leftChannel = channels_[channelIndex];
    int32_t* rightChannel = channels_[channelIndex + 1];

    if (escape) {
        // 未压缩元素不解相关，按源码字宽左右交错排布
        readUncompressed(reader, samples, bitDepth_, true);
        for (int32_t index = 0; index < samples; ++index) {
            leftChannel[index] = TruncateToWord(mixedLeft_[index], bitDepth_);
            rightChannel[index] = TruncateToWord(mixedRight_[index], bitDepth_);
        }
        return kOk;
    }

    // 预测字宽比成品多一位，容纳解相关后的声道差
    const int32_t channelBits = bitDepth_ - bytesShifted * 8 + kChannelsPerPair - 1;
    if (channelBits < 1 || channelBits > 32) return kChannelBitsOutOfRange;

    const int32_t mixBits = static_cast<int32_t>(reader.read(8));
    const int32_t mixWeight = static_cast<int8_t>(reader.read(8));

    ChannelParameters left{};
    int32_t status = readChannelParameters(reader, samples, leftCoefficients_, &left);
    if (status != kOk) return status;
    ChannelParameters right{};
    status = readChannelParameters(reader, samples, rightCoefficients_, &right);
    if (status != kOk) return status;

    const int32_t shiftStart = skipExtraLowBits(reader, bytesShifted, samples * kChannelsPerPair);

    status = readResiduals(reader, samples, channelBits, left);
    if (status != kOk) return status;
    RestorePredictor(residual_, mixedLeft_, samples, leftCoefficients_, left.numActive, channelBits,
                     left.denominatorShift);

    status = readResiduals(reader, samples, channelBits, right);
    if (status != kOk) return status;
    RestorePredictor(residual_, mixedRight_, samples, rightCoefficients_, right.numActive,
                     channelBits, right.denominatorShift);

    readExtraLowBits(reader, shiftStart, bytesShifted, samples * kChannelsPerPair);

    if (mixWeight != 0) {
        for (int32_t index = 0; index < samples; ++index) {
            const int32_t leftValue = mixedLeft_[index] + mixedRight_[index] -
                                      ((mixWeight * mixedRight_[index]) >> mixBits);
            const int32_t rightValue = leftValue - mixedRight_[index];
            leftChannel[index] = TruncateToWord(
                    combineExtraLowBits(leftValue, index * kChannelsPerPair, bytesShifted, escape),
                    bitDepth_);
            rightChannel[index] = TruncateToWord(
                    combineExtraLowBits(rightValue, index * kChannelsPerPair + 1, bytesShifted,
                                        escape),
                    bitDepth_);
        }
    } else {
        for (int32_t index = 0; index < samples; ++index) {
            leftChannel[index] = TruncateToWord(
                    combineExtraLowBits(mixedLeft_[index], index * kChannelsPerPair, bytesShifted,
                                        escape),
                    bitDepth_);
            rightChannel[index] = TruncateToWord(
                    combineExtraLowBits(mixedRight_[index], index * kChannelsPerPair + 1,
                                        bytesShifted, escape),
                    bitDepth_);
        }
    }
    return kOk;
}

int32_t DecoderCore::readChannelParameters(BitReader& reader, int32_t samples,
                                          int32_t* coefficients, ChannelParameters* parameters) {
    const int32_t modeAndShift = static_cast<int32_t>(reader.read(8));
    const int32_t meanScaleAndOrder = static_cast<int32_t>(reader.read(8));
    const int32_t numActive = meanScaleAndOrder & 0x1F;
    if (numActive >= samples) return kPredictorOrderTooLarge;
    const int32_t denominatorShift = modeAndShift & 0x0F;
    if (denominatorShift == 0) return kZeroDenominatorShift;
    for (int32_t index = 0; index < numActive; ++index) {
        coefficients[index] = static_cast<int16_t>(reader.read(16));
    }
    parameters->mode = modeAndShift >> 4;
    parameters->denominatorShift = denominatorShift;
    parameters->meanScale = meanScaleAndOrder >> 5;
    parameters->numActive = numActive;
    return kOk;
}

int32_t DecoderCore::readResiduals(BitReader& reader, int32_t samples, int32_t channelBits,
                                   const ChannelParameters& parameters) {
    const int32_t meanScale = (pb_ * parameters.meanScale) / 4;
    const int32_t status = EntropyDecode(reader, residual_, samples, channelBits,
                                         static_cast<uint32_t>(mb_),
                                         static_cast<uint32_t>(meanScale),
                                         static_cast<uint32_t>(kb_));
    if (status != kOk) return status;
    if (parameters.mode != 0) {
        RestorePredictor(residual_, residual_, samples, nullptr, kFirstOrderMode, channelBits, 0);
    }
    return kOk;
}

int32_t DecoderCore::skipExtraLowBits(BitReader& reader, int32_t bytesShifted, int32_t count) {
    if (bytesShifted == 0) return kNoShiftRegion;
    const int32_t start = reader.pos;
    reader.skip(bytesShifted * 8 * count);
    return start;
}

void DecoderCore::readExtraLowBits(BitReader& reader, int32_t start, int32_t bytesShifted,
                                   int32_t count) {
    if (start == kNoShiftRegion) return;
    const int32_t resume = reader.pos;
    reader.pos = start;
    const int32_t bits = bytesShifted * 8;
    for (int32_t index = 0; index < count; ++index) {
        extraLowBits_[index] = static_cast<int32_t>(reader.read(bits));
    }
    reader.pos = resume;
}

int32_t DecoderCore::combineExtraLowBits(int32_t value, int32_t lowBitIndex, int32_t bytesShifted,
                                         bool escape) const {
    if (escape || !carriesExtraLowBits()) return value;
    return (value << (bytesShifted * 8)) | extraLowBits_[lowBitIndex];
}

void DecoderCore::readUncompressed(BitReader& reader, int32_t samples, int32_t channelBits,
                                   bool withRight) {
    for (int32_t index = 0; index < samples; ++index) {
        mixedLeft_[index] = TruncateToWord(static_cast<int32_t>(reader.read(channelBits)),
                                          channelBits);
        if (withRight) {
            mixedRight_[index] = TruncateToWord(static_cast<int32_t>(reader.read(channelBits)),
                                               channelBits);
        }
    }
}

}  // namespace echoalac
