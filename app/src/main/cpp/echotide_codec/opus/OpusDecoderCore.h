// Opus 解码总入口：按 TOC 分派 SILK / CELT / Hybrid，处理模式过渡的冗余帧。
//
// 每个 Opus 帧自带一条区间码流；Hybrid 下 SILK 与 CELT 共用同一条，
// 过渡包尾部的 5 ms 冗余帧用独立的区间解码器，最终区间按参考实现做异或。
// 帧长不足 2 字节的 DTX 帧与外部丢包走同一条丢包隐藏通路。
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
    /** 48 kHz 下 2.5 / 5 / 10 / 20 ms 的样本数 */
    static constexpr int32_t kSamples2_5Ms = 120;
    static constexpr int32_t kSamples5Ms = 240;
    static constexpr int32_t kSamples10Ms = 480;
    static constexpr int32_t kSamples20Ms = 960;

    OpusDecoderCore();

    /** 重置为一条新流；channels 是输出声道数（1 或 2） */
    void reset(int32_t channels);

    /**
     * 解一个 Opus 包，写入交错浮点 PCM（范围 [-1,1]）。
     * 返回 48 kHz 下的每声道样本数，失败返回 Status 负值。
     */
    int32_t decodePacket(const uint8_t* data, int32_t length, float* pcm);

    /**
     * 丢包隐藏：按 concealSamples（默认与上一包等长）外推，时间轴照常推进。
     * 长度须为 2.5 ms 的整数倍，与 libopus 的 opus_decode(NULL) 一致。
     */
    int32_t concealPacket(float* pcm);
    /** 设置丢包时要补的样本数，0 表示按上一包长度补 */
    void setConcealSamples(int32_t samples) { concealSamples_ = samples > 0 ? samples : 0; }
    /** 是否已经收到过至少一个正常包（丢包外推依赖它判断有无历史） */
    bool hasStreamHistory() const { return previousMode_ >= 0; }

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

    /**
     * 与 opus_decode_frame 的丢包分支对齐：按上一模式外推一段，长度超过 20 ms 时
     * 按 20 ms 切片，不足 20 ms 时向 10 / 5 ms 取整。会更新模式与最终区间状态。
     */
    int32_t concealFrame(int32_t frameSamples, float* pcm);
    /** 是否需要做 5 ms 的模式过渡淡化，以及过渡段按哪种模式外推 */
    bool needsTransition(const OpusPacket& packet) const;
    /** 用过渡段的前 5 ms 与主输出交叉淡化 */
    void applyTransition(float* pcm, int32_t frameSamples);
    /** w^2 交叉淡化：开头淡出 in1、同时淡入 in2，写回 out */
    void smoothFade(const float* in1, const float* in2, float* out, int32_t overlap);

    int32_t channels_;
    OpusCeltDecoder celt_;
    OpusSilkDecoder silk_;
    int32_t previousMode_ = -1;
    bool previousRedundancy_ = false;
    uint32_t finalRange_ = 0;
    // 上一包的帧型，丢包时按同样的长度与声道数外推
    int32_t previousFrameSamples_ = 960;
    int32_t concealSamples_ = 0;
    bool previousStereo_ = false;

    float silkPcm_[2 * kMaxFrameSamples];
    float celtPcm_[2 * kMaxFrameSamples];
    float redundantPcm_[2 * kSamples5Ms];
    float transitionPcm_[2 * kSamples5Ms];
};

}  // namespace echotide

#endif  // ECHOTIDE_CODEC_OPUS_DECODER_H_
