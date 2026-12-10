// SILK 层解码（RFC 6716 4.2）：取参数、重建激励、LTP + LPC 合成、立体声解混。
//
// 位流侧的取值（icdf 序号、脉冲位置与符号）必须与参考实现逐位一致，否则随后的
// CELT 层或下一个包会错位；因此序号与脉冲部分按定点语义实现，合成部分可以用浮点。
#ifndef ECHOTIDE_CODEC_OPUS_SILK_H_
#define ECHOTIDE_CODEC_OPUS_SILK_H_

#include <cstdint>

#include "OpusRangeDecoder.h"

namespace echotide {

constexpr int32_t kSilkMaxLpcOrder = 16;
constexpr int32_t kSilkMaxSubframes = 4;
constexpr int32_t kSilkMaxFramesPerPacket = 3;
constexpr int32_t kSilkMaxFrameLength = 320;
constexpr int32_t kSilkLtpOrder = 5;

enum SilkCondCoding : int32_t {
    kSilkCodeIndependently = 0,
    kSilkCodeIndependentlyNoLtpScaling = 1,
    kSilkCodeConditionally = 2,
};

enum SilkSignalType : int32_t {
    kSilkTypeNoVoiceActivity = 0,
    kSilkTypeUnvoiced = 1,
    kSilkTypeVoiced = 2,
};

/** 一个声道（mid 或 side）的解码状态 */
struct SilkResampler {
    static constexpr int32_t kMaxTaps = 24;

    int32_t fsKhz = 0;
    int32_t factor = 0;
    int32_t taps = kMaxTaps;
    double coefficients[6][kMaxTaps] = {};
    double history[kMaxTaps] = {};
    int32_t historyCount = 0;

    void configure(int32_t fsKhz);
    /** 把 count 个 16 位内部样本重采样到 48 kHz，按 stride 交错写进 out */
    void process(const int16_t* input, int32_t count, float* out, int32_t stride);
};

struct SilkChannelState {
    int32_t fsKhz = 16;
    int32_t lpcOrder = 16;
    int32_t nbSubframes = 4;
    int32_t subframeLength = 80;
    int32_t frameLength = 320;
    int32_t ltpMemLength = 320;
    int32_t nFramesPerPacket = 1;
    int32_t nFramesDecoded = 0;

    bool vadFlags[kSilkMaxFramesPerPacket] = {};
    bool lbrrFlag = false;
    bool lbrrFlags[kSilkMaxFramesPerPacket] = {};

    // 本帧解出的索引
    int32_t signalType = 0;
    int32_t quantOffsetType = 0;
    int32_t gainIndices[kSilkMaxSubframes] = {};
    int32_t nlsfIndices[kSilkMaxLpcOrder + 1] = {};
    int32_t nlsfInterpCoefQ2 = 4;
    int32_t lagIndex = 0;
    int32_t contourIndex = 0;
    int32_t perIndex = 0;
    int32_t ltpIndex[kSilkMaxSubframes] = {};
    int32_t ltpScaleIndex = 0;
    int32_t seed = 0;

    // 跨帧状态
    int32_t ecPrevSignalType = kSilkTypeNoVoiceActivity;
    int32_t ecPrevLagIndex = 0;
    int32_t lastGainIndex = 10;
    int32_t lagPrev = 100;
    bool firstFrameAfterReset = true;
    int32_t prevNlsfQ15[kSilkMaxLpcOrder] = {};

    // 参数（由索引换算，合成用）
    int32_t gainsQ16[kSilkMaxSubframes] = {};
    int32_t lpcQ12[2][kSilkMaxLpcOrder] = {};
    int32_t pitchLags[kSilkMaxSubframes] = {};
    int32_t ltpCoefQ14[kSilkMaxSubframes * kSilkLtpOrder] = {};
    int32_t ltpScaleQ14 = 0;
    int32_t prevGainQ16 = 0;

    // 合成状态
    int16_t outBuf[2 * kSilkMaxFrameLength] = {};
    int32_t lpcHistoryQ14[kSilkMaxLpcOrder] = {};
    SilkResampler resampler;
};

class OpusSilkDecoder {
public:
    OpusSilkDecoder();

    /** 重置全部状态；outputChannels 是最终输出声道数（1 或 2） */
    void reset(int32_t outputChannels);

    /**
     * 解一个 Opus 帧里的整个 SILK 层。
     * frameSamples48k：480/960/1920/2880（10/20/40/60 ms）；
     * stereo：TOC 的 s 位；bandwidth：0=NB,1=MB,2=WB,3=SWB,4=FB。
     * 成功返回 48 kHz 下的每声道样本数，失败返回负状态码。
     */
    int32_t decodeFrame(OpusRangeDecoder& ec, int32_t frameSamples48k, bool stereo,
                        int32_t bandwidth, float* pcm);

    /**
     * 丢包隐藏：有上一包留下的 LBRR（FEC）帧时按它重建，否则按 LPC 外推。
     * 时间轴照常推进，返回 48 kHz 下的每声道样本数。
     */
    int32_t conceal(int32_t frameSamples48k, bool stereo, float* pcm);

private:
    void setChannelFs(SilkChannelState& channel, int32_t fsKhz, bool fullReset);
    void decodeIndices(SilkChannelState& channel, OpusRangeDecoder& ec, int32_t frameIndex,
                       bool decodeLbrr, int32_t condCoding);
    void decodePulses(OpusRangeDecoder& ec, int16_t* pulses, int32_t signalType,
                      int32_t quantOffsetType, int32_t frameLength);
    void decodeParameters(SilkChannelState& channel, int32_t condCoding);
    /** 激励 → LTP → LPC，输出本帧 16 位样本，并推进 LTP/LPC/outBuf 状态 */
    void decodeCore(SilkChannelState& channel, const int16_t* pulses, int16_t* out);
    /** mid/side → left/right，带 2 样本状态与 5 ms 预测插值 */
    void stereoMsToLr(int16_t* left, int16_t* right, const int32_t* predQ13, int32_t fsKhz,
                      int32_t frameLength);
    void decodeStereoPred(OpusRangeDecoder& ec, int32_t* predQ13);
    int32_t decodeMidOnly(OpusRangeDecoder& ec);

    SilkChannelState channels_[2];
    int32_t outputChannels_;
    int32_t stereoPredQ13_[2] = {};
    int16_t stereoMid_[2] = {};
    int16_t stereoSide_[2] = {};
    bool previousMidOnly_ = false;
    int32_t previousInternalChannels_ = 0;
    // 丢包隐藏：上一包解析到的 LBRR（FEC）帧是否可用，以及连续丢包的帧数
    int32_t lossCount_ = 0;
};

}  // namespace echotide

#endif  // ECHOTIDE_CODEC_OPUS_SILK_H_
