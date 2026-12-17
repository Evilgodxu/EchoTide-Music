// 线性 PCM 与 AIFF-C 压缩码流（G.711 µ-law/A-law、Apple IMA4）解码核。
//
// 线性 PCM 按左对齐 32 位整型中转，语义与原 Kotlin 侧 PcmConversion 逐位一致：
// 字节序转换、位深扩缩与浮点量化都在这里做，调用方只拿最终目标编码的字节。
// AIFC 压缩码流解成 16 位 PCM 后按同一规则写出；IMA4 支持一次喂入多个 64 帧块。
#ifndef ECHOTIDE_CODEC_PCM_DECODER_CORE_H_
#define ECHOTIDE_CODEC_PCM_DECODER_CORE_H_

#include <cstdint>

#include "../codec_common/PcmWriter.h"

namespace echotide {

/** 源样本格式；数值与 Kotlin 侧 PcmNativeDecoder 的映射一致 */
enum class PcmSourceFormat : int32_t {
    kPcm8 = 0,
    kPcm8Signed = 1,
    kPcm16 = 2,
    kPcm16Big = 3,
    kPcm24 = 4,
    kPcm24Big = 5,
    kPcm32 = 6,
    kPcm32Big = 7,
    kPcmFloat = 8,
    kPcmFloatBig = 9,
    kPcmDouble = 10,
    kPcmDoubleBig = 11,
    kUlaw = 12,
    kAlaw = 13,
    kIma4 = 14,
};

class PcmDecoderCore {
public:
    /** sourceFormat 越界或声道数非法时返回 nullptr */
    static PcmDecoderCore* create(int32_t sourceFormat, int32_t channelCount);

    ~PcmDecoderCore();
    PcmDecoderCore(const PcmDecoderCore&) = delete;
    PcmDecoderCore& operator=(const PcmDecoderCore&) = delete;

    int32_t channelCount() const { return channelCount_; }

    bool isLinear() const { return linear_; }

    /** 线性 PCM：按整帧截齐后可直接喂给核的字节数 */
    int32_t usableInputBytes(int32_t length) const;

    /** 线性 PCM：帧输入缓冲，容量至少 bytes；分配失败返回 nullptr */
    uint8_t* writableInput(int32_t bytes);

    /** 线性 PCM：消费 writableInput 里刚填好的字节，返回解出的帧数 */
    int32_t decodeInput(int32_t bytes);

    /**
     * 压缩码流（G.711/IMA4）：直接从 data 解码，返回解出的帧数；
     * 负值为 CodecStatus 的错误码。
     */
    int32_t decodeCompressed(const uint8_t* data, int32_t length);

    /** 清空当前帧样本数，返回 0 */
    int32_t clear();

    int32_t sampleCount() const { return sampleCount_; }

    /** 把当前帧写成 Interleaved PCM；dst 容量由调用方按帧字节数校验 */
    void writePcm(PcmEncoding encoding, uint8_t* dst) const;

private:
    PcmDecoderCore(int32_t sourceFormat, int32_t channelCount);
    bool ensureInput(int32_t bytes);
    bool ensureShorts(int32_t samples);
    int16_t expandNibble(int32_t channel, int32_t nibble);

    int32_t sourceFormat_;
    int32_t channelCount_;
    int32_t sourceBytes_;
    int32_t frameBytes_;
    bool linear_;

    uint8_t* input_ = nullptr;
    int32_t inputCapacity_ = 0;
    int16_t* samples_ = nullptr;
    int32_t samplesCapacity_ = 0;
    int32_t sampleCount_ = 0;

    // IMA4 逐声道状态，随包延续
    int32_t* imaPredictor_ = nullptr;
    int32_t* imaStepIndex_ = nullptr;
};

}  // namespace echotide

#endif  // ECHOTIDE_CODEC_PCM_DECODER_CORE_H_