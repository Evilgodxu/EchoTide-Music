// Opus 解码总入口：按 TOC 分派 SILK / CELT / Hybrid，处理模式过渡的冗余帧。
//
// 每个 Opus 帧自带一条区间码流；Hybrid 下 SILK 与 CELT 共用同一条，
// 过渡包尾部的 5 ms 冗余帧用独立的区间解码器，最终区间按参考实现做异或。
#ifndef ECHOTIDE_CODEC_OPUS_DECODER_H_
#define ECHOTIDE_CODEC_OPUS_DECODER_H_

#include <cstdint>

#include "OpusCelt.h"
#include "OpusPacket.h"
#include "OpusRangeDecoder.h"
#include "OpusSilk.h"

namespace echotide {

class OpusDecoderCore {
public:
    static constexpr int32_t kMaxFrameSamples = 5760;  // 120 ms @ 48 kHz

    OpusDecoderCore();

    /** 重置为一条新流；channels 是输出声道数（1 或 2） */
    void reset(int32_t channels);

    /**
     * 解一个 Opus 包，写入交错浮点 PCM（范围 [-1,1]）。
     * 返回 48 kHz 下的每声道样本数，失败返回 Status 负值。
     */
    int32_t decodePacket(const uint8_t* data, int32_t length, float* pcm);

    uint32_t finalRange() const { return finalRange_; }
    int32_t channels() const { return channels_; }

private:
    struct RedundancyInfo {
        bool present = false;
        bool celtToSilk = false;
        int32_t bytes = 0;
    };

    int32_t decodeFrame(const OpusPacket& packet, const uint8_t* data, int32_t length,
                        float* pcm);
    int32_t decodeSilkFamily(const OpusPacket& packet, const uint8_t* data, int32_t length,
                             float* pcm);
    int32_t decodeCeltOnly(const OpusPacket& packet, const uint8_t* data, int32_t length,
                           float* pcm);
    RedundancyInfo parseRedundancy(OpusRangeDecoder& ec, int32_t frameLength, bool hybrid,
                                   int32_t* reducedLength);

    int32_t channels_;
    OpusCeltDecoder celt_;
    OpusSilkDecoder silk_;
    int32_t previousMode_ = -1;
    bool previousRedundancy_ = false;
    uint32_t finalRange_ = 0;

    float silkPcm_[2 * kMaxFrameSamples];
    float celtPcm_[2 * kMaxFrameSamples];
    float redundantPcm_[2 * 240];
};

}  // namespace echotide

#endif  // ECHOTIDE_CODEC_OPUS_DECODER_H_
