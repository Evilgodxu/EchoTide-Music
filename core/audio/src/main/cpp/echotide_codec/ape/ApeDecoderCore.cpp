// APE 帧解码实现（Monkey's Audio 3.99+ 格式）。
//
// 解码流程按官方 MACLib 的逆运算展开：寄存器式范围解码（逐声道自适应模型）
// → 多级自适应预测器 → 可选 NN 滤波器（按压缩等级 16/64/256/1280 阶）
// → 未准备阶段还原中侧立体声与多声道布局。
// 帧尾 CRC 与官方一致（标准 CRC-32 取反后右移一位），校验不过整帧拒收；
// 24 位流在 CRC 不过时按官方兼容逻辑用 interim 方式重试一次。
// 只出整数样本，位深对齐交给 PcmWriter；算术按 32 位回绕，依赖 -fwrapv。
#include "ApeDecoderCore.h"

#include <cstdlib>
#include <cstring>
#include <new>
#include <type_traits>

namespace echotide {

namespace {

constexpr int32_t kMaxChannels = 32;
constexpr uint32_t kBottomValue = 1u << 23;
constexpr uint32_t kOverflowPivot = 32768;
constexpr int32_t kWindowBlocks = 256;
constexpr int32_t kWindowHistory = 8;
constexpr int32_t kNnWidth = 512;

const uint32_t kRangeTotal2[65] = {
        0,     19578, 36160, 48417, 56323, 60899, 63265, 64435, 64971, 65232, 65351, 65416, 65447,
        65466, 65476, 65482, 65485, 65488, 65490, 65491, 65492, 65493, 65494, 65495, 65496, 65497,
        65498, 65499, 65500, 65501, 65502, 65503, 65504, 65505, 65506, 65507, 65508, 65509, 65510,
        65511, 65512, 65513, 65514, 65515, 65516, 65517, 65518, 65519, 65520, 65521, 65522, 65523,
        65524, 65525, 65526, 65527, 65528, 65529, 65530, 65531, 65532, 65533, 65534, 65535, 65536};
const uint32_t kRangeWidth2[64] = {
        19578, 16582, 12257, 7906, 4576, 2366, 1170, 536, 261, 119, 65, 31, 19, 10, 6, 3,
        3,     2,     1,    1,    1,    1,    1,    1,   1,   1,   1,  1,  1,  1,  1, 1,
        1,     1,     1,    1,    1,    1,    1,    1,   1,   1,   1,  1,  1,  1,  1, 1,
        1,     1,     1,    1,    1,    1,    1,    1,   1,   1,   1,  1,  1,  1,  1, 1};
const uint32_t kSumMinBoundary[33] = {
        0,          32,         64,        128,       256,       512,       1024,      2048,
        4096,       8192,       16384,     32768,     65536,     131072,    262144,    524288,
        1048576,    2097152,    4194304,   8388608,   16777216,  33554432,  67108864,  134217728,
        268435456,  536870912,  1073741824, 2147483648u, 0,        0,         0,         0,
        0};

uint32_t MaskBits(int32_t bits) {
    return bits >= 32 ? 0xFFFFFFFFu : ((1u << bits) - 1u);
}

short SaturatedShortFromInt(int32_t value) {
    const short narrow = static_cast<short>(value);
    if (narrow != value) {
        return static_cast<short>((value >> 31) ^ 0x7FFF);
    }
    return narrow;
}

short SaturatedShortFromInt(int64_t value) {
    const short narrow = static_cast<short>(value);
    if (narrow != value) {
        return static_cast<short>((value >> 63) ^ 0x7FFF);
    }
    return narrow;
}

int32_t SignExtend24(int32_t value) {
    const uint32_t low = static_cast<uint32_t>(value) & 0xFFFFFFu;
    return (low & 0x800000u) != 0 ? static_cast<int32_t>(low | 0xFF000000u)
                                  : static_cast<int32_t>(low);
}

template <typename T>
T Asr(T value, int32_t shift) {
    // 明确按算术右移处理负数，避免实现差异
    if (shift <= 0) return value;
    if constexpr (std::is_signed_v<T>) {
        using U = std::make_unsigned_t<T>;
        const int32_t width = static_cast<int32_t>(sizeof(T) * 8);
        const U bits = static_cast<U>(value);
        if (shift >= width) return value < 0 ? static_cast<T>(-1) : static_cast<T>(0);
        U result = bits >> shift;
        if (value < 0) {
            result |= static_cast<U>(~static_cast<U>(0)) << (width - shift);
        }
        return static_cast<T>(result);
    } else {
        return static_cast<T>(value >> shift);
    }
}

template <typename T, int32_t Window, int32_t History>
struct RollBufferFast {
    T data[Window + History];
    int32_t current = History;

    void Flush() {
        for (T& value : data) value = static_cast<T>(0);
        current = History;
    }

    T& operator[](int32_t index) { return data[current + index]; }

    void Roll() {
        for (int32_t index = 0; index < History; ++index) {
            data[index] = data[current - History + index];
        }
        current = History;
    }

    void IncrementFast() { ++current; }
};

template <typename T>
struct RollBuffer {
    T* data = nullptr;
    int32_t history = 0;
    int32_t current = 0;

    bool Init(int32_t order) {
        history = order;
        current = order;
        data = static_cast<T*>(std::calloc(static_cast<size_t>(kNnWidth + order), sizeof(T)));
        return data != nullptr;
    }

    void Release() {
        std::free(data);
        data = nullptr;
    }

    void Flush() {
        if (data == nullptr) return;
        std::memset(data, 0, sizeof(T) * static_cast<size_t>(kNnWidth + history));
        current = history;
    }

    T& operator[](int32_t index) { return data[current + index]; }

    void Roll() {
        std::memmove(data, data + current - history, sizeof(T) * static_cast<size_t>(history));
        current = history;
    }

    void IncrementSafe() {
        ++current;
        if (current == kNnWidth + history) Roll();
    }
};

template <typename INTTYPE, typename DATATYPE>
struct NnFilter {
    int32_t order = 0;
    int32_t shift = 0;
    int32_t oneShifted = 0;
    DATATYPE* coefficients = nullptr;
    RollBuffer<DATATYPE> input;
    RollBuffer<DATATYPE> delta;
    INTTYPE runningAverage = 0;

    bool Init(int32_t orderValue, int32_t shiftValue) {
        order = orderValue;
        shift = shiftValue;
        oneShifted = 1 << (shiftValue - 1);
        coefficients = static_cast<DATATYPE*>(
                std::calloc(static_cast<size_t>(orderValue), sizeof(DATATYPE)));
        if (coefficients == nullptr) return false;
        return input.Init(orderValue) && delta.Init(orderValue);
    }

    void Release() {
        std::free(coefficients);
        coefficients = nullptr;
        input.Release();
        delta.Release();
    }

    void Flush() {
        if (coefficients == nullptr) return;
        std::memset(coefficients, 0, sizeof(DATATYPE) * static_cast<size_t>(order));
        input.Flush();
        delta.Flush();
        runningAverage = 0;
    }

    INTTYPE DotProduct(const DATATYPE* values, const DATATYPE* weights) const {
        if constexpr (sizeof(DATATYPE) == 2) {
            uint32_t sum = 0;
            for (int32_t index = 0; index < order; ++index) {
                const int32_t product = static_cast<int32_t>(values[index]) *
                                        static_cast<int32_t>(weights[index]);
                sum += static_cast<uint32_t>(product);
            }
            return static_cast<INTTYPE>(static_cast<int32_t>(sum));
        } else {
            int64_t sum = 0;
            for (int32_t index = 0; index < order; ++index) {
                const int32_t product = static_cast<int32_t>(
                        static_cast<uint32_t>(values[index]) *
                        static_cast<uint32_t>(weights[index]));
                sum += product;
            }
            return static_cast<INTTYPE>(sum);
        }
    }

    void Adapt(DATATYPE* weights, const DATATYPE* adapt, INTTYPE direction) {
        if (direction < 0) {
            for (int32_t index = 0; index < order; ++index) {
                weights[index] = static_cast<DATATYPE>(weights[index] + adapt[index]);
            }
        } else if (direction > 0) {
            for (int32_t index = 0; index < order; ++index) {
                weights[index] = static_cast<DATATYPE>(weights[index] - adapt[index]);
            }
        }
    }

    void UpdateDelta(INTTYPE output) {
        const INTTYPE magnitude = output < 0 ? static_cast<INTTYPE>(-output) : output;
        DATATYPE first;
        if (magnitude > runningAverage * 3) {
            first = static_cast<DATATYPE>((Asr(output, 25) & 64) - 32);
        } else if (magnitude > (runningAverage * 4) / 3) {
            first = static_cast<DATATYPE>((Asr(output, 26) & 32) - 16);
        } else if (magnitude > 0) {
            first = static_cast<DATATYPE>((Asr(output, 27) & 16) - 8);
        } else {
            first = 0;
        }
        delta[0] = first;
        runningAverage += (magnitude - runningAverage) / 16;
        delta[-1] = Asr(delta[-1], 1);
        delta[-2] = Asr(delta[-2], 1);
        delta[-8] = Asr(delta[-8], 1);
    }

    INTTYPE Decompress(INTTYPE inputValue, bool interim) {
        const INTTYPE dot = DotProduct(&input[-order], coefficients);
        INTTYPE output;
        if (!interim) {
            output = static_cast<INTTYPE>(inputValue + Asr(dot + oneShifted, shift));
        } else {
            const int64_t wide = static_cast<int64_t>(dot) + oneShifted;
            output = static_cast<INTTYPE>(inputValue + static_cast<INTTYPE>(wide >> shift));
        }
        Adapt(coefficients, &delta[-order], inputValue);
        UpdateDelta(output);
        input[0] = static_cast<DATATYPE>(SaturatedShortFromInt(output));
        input.IncrementSafe();
        delta.IncrementSafe();
        return output;
    }
};

template <typename INTTYPE>
struct ScaledFirstOrderFilter {
    int32_t lastValue = 0;

    void Flush() { lastValue = 0; }

    INTTYPE Compress(int32_t input) {
        const INTTYPE result = static_cast<INTTYPE>(
                input - Asr(static_cast<INTTYPE>(lastValue) * 31, 5));
        lastValue = input;
        return result;
    }

    int32_t Decompress(INTTYPE input) {
        lastValue = static_cast<int32_t>(
                input + Asr(static_cast<INTTYPE>(lastValue) * 31, 5));
        return lastValue;
    }
};

template <typename INTTYPE, typename DATATYPE>
struct Predictor {
    RollBufferFast<INTTYPE, kWindowBlocks, kWindowHistory> predictionA;
    RollBufferFast<INTTYPE, kWindowBlocks, kWindowHistory> predictionB;
    RollBufferFast<INTTYPE, kWindowBlocks, kWindowHistory> adaptA;
    RollBufferFast<INTTYPE, kWindowBlocks, kWindowHistory> adaptB;
    ScaledFirstOrderFilter<INTTYPE> stageA;
    ScaledFirstOrderFilter<INTTYPE> stageB;
    NnFilter<INTTYPE, DATATYPE> nn0;
    NnFilter<INTTYPE, DATATYPE> nn1;
    NnFilter<INTTYPE, DATATYPE> nn2;
    bool hasNn0 = false;
    bool hasNn1 = false;
    bool hasNn2 = false;
    INTTYPE coefficientsA[8] = {};
    INTTYPE coefficientsB[8] = {};
    INTTYPE lastValueA = 0;
    int32_t currentIndex = 0;
    int32_t bitsPerSample = 16;
    bool valid = true;

    bool Init(int32_t compressionLevel, int32_t bits, int32_t fileVersion) {
        (void) fileVersion;
        bitsPerSample = bits;
        if (compressionLevel == 2000) {
            hasNn0 = true;
            valid = nn0.Init(16, 11);
        } else if (compressionLevel == 3000) {
            hasNn0 = true;
            valid = nn0.Init(64, 11);
        } else if (compressionLevel == 4000) {
            hasNn0 = true;
            hasNn1 = true;
            valid = nn0.Init(256, 13) && nn1.Init(32, 10);
        } else if (compressionLevel == 5000) {
            hasNn0 = true;
            hasNn1 = true;
            hasNn2 = true;
            valid = nn0.Init(1280, 15) && nn1.Init(256, 13) && nn2.Init(16, 11);
        } else if (compressionLevel != 1000) {
            valid = false;
        }
        return valid;
    }

    void Release() {
        nn0.Release();
        nn1.Release();
        nn2.Release();
    }

    void Flush() {
        nn0.Flush();
        nn1.Flush();
        nn2.Flush();
        std::memset(coefficientsA, 0, sizeof(coefficientsA));
        std::memset(coefficientsB, 0, sizeof(coefficientsB));
        predictionA.Flush();
        predictionB.Flush();
        adaptA.Flush();
        adaptB.Flush();
        coefficientsA[0] = 360;
        coefficientsA[1] = 317;
        coefficientsA[2] = -109;
        coefficientsA[3] = 98;
        stageA.Flush();
        stageB.Flush();
        lastValueA = 0;
        currentIndex = 0;
    }

    int32_t Decompress(int64_t rawA, int64_t rawB, bool interim) {
        if (currentIndex == kWindowBlocks) {
            predictionA.Roll();
            predictionB.Roll();
            adaptA.Roll();
            adaptB.Roll();
            currentIndex = 0;
        }
        INTTYPE a = static_cast<INTTYPE>(rawA);
        const INTTYPE b = static_cast<INTTYPE>(rawB);

        if (hasNn2) a = nn2.Decompress(a, interim);
        if (hasNn1) a = nn1.Decompress(a, interim);
        if (hasNn0) a = nn0.Decompress(a, interim);

        predictionA[0] = lastValueA;
        predictionA[-1] = predictionA[0] - predictionA[-1];
        predictionB[0] = stageB.Compress(static_cast<int32_t>(b));
        predictionB[-1] = predictionB[0] - predictionB[-1];

        INTTYPE currentA;
        if (bitsPerSample <= 16 || sizeof(INTTYPE) == 8) {
            const INTTYPE predictionAValue =
                    predictionA[0] * coefficientsA[0] +
                    predictionA[-1] * coefficientsA[1] +
                    predictionA[-2] * coefficientsA[2] +
                    predictionA[-3] * coefficientsA[3];
            const INTTYPE predictionBValue =
                    predictionB[0] * coefficientsB[0] +
                    predictionB[-1] * coefficientsB[1] +
                    predictionB[-2] * coefficientsB[2] +
                    predictionB[-3] * coefficientsB[3] +
                    predictionB[-4] * coefficientsB[4];
            currentA = a + Asr(predictionAValue + Asr(predictionBValue, 1), 10);
        } else {
            const int64_t predictionAValue =
                    static_cast<int64_t>(predictionA[0]) * coefficientsA[0] +
                    static_cast<int64_t>(predictionA[-1]) * coefficientsA[1] +
                    static_cast<int64_t>(predictionA[-2]) * coefficientsA[2] +
                    static_cast<int64_t>(predictionA[-3]) * coefficientsA[3];
            const int64_t predictionBValue =
                    static_cast<int64_t>(predictionB[0]) * coefficientsB[0] +
                    static_cast<int64_t>(predictionB[-1]) * coefficientsB[1] +
                    static_cast<int64_t>(predictionB[-2]) * coefficientsB[2] +
                    static_cast<int64_t>(predictionB[-3]) * coefficientsB[3] +
                    static_cast<int64_t>(predictionB[-4]) * coefficientsB[4];
            const int32_t combined = static_cast<int32_t>(predictionAValue) +
                                     (static_cast<int32_t>(predictionBValue) >> 1);
            currentA = static_cast<INTTYPE>(static_cast<int32_t>(a) + (combined >> 10));
        }

        adaptA[0] = predictionA[0] != 0
                            ? static_cast<INTTYPE>((Asr(predictionA[0], 30) & 2) - 1)
                            : static_cast<INTTYPE>(0);
        adaptA[-1] = predictionA[-1] != 0
                             ? static_cast<INTTYPE>((Asr(predictionA[-1], 30) & 2) - 1)
                             : static_cast<INTTYPE>(0);
        adaptB[0] = predictionB[0] != 0
                            ? static_cast<INTTYPE>((Asr(predictionB[0], 30) & 2) - 1)
                            : static_cast<INTTYPE>(0);
        adaptB[-1] = predictionB[-1] != 0
                             ? static_cast<INTTYPE>((Asr(predictionB[-1], 30) & 2) - 1)
                             : static_cast<INTTYPE>(0);

        const int32_t direction =
                (a < 0 ? 1 : 0) - (a > 0 ? 1 : 0);
        for (int32_t index = 0; index < 4; ++index) {
            coefficientsA[index] = static_cast<INTTYPE>(
                    coefficientsA[index] + adaptA[-index] * direction);
        }
        for (int32_t index = 0; index < 5; ++index) {
            coefficientsB[index] = static_cast<INTTYPE>(
                    coefficientsB[index] + adaptB[-index] * direction);
        }

        const int32_t result = stageA.Decompress(currentA);
        lastValueA = currentA;
        predictionA.IncrementFast();
        predictionB.IncrementFast();
        adaptA.IncrementFast();
        adaptB.IncrementFast();
        ++currentIndex;
        return result;
    }
};

struct RangeState {
    uint32_t k;
    uint32_t sum;
};

}  // namespace

struct ApeDecoderCore::Impl {
    ApeConfig config{};
    bool valid = false;
    int32_t channelCount = 0;
    int32_t bitsPerSample = 0;
    int32_t maxBlockSize = 0;
    int32_t fileVersion = 0;
    int32_t compressionLevel = 0;
    int32_t sampleCount = 0;
    bool interimMode = false;
    bool widePredictor = false;
    int32_t lastX = 0;

    void* predictors[kMaxChannels] = {};
    RangeState states[kMaxChannels] = {};
    int32_t* channelStorage = nullptr;
    int32_t* channels[kMaxChannels] = {};
    uint32_t crcTable[256] = {};
    uint32_t overflowTable[65536] = {};

    const uint8_t* bytes = nullptr;
    int32_t byteLength = 0;
    uint32_t bitIndex = 0;
    bool failed = false;

    uint32_t rangeLow = 0;
    uint32_t rangeWidth = 0;
    uint32_t rangeBuffer = 0;

    void BuildTables() {
        for (uint32_t index = 0; index < 256; ++index) {
            uint32_t crc = index;
            for (int32_t bit = 0; bit < 8; ++bit) {
                crc = (crc & 1u) != 0 ? (crc >> 1) ^ 0xEDB88320u : crc >> 1;
            }
            crcTable[index] = crc;
        }
        uint32_t overflow = 0;
        for (uint32_t value = 0; value < 65536; ++value) {
            if (value >= kRangeTotal2[overflow + 1]) ++overflow;
            overflowTable[value] = overflow;
        }
    }

    bool Initialize(const ApeConfig& input) {
        config = input;
        channelCount = input.channelCount;
        bitsPerSample = input.bitsPerSample;
        maxBlockSize = input.maxBlockSize;
        fileVersion = input.fileVersion;
        compressionLevel = input.compressionLevel;
        if (fileVersion < 3990 || channelCount < 1 || channelCount > kMaxChannels ||
            maxBlockSize <= 0 || maxBlockSize > 73728 * 16) {
            return false;
        }
        if (bitsPerSample != 8 && bitsPerSample != 16 && bitsPerSample != 24 &&
            bitsPerSample != 32) {
            return false;
        }
        if ((input.formatFlags & (1 << 12)) != 0) {
            // 浮点流不在支持范围
            return false;
        }
        if (compressionLevel != 1000 && compressionLevel != 2000 &&
            compressionLevel != 3000 && compressionLevel != 4000 &&
            compressionLevel != 5000) {
            return false;
        }
        BuildTables();
        widePredictor = bitsPerSample == 32;
        channelStorage = static_cast<int32_t*>(std::calloc(
                static_cast<size_t>(channelCount) * static_cast<size_t>(maxBlockSize),
                sizeof(int32_t)));
        if (channelStorage == nullptr) return false;
        for (int32_t channel = 0; channel < channelCount; ++channel) {
            channels[channel] = channelStorage + static_cast<size_t>(channel) * maxBlockSize;
            if (widePredictor) {
                using P = Predictor<int64_t, int32_t>;
                void* storage = std::malloc(sizeof(P));
                if (storage == nullptr) return false;
                auto* predictor = new (storage) P();
                predictors[channel] = predictor;
                if (!predictor->Init(compressionLevel, bitsPerSample, fileVersion)) return false;
            } else {
                using P = Predictor<int32_t, int16_t>;
                void* storage = std::malloc(sizeof(P));
                if (storage == nullptr) return false;
                auto* predictor = new (storage) P();
                predictors[channel] = predictor;
                if (!predictor->Init(compressionLevel, bitsPerSample, fileVersion)) return false;
            }
        }
        return true;
    }

    ~Impl() {
        for (int32_t channel = 0; channel < channelCount; ++channel) {
            if (predictors[channel] == nullptr) continue;
            if (widePredictor) {
                using P = Predictor<int64_t, int32_t>;
                auto* predictor = static_cast<P*>(predictors[channel]);
                predictor->Release();
                predictor->~P();
            } else {
                using P = Predictor<int32_t, int16_t>;
                auto* predictor = static_cast<P*>(predictors[channel]);
                predictor->Release();
                predictor->~P();
            }
            std::free(predictors[channel]);
            predictors[channel] = nullptr;
        }
        std::free(channelStorage);
        channelStorage = nullptr;
    }

    template <typename INTTYPE, typename DATATYPE>
    void ResetPredictors() {
        for (int32_t channel = 0; channel < channelCount; ++channel) {
            static_cast<Predictor<INTTYPE, DATATYPE>*>(predictors[channel])->Flush();
        }
    }

    void FlushStates() {
        for (int32_t channel = 0; channel < channelCount; ++channel) {
            states[channel].k = 10;
            states[channel].sum = 16384;
        }
    }

    uint32_t WordAt(uint32_t index) const {
        const int64_t offset = static_cast<int64_t>(index) * 4;
        if (offset >= byteLength) return 0;
        uint32_t value = 0;
        const int32_t available = static_cast<int32_t>(byteLength - offset);
        const int32_t count = available < 4 ? available : 4;
        for (int32_t byte = 0; byte < count; ++byte) {
            value |= static_cast<uint32_t>(bytes[offset + byte]) << (8 * byte);
        }
        return value;
    }

    bool EnsureBits(int32_t count) {
        if (count <= 0 || count > 32) {
            failed = true;
            return false;
        }
        if (static_cast<int64_t>(bitIndex) + count > static_cast<int64_t>(byteLength) * 8) {
            failed = true;
            return false;
        }
        return true;
    }

    uint32_t ReadBits(int32_t count) {
        if (failed || !EnsureBits(count)) return 0;
        const uint32_t offset = bitIndex & 31u;
        const uint32_t wordIndex = bitIndex >> 5;
        const uint32_t left = 32 - offset;
        uint32_t value;
        if (left >= static_cast<uint32_t>(count)) {
            value = (WordAt(wordIndex) & MaskBits(static_cast<int32_t>(left))) >>
                    (left - static_cast<uint32_t>(count));
        } else {
            const uint32_t rightBits = static_cast<uint32_t>(count) - left;
            const uint32_t leftWord = (WordAt(wordIndex) & MaskBits(static_cast<int32_t>(left)))
                                      << rightBits;
            const uint32_t rightWord = WordAt(wordIndex + 1) >> (32 - rightBits);
            value = leftWord | rightWord;
        }
        bitIndex += static_cast<uint32_t>(count);
        return value;
    }

    uint32_t ReadByte() { return ReadBits(8); }

    bool NormalizeRange() {
        while (rangeWidth <= kBottomValue) {
            rangeBuffer = (rangeBuffer << 8) | ReadByte();
            if (failed) return false;
            rangeLow = (rangeLow << 8) | ((rangeBuffer >> 1) & 0xFFu);
            rangeWidth <<= 8;
            if (rangeWidth == 0) {
                failed = true;
                return false;
            }
        }
        return true;
    }

    uint32_t RangeDecodeFast(int32_t shift) {
        if (!NormalizeRange()) return 0;
        rangeWidth >>= shift;
        if (rangeWidth == 0) {
            failed = true;
            return 0;
        }
        return rangeLow / rangeWidth;
    }

    uint32_t RangeDecodeFastWithUpdate(int32_t shift) {
        if (!NormalizeRange()) return 0;
        rangeWidth >>= shift;
        if (rangeWidth == 0) {
            failed = true;
            return 0;
        }
        const uint32_t value = rangeLow / rangeWidth;
        rangeLow %= rangeWidth;
        return value;
    }

    uint32_t DecodeOverflow(uint32_t& pivot) {
        for (;;) {
            const uint32_t total = RangeDecodeFast(16);
            if (failed || total >= 65536) {
                failed = true;
                return 0;
            }
            uint32_t overflow = overflowTable[total];
            rangeLow -= rangeWidth * kRangeTotal2[overflow];
            rangeWidth *= kRangeWidth2[overflow];
            if (overflow == 63) {
                uint32_t value = RangeDecodeFastWithUpdate(16);
                if (failed) return 0;
                value <<= 16;
                const uint32_t low = RangeDecodeFastWithUpdate(16);
                if (failed) return 0;
                value |= low;
                if (value == 1) {
                    pivot = kOverflowPivot;
                    continue;
                }
                overflow = value;
            }
            return overflow;
        }
    }

    int64_t DecodeValueRange(RangeState& state) {
        uint32_t pivot = state.sum / 32;
        if (pivot == 0) pivot = 1;
        const uint32_t overflow = DecodeOverflow(pivot);
        if (failed) return 0;

        uint32_t base = 0;
        if (pivot >= 65536) {
            uint32_t pivotBits = 0;
            uint32_t temp = pivot;
            while (temp > 0) {
                ++pivotBits;
                temp >>= 1;
            }
            const uint32_t shift = pivotBits >= 16 ? pivotBits - 16 : 0;
            const uint32_t split = 1u << shift;
            const uint32_t pivotA = pivot / split + 1;
            const uint32_t pivotB = split;
            if (!NormalizeRange()) return 0;
            rangeWidth /= pivotA;
            if (rangeWidth == 0) {
                failed = true;
                return 0;
            }
            const uint32_t baseA = rangeLow / rangeWidth;
            rangeLow %= rangeWidth;
            if (!NormalizeRange()) return 0;
            rangeWidth /= pivotB;
            if (rangeWidth == 0) {
                failed = true;
                return 0;
            }
            const uint32_t baseB = rangeLow / rangeWidth;
            rangeLow %= rangeWidth;
            base = baseA * split + baseB;
        } else {
            if (!NormalizeRange()) return 0;
            rangeWidth /= pivot;
            if (rangeWidth == 0) {
                failed = true;
                return 0;
            }
            base = rangeLow / rangeWidth;
            rangeLow %= rangeWidth;
        }

        const int64_t value = static_cast<int64_t>(base) +
                              static_cast<int64_t>(overflow) * static_cast<int64_t>(pivot);
        state.sum += static_cast<uint32_t>((value + 1) / 2) - ((state.sum + 16) >> 5);
        if (state.sum < kSumMinBoundary[state.k]) {
            --state.k;
        } else if (state.k + 1 < 33 && kSumMinBoundary[state.k + 1] != 0 &&
                   state.sum >= kSumMinBoundary[state.k + 1]) {
            ++state.k;
        }
        return (value & 1) != 0 ? (value >> 1) + 1 : -(value >> 1);
    }

    bool FlushBitArray() {
        bitIndex = (bitIndex + 7u) & ~7u;
        ReadByte();  // 对齐填充
        if (failed) return false;
        rangeBuffer = ReadByte();
        if (failed) return false;
        rangeLow = rangeBuffer >> 1;
        rangeWidth = 1u << 7;
        return true;
    }

    bool StoreStereoSample(int64_t first, int64_t second, int32_t sampleIndex, int32_t outA,
                           int32_t outB) {
        const int32_t x = static_cast<int32_t>(first);
        const int32_t y = static_cast<int32_t>(second);
        const int32_t right = static_cast<int32_t>(
                static_cast<uint32_t>(x) - static_cast<uint32_t>(y / 2));
        const int32_t left = static_cast<int32_t>(
                static_cast<uint32_t>(right) + static_cast<uint32_t>(y));
        return StoreChannelSample(right, sampleIndex, outA) &&
               StoreChannelSample(left, sampleIndex, outB);
    }

    bool StoreChannelSample(int32_t value, int32_t sampleIndex, int32_t channel) {
        switch (bitsPerSample) {
            case 16: {
                const int16_t narrow = static_cast<int16_t>(value);
                if (narrow != value) return false;
                channels[channel][sampleIndex] = narrow;
                return true;
            }
            case 24:
                channels[channel][sampleIndex] = SignExtend24(value);
                return true;
            case 8: {
                const int8_t narrow = static_cast<int8_t>(value);
                channels[channel][sampleIndex] = narrow;
                return true;
            }
            default:
                channels[channel][sampleIndex] = value;
                return true;
        }
    }

    bool StoreChecked16(int32_t value, int32_t sampleIndex, int32_t channel) {
        const int16_t narrow = static_cast<int16_t>(value);
        if (narrow != value) return false;
        channels[channel][sampleIndex] = narrow;
        return true;
    }

    bool StoreDirect(int32_t value, int32_t sampleIndex, int32_t channel) {
        switch (bitsPerSample) {
            case 24:
                channels[channel][sampleIndex] = SignExtend24(value);
                return true;
            case 8:
                channels[channel][sampleIndex] = static_cast<int8_t>(value);
                return true;
            default:
                channels[channel][sampleIndex] = value;
                return true;
        }
    }

    bool StorePair(int64_t first, int64_t second, int32_t sampleIndex, int32_t outA,
                   int32_t outB, bool checkRange) {
        const int32_t x = static_cast<int32_t>(first);
        const int32_t y = static_cast<int32_t>(second);
        const int32_t right = static_cast<int32_t>(
                static_cast<uint32_t>(x) - static_cast<uint32_t>(y / 2));
        const int32_t left = static_cast<int32_t>(
                static_cast<uint32_t>(right) + static_cast<uint32_t>(y));
        if (bitsPerSample == 16 && checkRange) {
            return StoreChecked16(right, sampleIndex, outA) &&
                   StoreChecked16(left, sampleIndex, outB);
        }
        return StoreChannelSample(right, sampleIndex, outA) &&
               StoreChannelSample(left, sampleIndex, outB);
    }

    bool Unprepare(const int32_t* values, int32_t sampleIndex) {
        if (channelCount == 1) {
            return StoreDirect(values[0], sampleIndex, 0);
        }
        if (channelCount == 2) {
            return StorePair(values[0], values[1], sampleIndex, 0, 1, true);
        }
        if (bitsPerSample == 32) {
            for (int32_t channel = 0; channel < channelCount; ++channel) {
                channels[channel][sampleIndex] = values[channel];
            }
            return true;
        }
        if (channelCount == 4) {
            return StorePair(values[0], values[1], sampleIndex, 0, 1, true) &&
                   StorePair(values[2], values[3], sampleIndex, 2, 3, true);
        }
        if (channelCount >= 6) {
            if (!StorePair(values[0], values[1], sampleIndex, 0, 1, true)) return false;
            if (bitsPerSample == 16) {
                if (!StoreChecked16(values[2], sampleIndex, 2)) return false;
                if (!StoreChecked16(values[3], sampleIndex, 3)) return false;
            } else {
                if (!StoreDirect(values[2], sampleIndex, 2)) return false;
                if (!StoreDirect(values[3], sampleIndex, 3)) return false;
            }
            if (!StorePair(values[4], values[5], sampleIndex, 4, 5, true)) return false;
            if (channelCount >= 8) {
                if (!StorePair(values[6], values[7], sampleIndex, 6, 7, true)) return false;
                for (int32_t channel = 8; channel < channelCount; ++channel) {
                    if (!StoreDirect(values[channel], sampleIndex, channel)) return false;
                }
            } else {
                for (int32_t channel = 6; channel < channelCount; ++channel) {
                    if (!StoreDirect(values[channel], sampleIndex, channel)) return false;
                }
            }
            return true;
        }
        for (int32_t channel = 0; channel < channelCount; ++channel) {
            if (!StoreDirect(values[channel], sampleIndex, channel)) return false;
        }
        return true;
    }

    uint32_t UpdateCrc(uint32_t crc, uint8_t byte) const {
        return crcTable[(crc ^ byte) & 0xFFu] ^ (crc >> 8);
    }

    uint32_t ComputeFrameCrc(int32_t frameBlocks) const {
        uint32_t crc = 0xFFFFFFFFu;
        for (int32_t sample = 0; sample < frameBlocks; ++sample) {
            for (int32_t channel = 0; channel < channelCount; ++channel) {
                const uint32_t value = static_cast<uint32_t>(channels[channel][sample]);
                switch (bitsPerSample) {
                    case 16:
                        crc = UpdateCrc(crc, static_cast<uint8_t>(value & 0xFFu));
                        crc = UpdateCrc(crc, static_cast<uint8_t>((value >> 8) & 0xFFu));
                        break;
                    case 24:
                        crc = UpdateCrc(crc, static_cast<uint8_t>(value & 0xFFu));
                        crc = UpdateCrc(crc, static_cast<uint8_t>((value >> 8) & 0xFFu));
                        crc = UpdateCrc(crc, static_cast<uint8_t>((value >> 16) & 0xFFu));
                        break;
                    case 32:
                        crc = UpdateCrc(crc, static_cast<uint8_t>(value & 0xFFu));
                        crc = UpdateCrc(crc, static_cast<uint8_t>((value >> 8) & 0xFFu));
                        crc = UpdateCrc(crc, static_cast<uint8_t>((value >> 16) & 0xFFu));
                        crc = UpdateCrc(crc, static_cast<uint8_t>((value >> 24) & 0xFFu));
                        break;
                    default:
                        crc = UpdateCrc(crc, static_cast<uint8_t>(value + 128u));
                        break;
                }
            }
        }
        return (crc ^ 0xFFFFFFFFu) >> 1;
    }

    template <typename INTTYPE, typename DATATYPE>
    int32_t DecodeAttempt(const uint8_t* data, int32_t length, int32_t frameBlocks, int32_t skipBytes) {
        bytes = data;
        byteLength = length;
        bitIndex = static_cast<uint32_t>(skipBytes) * 8u;
        failed = false;
        sampleCount = 0;

        const uint32_t storedRaw = ReadBits(32);
        if (failed) return kStreamTruncated;
        int32_t specialCodes = 0;
        if (fileVersion > 3820) {
            if ((storedRaw & 0x80000000u) != 0) {
                specialCodes = static_cast<int32_t>(ReadBits(32));
                if (failed) return kStreamTruncated;
            }
        }
        const uint32_t storedCrc = storedRaw & 0x7FFFFFFFu;

        ResetPredictors<INTTYPE, DATATYPE>();
        FlushStates();
        lastX = 0;
        if (!FlushBitArray()) return kStreamTruncated;

        const bool interim = interimMode;
        int32_t values[kMaxChannels] = {};
        for (int32_t sample = 0; sample < frameBlocks; ++sample) {
            if (channelCount == 2) {
                if ((specialCodes & 3) == 3) {
                    values[0] = 0;
                    values[1] = 0;
                } else if ((specialCodes & 4) != 0) {
                    auto* predictor = static_cast<Predictor<INTTYPE, DATATYPE>*>(predictors[0]);
                    const int64_t decoded = DecodeValueRange(states[0]);
                    if (failed) return kStreamTruncated;
                    values[0] = predictor->Decompress(decoded, 0, interim);
                    values[1] = 0;
                } else {
                    auto* predictorY = static_cast<Predictor<INTTYPE, DATATYPE>*>(predictors[1]);
                    auto* predictorX = static_cast<Predictor<INTTYPE, DATATYPE>*>(predictors[0]);
                    const int64_t rawY = DecodeValueRange(states[1]);
                    if (failed) return kStreamTruncated;
                    const int64_t rawX = DecodeValueRange(states[0]);
                    if (failed) return kStreamTruncated;
                    const int32_t y = predictorY->Decompress(rawY, lastX, interim);
                    const int32_t x = predictorX->Decompress(rawX, y, interim);
                    lastX = x;
                    values[0] = x;
                    values[1] = y;
                }
            } else if (channelCount == 1) {
                if ((specialCodes & 1) != 0) {
                    values[0] = 0;
                } else {
                    auto* predictor = static_cast<Predictor<INTTYPE, DATATYPE>*>(predictors[0]);
                    const int64_t decoded = DecodeValueRange(states[0]);
                    if (failed) return kStreamTruncated;
                    values[0] = predictor->Decompress(decoded, 0, interim);
                }
            } else {
                for (int32_t channel = 0; channel < channelCount; ++channel) {
                    auto* predictor =
                            static_cast<Predictor<INTTYPE, DATATYPE>*>(predictors[channel]);
                    const int64_t decoded = DecodeValueRange(states[channel]);
                    if (failed) return kStreamTruncated;
                    values[channel] = predictor->Decompress(decoded, 0, interim);
                }
            }
            if (!Unprepare(values, sample)) return kFrameCorrupt;
        }

        const uint32_t computed = ComputeFrameCrc(frameBlocks);
        if (computed != storedCrc) return kFrameCorrupt;
        sampleCount = frameBlocks;
        return frameBlocks;
    }

    int32_t DecodeFrame(const uint8_t* data, int32_t length, int32_t frameBlocks, int32_t skipBytes) {
        if (!valid) return kStateMismatch;
        if (data == nullptr || length <= 0) return kEmptyFrame;
        if (skipBytes < 0 || skipBytes >= 4) return kHeaderOutOfRange;
        if (frameBlocks <= 0 || frameBlocks > maxBlockSize) return kHeaderOutOfRange;
        int32_t result;
        if (widePredictor) {
            result = DecodeAttempt<int64_t, int32_t>(data, length, frameBlocks, skipBytes);
        } else {
            result = DecodeAttempt<int32_t, int16_t>(data, length, frameBlocks, skipBytes);
        }
        if (result < 0 && bitsPerSample == 24 && !interimMode) {
            interimMode = true;
            if (widePredictor) {
                result = DecodeAttempt<int64_t, int32_t>(data, length, frameBlocks, skipBytes);
            } else {
                result = DecodeAttempt<int32_t, int16_t>(data, length, frameBlocks, skipBytes);
            }
        }
        if (result < 0) sampleCount = 0;
        return result;
    }
};

ApeDecoderCore::ApeDecoderCore(const ApeConfig& config) {
    void* storage = std::malloc(sizeof(Impl));
    if (storage == nullptr) {
        impl_ = nullptr;
        return;
    }
    impl_ = new (storage) Impl();
    impl_->valid = impl_->Initialize(config);
}

ApeDecoderCore::~ApeDecoderCore() {
    if (impl_ == nullptr) return;
    impl_->~Impl();
    std::free(impl_);
    impl_ = nullptr;
}

int32_t ApeDecoderCore::decode(const uint8_t* data, int32_t length, int32_t frameBlocks, int32_t skipBytes) {
    if (impl_ == nullptr) return kInvalidHandle;
    return impl_->DecodeFrame(data, length, frameBlocks, skipBytes);
}

bool ApeDecoderCore::isValid() const {
    return impl_ != nullptr && impl_->valid;
}

int32_t ApeDecoderCore::channelCount() const {
    return impl_ == nullptr ? 0 : impl_->channelCount;
}

int32_t ApeDecoderCore::sampleRate() const {
    return impl_ == nullptr ? 0 : impl_->config.sampleRate;
}

int32_t ApeDecoderCore::bitDepth() const {
    return impl_ == nullptr ? 0 : impl_->bitsPerSample;
}

int32_t ApeDecoderCore::sampleCount() const {
    return impl_ == nullptr ? 0 : impl_->sampleCount;
}

const int32_t* const* ApeDecoderCore::channels() const {
    return impl_ == nullptr ? nullptr : impl_->channels;
}

}  // namespace echotide