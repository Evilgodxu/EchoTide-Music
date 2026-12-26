// 解码器统一输出：逐帧交错写出 PCM，字节序跟随本机（小端）。
//
// 只表达字节排布，与平台 AudioFormat 解耦；位深与输出编码可不同：宽转窄截断、窄转宽补齐。
// 所有解码器都把样本交给这里，输出格式增加时只改这一处。
#ifndef ECHOTIDE_CODEC_PCM_WRITER_H_
#define ECHOTIDE_CODEC_PCM_WRITER_H_

#include <cstdint>

namespace echotide {

/** 与 Kotlin 侧 NativeCodec.PcmEncoding 的序数一一对应 */
enum class PcmEncoding : int32_t {
    kFloat = 0,
    kInt16 = 1,
    kInt24 = 2,
    kInt32 = 3,
};

/** 交错写出后一帧的字节数 */
int32_t PcmFrameByteCount(int32_t sampleCount, int32_t channelCount, PcmEncoding encoding);

/**
 * 把逐声道整数样本按帧交错写入 dst；samples 按 bitDepth 位表示。
 * dst 需可写 PcmFrameByteCount 字节，不要求对齐。
 */
void WritePcm(const int32_t* const* samples, int32_t sampleCount, int32_t channelCount,
              int32_t bitDepth, PcmEncoding encoding, uint8_t* dst);

/**
 * 同上，但源是 [-1, 1] 的浮点样本（MP3 之类天然浮点输出的核）。
 * 整数输出先夹到 ±1，再按满量程缩放并四舍五入到对应字长。
 */
void WritePcmFloat(const float* const* samples, int32_t sampleCount, int32_t channelCount,
                   PcmEncoding encoding, uint8_t* dst);

/**
 * 同上，但源是交错存放的浮点样本（Opus 解码核直接产出交错 PCM）。
 * 整数输出先夹到 ±1，再按满量程缩放并四舍五入到对应字长。
 */
void WritePcmFloatInterleaved(const float* samples, int32_t sampleCount, int32_t channelCount,
                              PcmEncoding encoding, uint8_t* dst);

}  // namespace echotide

#endif  // ECHOTIDE_CODEC_PCM_WRITER_H_
