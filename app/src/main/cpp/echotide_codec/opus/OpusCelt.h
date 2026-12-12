// CELT 解码核（RFC 6716 4.3）：能量包络 → 比特分配 → PVQ 形状 → 反归一化 → IMDCT。
//
// 与 SILK 层共用同一个 OpusDecoderCore：CELT 只负责 8 kHz 以上（Hybrid）或全带
// （CELT-only）的 MDCT 部分，状态跨帧保留（重叠窗、能量预测、后置滤波）。
// 输出为 48 kHz 交错浮点，范围 [-1, 1]；pre-skip 不在这里裁。
#ifndef ECHOTIDE_CODEC_OPUS_CELT_H_
#define ECHOTIDE_CODEC_OPUS_CELT_H_

#include <cstdint>

#include "OpusMdct.h"
#include "OpusRangeDecoder.h"

namespace echotide {

class OpusCeltDecoder {
public:
    static constexpr int32_t kBandCount = 21;
    static constexpr int32_t kMaxBins = 960;
    static constexpr int32_t kOverlap = 120;
    static constexpr int32_t kDecodeMemSize = 2048 + kOverlap;

    OpusCeltDecoder();

    /** 重置为一条新流的起点；channels 是输出声道数（1 或 2） */
    void reset(int32_t channels);

    /** 带宽决定解码上界：NB=13, MB/WB=17, SWB=19, FB=21 */
    void setEndBand(int32_t end);
    int32_t endBand() const { return end_; }

    /** Hybrid 模式下 CELT 从 band 17 开始，前面留给 SILK */
    void setStartBand(int32_t start) { start_ = start; }
    int32_t startBand() const { return start_; }

    void setStreamChannels(int32_t channels) { streamChannels_ = channels; }

    /**
     * 解一帧。frameSamples 是 48 kHz 下的每声道样本数（120<<LM）。
     * 成功返回样本数，失败返回 Status 负值；pcm 按 streamChannels_ 交错。
     */
    int32_t decode(const uint8_t* data, int32_t length, int32_t frameSamples, float* pcm);

    /**
     * 与 decode 相同，但复用调用方的区间解码器（Hybrid 模式下 SILK 与 CELT 共用一条流）。
     * length 是 CELT 可用的字节数，须不大于解码器当前 storage。
     */
    int32_t decodeWith(OpusRangeDecoder& ec, int32_t length, int32_t frameSamples, float* pcm);

    int32_t channels() const { return channels_; }
    int32_t streamChannels() const { return streamChannels_; }
    /** 上一帧结束时区间解码器的状态，规范要求与参考实现一致 */
    uint32_t finalRange() const { return rng_; }

    /**
     * 丢包隐藏：用已解出的历史外推一帧，时间轴照常推进。
     * 连续丢包超过 40 ms、首帧即丢、不在全带起始或刚做过噪声填充时按噪声外推，
     * 否则按基音周期外推。
     */
    int32_t conceal(int32_t frameSamples, float* pcm);

private:
    struct SplitContext {
        int32_t inv;
        int32_t imid;
        int32_t iside;
        int32_t delta;
        int32_t itheta;
        int32_t qalloc;
    };

    struct BandContext {
        int32_t i;
        int32_t intensity;
        int32_t spread;
        int32_t tfChange;
        int32_t remainingBits;
        uint32_t seed;
        OpusRangeDecoder* ec;
        bool resynth;
        bool disableInv;
    };

    // 解码流程
    int32_t decodeInternal(const uint8_t* data, int32_t length, int32_t frameSamples,
                           OpusRangeDecoder* ec, float* pcm);
    void decodeCoarseEnergy(int32_t start, int32_t end, bool intra, int32_t streamChannels,
                            int32_t lm, OpusRangeDecoder& ec);
    void decodeTf(int32_t start, int32_t end, bool transient, int32_t* tfRes, int32_t lm,
                  OpusRangeDecoder& ec);
    void decodeFineEnergy(int32_t start, int32_t end, const int32_t* fineQuant,
                          int32_t streamChannels, OpusRangeDecoder& ec);
    void decodeEnergyFinalise(int32_t start, int32_t end, const int32_t* fineQuant,
                              const int32_t* finePriority, int32_t bitsLeft,
                              int32_t streamChannels, OpusRangeDecoder& ec);

    // 比特分配
    void initCaps(int32_t* cap, int32_t lm, int32_t channels) const;
    int32_t computeAllocation(int32_t start, int32_t end, const int32_t* offsets,
                              const int32_t* cap, int32_t allocTrim, int32_t* intensity,
                              int32_t* dualStereo, int32_t total, int32_t* balance,
                              int32_t* pulses, int32_t* fineQuant, int32_t* finePriority,
                              int32_t channels, int32_t lm, OpusRangeDecoder& ec);
    int32_t interpBitsToPulses(int32_t start, int32_t end, int32_t skipStart,
                               const int32_t* bits1, const int32_t* bits2,
                               const int32_t* thresh, const int32_t* cap, int32_t total,
                               int32_t* balance, int32_t skipReserve, int32_t* intensity,
                               int32_t intensityReserve, int32_t* dualStereo,
                               int32_t duelReserve, int32_t* bits, int32_t* ebits,
                               int32_t* finePriority, int32_t channels, int32_t lm,
                               OpusRangeDecoder& ec);
    int32_t bitsToPulses(int32_t band, int32_t lm, int32_t bits) const;
    int32_t pulsesToBits(int32_t band, int32_t lm, int32_t pulses) const;

    // 频带形状
    void decodeAllBands(int32_t start, int32_t end, float* x, float* y,
                        uint8_t* collapseMasks, const int32_t* pulses, int32_t shortBlocks,
                        int32_t spread, int32_t dualStereo, int32_t intensity,
                        const int32_t* tfRes, int32_t totalBits, int32_t balance,
                        OpusRangeDecoder& ec, int32_t lm, int32_t codedBands);

    uint32_t decodeBand(BandContext* ctx, float* x, int32_t n, int32_t b, int32_t blocks,
                        float* lowband, int32_t lm, float* lowbandOut, float gain,
                        float* lowbandScratch, uint32_t fill);
    uint32_t decodeBandStereo(BandContext* ctx, float* x, float* y, int32_t n, int32_t b,
                              int32_t blocks, float* lowband, int32_t lm, float* lowbandOut,
                              float* lowbandScratch, uint32_t fill);
    uint32_t decodePartition(BandContext* ctx, float* x, int32_t n, int32_t b, int32_t blocks,
                             float* lowband, int32_t lm, float gain, uint32_t fill);
    uint32_t decodeBandN1(BandContext* ctx, float* x, float* y, float* lowbandOut);
    void computeTheta(BandContext* ctx, SplitContext* out, float* x, float* y, int32_t n,
                      int32_t* b, int32_t blocks, int32_t blocks0, int32_t lm, bool stereo,
                      uint32_t* fill);

    // 频带重建
    void antiCollapse(float* x, const uint8_t* collapseMasks, int32_t lm, int32_t channels,
                      int32_t size, int32_t start, int32_t end, const float* logE,
                      const float* prev1LogE, const float* prev2LogE, const int32_t* pulses,
                      uint32_t seed);
    void denormaliseBands(const float* x, float* freq, const float* bandLogE, int32_t start,
                          int32_t end, int32_t m, bool silence) const;
    void stereoMerge(float* x, float* y, float mid, int32_t n);
    void synthesise(const float* x, float* outSyn[2], const float* oldBandE, int32_t start,
                    int32_t effEnd, int32_t channels, int32_t outputChannels, bool transient,
                    int32_t lm, bool silence);
    void combFilter(float* y, float* x, int32_t t0, int32_t t1, int32_t n, float g0, float g1,
                    int32_t tapset0, int32_t tapset1, const float* window, int32_t overlap);
    void deemphasis(float* in[2], float* pcm, int32_t n, int32_t outputChannels,
                    int32_t streamChannels);
    /** 噪声 PLC 之后、下一帧正常解码前：把上一段的梳状滤波尾巴预滤波并折叠进重叠区 */
    void prefilterAndFold(int32_t n);

    int32_t channels_;
    int32_t streamChannels_;
    int32_t start_;
    int32_t end_;

    float oldBandE_[2 * kBandCount];
    float oldLogE_[2 * kBandCount];
    float oldLogE2_[2 * kBandCount];
    /** 噪声 PLC 的能量地板：正常解码时按每秒 2.4 dB 的上限缓慢回升 */
    float backgroundLogE_[2 * kBandCount];
    float decodeMem_[2][kDecodeMemSize];
    float preemphMem_[2];

    int32_t postfilterPeriod_;
    int32_t postfilterPeriodOld_;
    float postfilterGain_;
    float postfilterGainOld_;
    int32_t postfilterTapset_;
    int32_t postfilterTapsetOld_;

    uint32_t rng_;

    // 丢包隐藏状态：连续丢包累计的样本数、上次基音、上一次外推是否走基音周期
    int32_t plcLossDuration_ = 0;
    int32_t plcPitchIndex_ = 0;
    bool plcPeriodic_ = false;
    /** 噪声 PLC 用过之后要跳过基音外推，直到连续收到两个正常包 */
    bool plcSkipPeriodic_ = false;
    /** 上一段是噪声 PLC 时，下一次正常解码前要先把重叠区折叠好 */
    bool plcPrefilterAndFold_ = false;
    float plcLpc_[2 * 24] = {};

    // 帧内工作区：按 20 ms 最大帧预留，构造时一次分配
    float x_[2 * kMaxBins];
    float freq_[kMaxBins];
    float norm_[2 * 780];
    int32_t tfRes_[kBandCount];
    int32_t pulses_[kBandCount];
    int32_t fineQuant_[kBandCount];
    int32_t finePriority_[kBandCount];
    int32_t cap_[kBandCount];
    int32_t offsets_[kBandCount];
    int32_t bits1_[kBandCount];
    int32_t bits2_[kBandCount];
    int32_t thresh_[kBandCount];
    int32_t trimOffset_[kBandCount];
    uint8_t collapseMasks_[2 * kBandCount];

    OpusMdct mdct_;
};

}  // namespace echotide

#endif  // ECHOTIDE_CODEC_OPUS_CELT_H_

