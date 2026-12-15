// AAC 解码核：包住 vendored 的 FDK AAC 解码器（aac/fdk/），对外只露与本库其它解码核一致的形状。
//
// FDK 是定点实现，对外的 PCM 类型写死为 16 位（machine_type.h 的 INT_PCM），所以本核的
// 输出位深固定 16；写 24/32 位或浮点由 PcmWriter 统一左移补齐，不在核内再插一层量化。
#ifndef ECHOTIDE_CODEC_AAC_DECODER_CORE_H_
#define ECHOTIDE_CODEC_AAC_DECODER_CORE_H_

#include <cstdint>

#include "aacdecoder_lib.h"

namespace echotide {

struct AacConfig {
    /** AudioSpecificConfig（容器 csd-0）。media3 对 .aac 也会合成一份，帧头不会传到这里 */
    const uint8_t* csd = nullptr;
    int32_t csdSize = 0;
    /** 期望输出声道数，0 表示按码流原样输出；只做单声道分析时填 1，降混交给核 */
    int32_t outputChannels = 0;
    /**
     * 裸 .aac（ADTS）走容器时 MediaExtractor 交出的样本仍带 7/9 字节帧头，
     * 且不保证给出 csd；这一档由核自己从帧头同步并取码流参数。
     */
    bool adts = false;
};

/**
 * 一帧 1024/960 个核心样本，SBR 后翻倍；USAC 与 LD 的帧长都在 2048 以内。
 * 缓冲按最大声道数一次开够，实例各自持有，不共享。
 */
class AacDecoderCore {
public:
    static constexpr int32_t kMaxChannels = 8;
    static constexpr int32_t kMaxFrameSamples = 2048;

    explicit AacDecoderCore(const AacConfig& config);
    ~AacDecoderCore();

    AacDecoderCore(const AacDecoderCore&) = delete;
    AacDecoderCore& operator=(const AacDecoderCore&) = delete;

    /** 句柄是否建成功；csd 不被支持时返回 false */
    bool isOpen() const { return handle_ != nullptr; }

    /** 是否按 ADTS 传输打开：容器交出的样本带帧头，码流参数由核自己取 */
    bool isAdts() const { return adts_; }

    /** 解一个访问单元；返回本帧每声道样本数，为负即失败码 */
    int32_t decode(const uint8_t* data, int32_t length);

    /** 流不连续：丢掉重叠窗与预测状态，下次从新流的帧头开始 */
    void reset();

    int32_t sampleCount() const { return sampleCount_; }
    int32_t channelCount() const { return channelCount_; }
    int32_t sampleRate() const { return sampleRate_; }

    /** 逐声道指针，供 PcmWriter 使用；位深固定 16 */
    const int32_t* const* channels() const { return channelPointers_; }

private:
    HANDLE_AACDECODER handle_ = nullptr;
    bool adts_ = false;
    int32_t channelCount_ = 0;
    int32_t sampleRate_ = 0;
    int32_t sampleCount_ = 0;
    INT_PCM* pcm_ = nullptr;
    int32_t* planar_ = nullptr;
    const int32_t* channelPointers_[kMaxChannels] = {};
};

}  // namespace echotide

#endif  // ECHOTIDE_CODEC_AAC_DECODER_CORE_H_