// Opus 包结构解析（RFC 6716 第 3 节）：TOC、帧长编码、帧打包与合法性检查。
//
// 这一层只拆包，不解码；一帧之内的区间码与原始位由解码核自己按需读取。
// 多帧同包时各帧共用解码器状态（CELT 的重叠窗、SILK 的 LPC 历史都不按帧重置）。
#ifndef ECHOTIDE_CODEC_OPUS_PACKET_H_
#define ECHOTIDE_CODEC_OPUS_PACKET_H_

#include <cstdint>

namespace echotide {

enum class OpusMode : int32_t {
    kSilkOnly = 0,
    kHybrid = 1,
    kCeltOnly = 2,
};

/** 包内最多 48 帧：2.5 ms 帧、120 ms 上限 */
constexpr int32_t kOpusMaxFramesPerPacket = 48;

struct OpusPacket {
    OpusMode mode;
    int32_t bandwidth;      // 0: NB, 1: MB, 2: WB, 3: SWB, 4: FB
    int32_t frameSamples;   // 每帧在 48 kHz 下的样本数
    int32_t stereo;         // TOC 的 s 位
    int32_t frameCount;
    int32_t frameLength[kOpusMaxFramesPerPacket];
    /** 各帧在包内的起始偏移（不含 TOC 与长度字段） */
    int32_t frameOffset[kOpusMaxFramesPerPacket];
};

/**
 * 解析一个 Opus 包。成功返回帧数，失败返回 Status 负值。
 * 调用方保证 data 覆盖整个包；函数不会越界读。
 */
int32_t ParseOpusPacket(const uint8_t* data, int32_t length, OpusPacket* packet);

/**
 * 读 Ogg Opus 的标识头（OpusHead）。成功返回 0，并把字段写进输出。
 * 只接受映射族 0/1（单流、1–2 声道）；多流映射交给调用方回退系统解码。
 */
struct OpusHead {
    int32_t version;
    int32_t channelCount;
    int32_t preSkip;
    int32_t inputSampleRate;
    int32_t outputGain;   // Q7.8 dB
    int32_t mappingFamily;
    int32_t streamCount;
    int32_t coupledCount;
    uint8_t channelMapping[8];
};

int32_t ParseOpusHead(const uint8_t* data, int32_t length, OpusHead* head);

}  // namespace echotide

#endif  // ECHOTIDE_CODEC_OPUS_PACKET_H_
