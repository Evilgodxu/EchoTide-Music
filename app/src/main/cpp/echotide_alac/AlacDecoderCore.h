// ALAC 帧解码核：元素解包 → 熵解码 → 预测 → 解相关。
//
// 帧内自带全部参数，帧间不共享状态，故每个实例只覆盖单条解码线程；
// 输出为按源码字宽取补码的 32 位整数样本，PCM 落盘编码仍由 Kotlin 侧完成。
#ifndef ECHOTIDE_ALAC_DECODER_CORE_H_
#define ECHOTIDE_ALAC_DECODER_CORE_H_

#include <cstdint>

namespace echoalac {

/** magic cookie 里与解码有关的字段，越界校验在 Kotlin 侧已完成 */
struct Config {
    int32_t frameLength;
    int32_t bitDepth;
    int32_t pb;
    int32_t mb;
    int32_t kb;
    int32_t channelCount;
};

/** decode 的负返回值；与 Kotlin 实现的拒绝条件一一对应 */
enum Status : int32_t {
    kOk = 0,
    kEmptyFrame = -1,
    kStreamTruncated = -2,
    kUnsupportedElement = -3,
    kIllegalShiftBytes = -4,
    kSampleCountOutOfRange = -5,
    kChannelBitsOutOfRange = -6,
    kPredictorOrderTooLarge = -7,
    kZeroDenominatorShift = -8,
    kZeroRunOverflow = -9,
};

class DecoderCore {
public:
    explicit DecoderCore(const Config& config);
    ~DecoderCore();

    DecoderCore(const DecoderCore&) = delete;
    DecoderCore& operator=(const DecoderCore&) = delete;

    /**
     * 解一帧；length 为本帧字节数。
     * 成功返回本帧样本数（等于 sampleCount），失败返回 Status 负值。
     */
    int32_t decode(const uint8_t* data, int32_t length);

    /**
     * 取本帧的输入缓冲，容量至少 length，尾部补零区已就绪。
     * 调用方写满 length 字节后调 decodeInput，免去一次中转拷贝。
     */
    uint8_t* writableInput(int32_t length);
    int32_t decodeInput(int32_t length);

    int32_t channelCount() const { return channelCount_; }
    int32_t frameLength() const { return frameLength_; }

    /** 解出的单声道样本，有效长度是本帧 decode 的返回值 */
    const int32_t* channel(int32_t index) const { return channels_[index]; }

private:
    /**
     * 位流读取器，MSB 在前。
     * 一次读不超过 32 位：4 字节窗口足够覆盖取位，尾部的零填充承担越界读。
     */
    struct BitReader {
        const uint8_t* data;
        int32_t sizeBits;
        int32_t pos;

        uint32_t peek(int32_t count) const;
        uint32_t read(int32_t count);
        void skip(int32_t count) { pos += count; }
    };

    int32_t decodeElement(BitReader& reader, int32_t& channelIndex);
    int32_t decodeSingleChannelElement(BitReader& reader, int32_t channelIndex);
    int32_t decodeChannelPairElement(BitReader& reader, int32_t channelIndex);

    /**
     * 自适应 Golomb 熵解码：一元前缀 + 定长余数，均值逐样本更新。
     * 中间量按 32 位无符号回绕，不能按有符号算。
     */
    static int32_t EntropyDecode(BitReader& reader, int32_t* out, int32_t sampleCount,
                                 int32_t escapeBitWidth, uint32_t initialMean,
                                 uint32_t meanScale, uint32_t meanLimitShift);
    static uint32_t ReadScalar(BitReader& reader, uint32_t multiplier, int32_t remainderBits,
                               int32_t escapeBitWidth);
    static uint32_t ReadZeroRun(BitReader& reader, uint32_t multiplier, int32_t remainderBits);
    static int32_t LeadingOnes(const BitReader& reader);

    /**
     * 由 residual 还原样本写入 out，两者可相同。
     * coefs 仅一阶模式为 null。
     */
    static void RestorePredictor(const int32_t* residual, int32_t* out, int32_t count,
                                 int32_t* coefs, int32_t numActive, int32_t channelBits,
                                 int32_t denominatorShift);

    struct ChannelParameters {
        int32_t mode;
        int32_t denominatorShift;
        int32_t meanScale;
        int32_t numActive;
    };

    int32_t readChannelParameters(BitReader& reader, int32_t samples, int32_t* coefficients,
                                  ChannelParameters* parameters);
    int32_t readResiduals(BitReader& reader, int32_t samples, int32_t channelBits,
                          const ChannelParameters& parameters);
    int32_t skipExtraLowBits(BitReader& reader, int32_t bytesShifted, int32_t count);
    void readExtraLowBits(BitReader& reader, int32_t start, int32_t bytesShifted, int32_t count);
    int32_t combineExtraLowBits(int32_t value, int32_t lowBitIndex, int32_t bytesShifted,
                                bool escape) const;
    bool carriesExtraLowBits() const { return bitDepth_ == 24 || bitDepth_ == 32; }
    void readUncompressed(BitReader& reader, int32_t samples, int32_t channelBits,
                          bool withRight);

    /** 输入帧按 length 拷入带尾部零填充的缓冲，位流越界读到的即是 0 */
    void ensureCapacity(int32_t bytes);

    const int32_t frameLength_;
    const int32_t bitDepth_;
    const int32_t pb_;
    const int32_t mb_;
    const int32_t kb_;
    const int32_t channelCount_;

    int32_t** channels_;
    int32_t* residual_;
    int32_t* mixedLeft_;
    int32_t* mixedRight_;
    int32_t* extraLowBits_;
    int32_t* leftCoefficients_;
    int32_t* rightCoefficients_;

    uint8_t* input_;
    int32_t inputCapacity_;

    int32_t sampleCount_;
};

}  // namespace echoalac

#endif  // ECHOTIDE_ALAC_DECODER_CORE_H_
