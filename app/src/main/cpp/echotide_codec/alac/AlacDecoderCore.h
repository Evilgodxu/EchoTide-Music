// ALAC 帧解码：元素解包 → 熵解码 → 预测 → 解相关。
//
// 帧内自带全部参数，帧间不共享状态，故每个实例只覆盖单条解码线程；
// 输出为按源码字宽取补码的 32 位整数样本，PCM 落盘交给 codec_common/PcmWriter。
#ifndef ECHOTIDE_CODEC_ALAC_DECODER_CORE_H_
#define ECHOTIDE_CODEC_ALAC_DECODER_CORE_H_

#include <cstdint>

#include "../codec_common/CodecStatus.h"
#include "../codec_common/MsbBitReader.h"

namespace echotide {

/** magic cookie 里与解码有关的字段，越界校验在 Kotlin 侧已完成 */
struct AlacConfig {
    int32_t frameLength;
    int32_t bitDepth;
    int32_t pb;
    int32_t mb;
    int32_t kb;
    int32_t channelCount;
};

class AlacDecoderCore {
public:
    explicit AlacDecoderCore(const AlacConfig& config);
    ~AlacDecoderCore();

    AlacDecoderCore(const AlacDecoderCore&) = delete;
    AlacDecoderCore& operator=(const AlacDecoderCore&) = delete;

    /** 解一帧；成功返回本帧样本数，失败返回 Status 负值 */
    int32_t decode(const uint8_t* data, int32_t length);

    /**
     * 取本帧输入缓冲，容量至少 length，尾部补零区已就绪。
     * 调用方写满 length 字节后调 decodeInput，免去一次中转拷贝。
     */
    uint8_t* writableInput(int32_t length);
    int32_t decodeInput(int32_t length);

    int32_t channelCount() const { return channelCount_; }
    int32_t frameLength() const { return frameLength_; }
    int32_t bitDepth() const { return bitDepth_; }
    int32_t sampleCount() const { return sampleCount_; }

    /** 解出的逐声道样本，有效长度见 sampleCount */
    const int32_t* const* channels() const { return channels_; }

private:
    int32_t decodeElement(int32_t& channelIndex);
    int32_t decodeSingleChannelElement(int32_t channelIndex);
    int32_t decodeChannelPairElement(int32_t channelIndex);

    struct ChannelParameters {
        int32_t mode;
        int32_t denominatorShift;
        int32_t meanScale;
        int32_t numActive;
    };

    int32_t readChannelParameters(int32_t samples, int32_t* coefficients,
                                  ChannelParameters* parameters);
    int32_t readResiduals(int32_t samples, int32_t channelBits,
                          const ChannelParameters& parameters);
    int32_t skipExtraLowBits(int32_t bytesShifted, int32_t count);
    void readExtraLowBits(int32_t start, int32_t bytesShifted, int32_t count);
    int32_t combineExtraLowBits(int32_t value, int32_t lowBitIndex, int32_t bytesShifted,
                                bool escape) const;
    bool carriesExtraLowBits() const { return bitDepth_ == 24 || bitDepth_ == 32; }
    void readUncompressed(int32_t samples, int32_t channelBits, bool withRight);

    /**
     * 自适应 Golomb 熵解码：一元前缀 + 定长余数，均值逐样本更新。
     * 中间量按 32 位无符号回绕，不能按有符号算。
     */
    static int32_t EntropyDecode(MsbBitReader& reader, int32_t* out, int32_t sampleCount,
                                 int32_t escapeBitWidth, uint32_t initialMean,
                                 uint32_t meanScale, uint32_t meanLimitShift);
    static uint32_t ReadScalar(MsbBitReader& reader, uint32_t multiplier, int32_t remainderBits,
                               int32_t escapeBitWidth);
    static uint32_t ReadZeroRun(MsbBitReader& reader, uint32_t multiplier, int32_t remainderBits);

    /** 由 residual 还原样本写入 out，两者可相同；coefs 仅一阶模式为 null */
    static void RestorePredictor(const int32_t* residual, int32_t* out, int32_t count,
                                 int32_t* coefs, int32_t numActive, int32_t channelBits,
                                 int32_t denominatorShift);

    void ensureCapacity(int32_t bytes);

    const int32_t frameLength_;
    const int32_t bitDepth_;
    const int32_t pb_;
    const int32_t mb_;
    const int32_t kb_;
    const int32_t channelCount_;

    /** 声道指针数组与全部样本缓冲各占一块，避免逐声道多次分配 */
    int32_t** channels_;
    int32_t* channelSamples_;
    int32_t* residual_;
    int32_t* mixedLeft_;
    int32_t* mixedRight_;
    int32_t* extraLowBits_;
    int32_t* leftCoefficients_;
    int32_t* rightCoefficients_;

    uint8_t* input_;
    int32_t inputCapacity_;

    MsbBitReader reader_;
    int32_t sampleCount_;
};

}  // namespace echotide

#endif  // ECHOTIDE_CODEC_ALAC_DECODER_CORE_H_
