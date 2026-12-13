// ALAC 帧解码实现。
//
// 帧内参数逐帧从位流读入，帧间无状态；样本按源码字宽取补码后交给 PcmWriter。
// 算术依赖 -fwrapv（Int 溢出回绕）与编译器对算术右移的定义，改动循环时不要重排表达式。
// 只用 malloc/free 与裸指针：不引入 C++ 运行时的 new/delete 与异常表。
#include "AlacDecoderCore.h"

#include <cstdlib>
#include <cstring>

namespace echotide {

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

inline int32_t TruncateToWord(int32_t value, int32_t bits) {
    const int32_t shift = 32 - bits;
    if (shift <= 0) return value;
    return static_cast<int32_t>(static_cast<uint32_t>(value) << shift) >> shift;
}

inline int32_t SignOf(int32_t value) {
    return (value > 0) - (value < 0);
}

/** 前导零个数，入参为 0 时返回 32（与 JVM 的 numberOfLeadingZeros 一致） */
inline int32_t LeadingZeros(uint32_t value) {
    return value == 0 ? 32 : __builtin_clz(value);
}

/** 一次取一块零初始化的样本缓冲 */
int32_t* AllocSamples(int32_t count) {
    return static_cast<int32_t*>(std::calloc(static_cast<size_t>(count), sizeof(int32_t)));
}

/**
 * 从单个 64 位窗口里取一个 Golomb 码字，语义与 ReadScalar 逐位一致。
 * 每样本最多消耗 24 位（逃逸码 9+32），一次 8 字节重载即够，不必像逐位路径那样
 * 读前缀后再重载一次窗口——那一次重载是熵解码里最贵的一步。
 * 窗口不够时返回 false，交由调用方走逐位路径。
 */
bool WindowScalar(MsbBitReader& reader, uint32_t multiplier, int32_t remainderBits,
                  int32_t escapeBitWidth, uint32_t* value) {
    if (reader.bitsLeft() < 64) return false;
    const uint64_t window = reader.peek64();
    const uint32_t head = static_cast<uint32_t>(window >> 32);
    const uint32_t inverted = ~head;
    const int32_t prefix = inverted == 0 ? 32 : __builtin_clz(inverted);

    if (prefix >= static_cast<int32_t>(kMaxPrefix)) {
        const int32_t consumed = static_cast<int32_t>(kMaxPrefix) + escapeBitWidth;
        if (consumed > 64) return false;
        const uint64_t escape = escapeBitWidth == 32
                                        ? (window >> (64 - consumed))
                                        : ((window >> (64 - consumed)) &
                                           ((uint64_t{1} << escapeBitWidth) - 1));
        reader.skip(consumed);
        *value = static_cast<uint32_t>(escape);
        return true;
    }
    // 余数为 0/1 时，最末一位属于下一个码字，故只前进 remBits-1 位
    const int32_t remainderStart = 64 - prefix - 1 - remainderBits;
    const uint32_t remainder =
            static_cast<uint32_t>((window >> remainderStart) & ((1u << remainderBits) - 1u));
    const uint32_t base = static_cast<uint32_t>(prefix) * multiplier;
    if (remainderBits == 1) {
        reader.skip(prefix + 1);
        *value = base;
        return true;
    }
    if (remainder < 2) {
        reader.skip(prefix + 1 + remainderBits - 1);
        *value = base;
        return true;
    }
    reader.skip(prefix + 1 + remainderBits);
    *value = base + (remainder - 1);
    return true;
}

/** 零游程的窗口版，语义与 ReadZeroRun 一致 */
bool WindowZeroRun(MsbBitReader& reader, uint32_t multiplier, int32_t remainderBits,
                   uint32_t* value) {
    if (reader.bitsLeft() < 64) return false;
    const uint64_t window = reader.peek64();
    const uint32_t head = static_cast<uint32_t>(window >> 32);
    const uint32_t inverted = ~head;
    const int32_t prefix = inverted == 0 ? 32 : __builtin_clz(inverted);

    if (prefix >= static_cast<int32_t>(kMaxPrefix)) {
        const int32_t consumed = static_cast<int32_t>(kMaxPrefix) + static_cast<int32_t>(
                kZeroRunEscapeBits);
        if (consumed > 64) return false;
        reader.skip(consumed);
        *value = static_cast<uint32_t>((window >> (64 - consumed)) &
                                       ((uint64_t{1} << kZeroRunEscapeBits) - 1));
        return true;
    }
    if (prefix + 1 + remainderBits > 64) return false;
    const uint32_t remainder = static_cast<uint32_t>(
            (window >> (64 - prefix - 1 - remainderBits)) & ((1u << remainderBits) - 1u));
    uint32_t result = static_cast<uint32_t>(prefix) * multiplier + remainder - 1u;
    if (remainder < 2) {
        result -= (remainder - 1u);
        reader.skip(prefix + 1 + remainderBits - 1);
    } else {
        reader.skip(prefix + 1 + remainderBits);
    }
    *value = result;
    return true;
}

/**
 * 固定阶数的预测器恢复，逻辑与通用路径逐字一致，只把阶数变成编译期常量。
 * 编码端几乎只用 4 阶与 8 阶（实测两种各半），定长展开后循环控制、
 * 每拍的 (numActive - tap) 乘法与 coefs/out 的重复索引都不再需要。
 */
template <int32_t kOrder>
void RestoreFixedOrder(const int32_t* residual, int32_t* out, int32_t count, int32_t* coefs,
                       int32_t channelBits, int32_t denominatorShift) {
    out[0] = residual[0];
    const int32_t denominatorHalf = 1 << (denominatorShift - 1);

    for (int32_t index = 1; index <= kOrder; ++index) {
        out[index] = TruncateToWord(residual[index] + out[index - 1], channelBits);
    }

    for (int32_t index = kOrder + 1; index < count; ++index) {
        const int32_t reference = out[index - kOrder - 1];
        int32_t sum = 0;
#pragma clang loop unroll(full)
        for (int32_t tap = 0; tap < kOrder; ++tap) {
            sum += coefs[tap] * (out[index - 1 - tap] - reference);
        }
        const int32_t residualValue = residual[index];
        out[index] = TruncateToWord(
                residualValue + reference + ((sum + denominatorHalf) >> denominatorShift),
                channelBits);

        const int32_t errorSign = SignOf(residualValue);
        if (errorSign == 0) continue;
        int32_t remainingError = residualValue;
        for (int32_t tap = kOrder - 1; tap >= 0; --tap) {
            const int32_t difference = reference - out[index - 1 - tap];
            // 原式 applied × 差值恒为 ±|差值|，符号取残差符号；系数修正取两者符号之积
            const int32_t magnitude = difference < 0 ? -difference : difference;
            coefs[tap] = static_cast<int16_t>(coefs[tap] - SignOf(errorSign * difference));
            remainingError -=
                    (kOrder - tap) * ((errorSign > 0 ? magnitude : -magnitude) >> denominatorShift);
            if (errorSign > 0 && remainingError <= 0) break;
            if (errorSign < 0 && remainingError >= 0) break;
        }
    }
}

}  // namespace

AlacDecoderCore::AlacDecoderCore(const AlacConfig& config)
    : frameLength_(config.frameLength),
      bitDepth_(config.bitDepth),
      pb_(config.pb),
      mb_(config.mb),
      kb_(config.kb),
      channelCount_(config.channelCount),
      sampleCount_(0) {
    channels_ = static_cast<int32_t**>(std::calloc(static_cast<size_t>(channelCount_),
                                                   sizeof(int32_t*)));
    channelSamples_ = AllocSamples(frameLength_ * channelCount_);
    for (int32_t index = 0; index < channelCount_; ++index) {
        channels_[index] = channelSamples_ + index * frameLength_;
    }
    residual_ = AllocSamples(frameLength_);
    mixedLeft_ = AllocSamples(frameLength_);
    mixedRight_ = AllocSamples(frameLength_);
    extraLowBits_ = AllocSamples(frameLength_ * kChannelsPerPair);
    leftCoefficients_ = AllocSamples(kMaxCoefficients);
    rightCoefficients_ = AllocSamples(kMaxCoefficients);

    inputCapacity_ = frameLength_ * channelCount_ * 4 + MsbBitReader::kPadding;
    input_ = static_cast<uint8_t*>(std::calloc(static_cast<size_t>(inputCapacity_), 1));
}

AlacDecoderCore::~AlacDecoderCore() {
    std::free(channels_);
    std::free(channelSamples_);
    std::free(residual_);
    std::free(mixedLeft_);
    std::free(mixedRight_);
    std::free(extraLowBits_);
    std::free(leftCoefficients_);
    std::free(rightCoefficients_);
    std::free(input_);
}

uint8_t* AlacDecoderCore::writableInput(int32_t length) {
    ensureCapacity(length);
    // 尾部补零：位流越界读到的就是这些 0
    std::memset(input_ + length, 0, static_cast<size_t>(MsbBitReader::kPadding));
    return input_;
}

void AlacDecoderCore::ensureCapacity(int32_t bytes) {
    const int32_t needed = bytes + MsbBitReader::kPadding;
    if (needed <= inputCapacity_) return;
    std::free(input_);
    input_ = static_cast<uint8_t*>(std::calloc(static_cast<size_t>(needed), 1));
    inputCapacity_ = input_ == nullptr ? 0 : needed;
}

int32_t AlacDecoderCore::decode(const uint8_t* data, int32_t length) {
    if (length <= 0) return kEmptyFrame;
    if (input_ == nullptr) return kOutputTooSmall;
    std::memcpy(writableInput(length), data, static_cast<size_t>(length));
    return decodeInput(length);
}

int32_t AlacDecoderCore::decodeInput(int32_t length) {
    if (length <= 0 || input_ == nullptr) return kEmptyFrame;
    reader_.reset(input_, length * 8);
    int32_t channelIndex = 0;
    sampleCount_ = 0;
    while (true) {
        if (reader_.position() >= length * 8) return kStreamTruncated;
        const int32_t status = decodeElement(channelIndex);
        if (status != kOk) return status;
        if (channelIndex >= channelCount_) return sampleCount_;
    }
}

int32_t AlacDecoderCore::decodeElement(int32_t& channelIndex) {
    switch (reader_.read(kTagBits)) {
        case kIdSce:
        case kIdLfe: {
            const int32_t status = decodeSingleChannelElement(channelIndex);
            if (status != kOk) return status;
            channelIndex += 1;
            return kOk;
        }
        case kIdCpe: {
            // 声道放不下整个元素时忽略，元素与声道并非一一对应
            if (channelIndex + kChannelsPerPair <= channelCount_) {
                const int32_t status = decodeChannelPairElement(channelIndex);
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

int32_t AlacDecoderCore::decodeSingleChannelElement(int32_t channelIndex) {
    reader_.skip(kElementInstanceTagBits);
    reader_.skip(kUnusedHeaderBits);
    const int32_t headerByte = static_cast<int32_t>(reader_.read(kElementFlagsBits));
    const int32_t bytesShifted = (headerByte >> 1) & 0x03;
    if (bytesShifted == 3) return kHeaderOutOfRange;
    const bool partial = ((headerByte >> 3) & 0x07) != 0;
    const bool escape = (headerByte & 0x01) != 0;

    const int32_t samples = partial
                                    ? static_cast<int32_t>(reader_.read(kFrameSampleCountBits))
                                    : frameLength_;
    if (samples < 1 || samples > frameLength_) return kHeaderOutOfRange;
    sampleCount_ = samples;

    const int32_t channelBits = bitDepth_ - bytesShifted * 8;
    if (channelBits < 1 || channelBits > 32) return kHeaderOutOfRange;

    int32_t* target = channels_[channelIndex];
    if (escape) {
        readUncompressed(samples, channelBits, false);
        for (int32_t index = 0; index < samples; ++index) {
            target[index] = TruncateToWord(mixedLeft_[index], bitDepth_);
        }
        return kOk;
    }

    reader_.read(8);  // 解相关权重
    reader_.read(8);  // 解相关移位量，单声道读到即弃

    ChannelParameters parameters{};
    const int32_t status = readChannelParameters(samples, leftCoefficients_, &parameters);
    if (status != kOk) return status;
    const int32_t shiftStart = skipExtraLowBits(bytesShifted, samples);
    const int32_t residualStatus = readResiduals(samples, channelBits, parameters);
    if (residualStatus != kOk) return residualStatus;
    RestorePredictor(residual_, mixedLeft_, samples, leftCoefficients_, parameters.numActive,
                     channelBits, parameters.denominatorShift);
    readExtraLowBits(shiftStart, bytesShifted, samples);

    for (int32_t index = 0; index < samples; ++index) {
        target[index] = TruncateToWord(
                combineExtraLowBits(mixedLeft_[index], index, bytesShifted, escape), bitDepth_);
    }
    return kOk;
}

int32_t AlacDecoderCore::decodeChannelPairElement(int32_t channelIndex) {
    reader_.skip(kElementInstanceTagBits);
    reader_.skip(kUnusedHeaderBits);
    const int32_t headerByte = static_cast<int32_t>(reader_.read(kElementFlagsBits));
    const int32_t bytesShifted = (headerByte >> 1) & 0x03;
    if (bytesShifted == 3) return kHeaderOutOfRange;
    const bool partial = ((headerByte >> 3) & 0x07) != 0;
    const bool escape = (headerByte & 0x01) != 0;

    const int32_t samples = partial
                                    ? static_cast<int32_t>(reader_.read(kFrameSampleCountBits))
                                    : frameLength_;
    if (samples < 1 || samples > frameLength_) return kHeaderOutOfRange;
    sampleCount_ = samples;

    int32_t* leftChannel = channels_[channelIndex];
    int32_t* rightChannel = channels_[channelIndex + 1];

    if (escape) {
        // 未压缩元素不解相关，按源码字宽左右交错排布
        readUncompressed(samples, bitDepth_, true);
        for (int32_t index = 0; index < samples; ++index) {
            leftChannel[index] = TruncateToWord(mixedLeft_[index], bitDepth_);
            rightChannel[index] = TruncateToWord(mixedRight_[index], bitDepth_);
        }
        return kOk;
    }

    // 预测字宽比成品多一位，容纳解相关后的声道差
    const int32_t channelBits = bitDepth_ - bytesShifted * 8 + kChannelsPerPair - 1;
    if (channelBits < 1 || channelBits > 32) return kHeaderOutOfRange;

    const int32_t mixBits = static_cast<int32_t>(reader_.read(8));
    const int32_t mixWeight = static_cast<int8_t>(reader_.read(8));

    ChannelParameters left{};
    int32_t status = readChannelParameters(samples, leftCoefficients_, &left);
    if (status != kOk) return status;
    ChannelParameters right{};
    status = readChannelParameters(samples, rightCoefficients_, &right);
    if (status != kOk) return status;

    const int32_t shiftStart = skipExtraLowBits(bytesShifted, samples * kChannelsPerPair);

    status = readResiduals(samples, channelBits, left);
    if (status != kOk) return status;
    RestorePredictor(residual_, mixedLeft_, samples, leftCoefficients_, left.numActive, channelBits,
                     left.denominatorShift);

    status = readResiduals(samples, channelBits, right);
    if (status != kOk) return status;
    RestorePredictor(residual_, mixedRight_, samples, rightCoefficients_, right.numActive,
                     channelBits, right.denominatorShift);

    readExtraLowBits(shiftStart, bytesShifted, samples * kChannelsPerPair);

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

int32_t AlacDecoderCore::readChannelParameters(int32_t samples, int32_t* coefficients,
                                               ChannelParameters* parameters) {
    const int32_t modeAndShift = static_cast<int32_t>(reader_.read(8));
    const int32_t meanScaleAndOrder = static_cast<int32_t>(reader_.read(8));
    const int32_t numActive = meanScaleAndOrder & 0x1F;
    if (numActive >= samples) return kHeaderOutOfRange;
    const int32_t denominatorShift = modeAndShift & 0x0F;
    if (denominatorShift == 0) return kHeaderOutOfRange;
    for (int32_t index = 0; index < numActive; ++index) {
        coefficients[index] = static_cast<int16_t>(reader_.read(16));
    }
    parameters->mode = modeAndShift >> 4;
    parameters->denominatorShift = denominatorShift;
    parameters->meanScale = meanScaleAndOrder >> 5;
    parameters->numActive = numActive;
    return kOk;
}

int32_t AlacDecoderCore::readResiduals(int32_t samples, int32_t channelBits,
                                       const ChannelParameters& parameters) {
    const int32_t meanScale = (pb_ * parameters.meanScale) / 4;
    const int32_t status = EntropyDecode(reader_, residual_, samples, channelBits,
                                         static_cast<uint32_t>(mb_),
                                         static_cast<uint32_t>(meanScale),
                                         static_cast<uint32_t>(kb_));
    if (status != kOk) return status;
    if (parameters.mode != 0) {
        RestorePredictor(residual_, residual_, samples, nullptr, kFirstOrderMode, channelBits, 0);
    }
    return kOk;
}

int32_t AlacDecoderCore::skipExtraLowBits(int32_t bytesShifted, int32_t count) {
    if (bytesShifted == 0) return kNoShiftRegion;
    const int32_t start = reader_.position();
    reader_.skip(bytesShifted * 8 * count);
    return start;
}

void AlacDecoderCore::readExtraLowBits(int32_t start, int32_t bytesShifted, int32_t count) {
    if (start == kNoShiftRegion) return;
    const int32_t resume = reader_.position();
    reader_.seek(start);
    const int32_t bits = bytesShifted * 8;
    for (int32_t index = 0; index < count; ++index) {
        extraLowBits_[index] = static_cast<int32_t>(reader_.read(bits));
    }
    reader_.seek(resume);
}

int32_t AlacDecoderCore::combineExtraLowBits(int32_t value, int32_t lowBitIndex,
                                             int32_t bytesShifted, bool escape) const {
    if (escape || !carriesExtraLowBits()) return value;
    return (value << (bytesShifted * 8)) | extraLowBits_[lowBitIndex];
}

void AlacDecoderCore::readUncompressed(int32_t samples, int32_t channelBits, bool withRight) {
    for (int32_t index = 0; index < samples; ++index) {
        mixedLeft_[index] = TruncateToWord(static_cast<int32_t>(reader_.read(channelBits)),
                                           channelBits);
        if (withRight) {
            mixedRight_[index] = TruncateToWord(static_cast<int32_t>(reader_.read(channelBits)),
                                                channelBits);
        }
    }
}

// —— 熵解码 ——

uint32_t AlacDecoderCore::ReadScalar(MsbBitReader& reader, uint32_t multiplier,
                                     int32_t remainderBits, int32_t escapeBitWidth) {
    const int32_t prefix = reader.leadingOnes();
    if (prefix >= static_cast<int32_t>(kMaxPrefix)) {
        reader.skip(static_cast<int32_t>(kMaxPrefix));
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

uint32_t AlacDecoderCore::ReadZeroRun(MsbBitReader& reader, uint32_t multiplier,
                                      int32_t remainderBits) {
    const int32_t prefix = reader.leadingOnes();
    if (prefix >= static_cast<int32_t>(kMaxPrefix)) {
        reader.skip(static_cast<int32_t>(kMaxPrefix));
        return reader.read(static_cast<int32_t>(kZeroRunEscapeBits));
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

int32_t AlacDecoderCore::EntropyDecode(MsbBitReader& reader, int32_t* out, int32_t sampleCount,
                                       int32_t escapeBitWidth, uint32_t initialMean,
                                       uint32_t meanScale, uint32_t meanLimitShift) {
    const uint32_t meanLimitMask = (1u << meanLimitShift) - 1u;
    uint32_t mean = initialMean;
    uint32_t zeroMode = 0;
    int32_t produced = 0;
    while (produced < sampleCount) {
        const uint32_t meanValue = mean >> kMeanShift;
        int32_t k = 31 - LeadingZeros(meanValue + 3u);
        if (k > static_cast<int32_t>(meanLimitShift)) k = static_cast<int32_t>(meanLimitShift);
        uint32_t n = 0;
        if (!WindowScalar(reader, (1u << k) - 1u, k, escapeBitWidth, &n)) {
            n = ReadScalar(reader, (1u << k) - 1u, k, escapeBitWidth);
        }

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
            uint32_t run = 0;
            if (!WindowZeroRun(reader, runBits, zeroRunShift, &run)) {
                run = ReadZeroRun(reader, runBits, zeroRunShift);
            }
            if (static_cast<int64_t>(produced) + static_cast<int64_t>(run) > sampleCount) {
                return kStreamTruncated;
            }
            for (uint32_t index = 0; index < run; ++index) out[produced++] = 0;
            if (run >= kZeroRunLimit) zeroMode = 0;
            mean = 0;
        }
    }
    return kOk;
}

// —— 预测 ——

void AlacDecoderCore::RestorePredictor(const int32_t* residual, int32_t* out, int32_t count,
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
    // 常规阶数走定长展开，其余落回通用循环
    if (numActive == 4) {
        RestoreFixedOrder<4>(residual, out, count, coefs, channelBits, denominatorShift);
        return;
    }
    if (numActive == 8) {
        RestoreFixedOrder<8>(residual, out, count, coefs, channelBits, denominatorShift);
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

}  // namespace echotide
