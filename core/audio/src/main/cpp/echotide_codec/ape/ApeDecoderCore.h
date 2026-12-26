// APE（Monkey's Audio 3.99+）帧解码：范围编码熵解码 → 自适应预测 → NN 滤波 → 立体声/声道还原。
//
// 与其它解码核分工一致：只出整数样本，PCM 落盘交给 codec_common/PcmWriter。
// 帧间无状态（文件头字段由调用方传入），实例由单个解码线程独占。
#ifndef ECHOTIDE_CODEC_APE_DECODER_CORE_H_
#define ECHOTIDE_CODEC_APE_DECODER_CORE_H_

#include <cstdint>

#include "../codec_common/CodecStatus.h"

namespace echotide {

/** APE 描述符/头里与解码有关的字段 */
struct ApeConfig {
    int32_t fileVersion;
    int32_t programVersion;
    int32_t compressionLevel;
    int32_t formatFlags;
    int32_t sampleRate;
    int32_t channelCount;
    int32_t bitsPerSample;
    /** 普通帧样本数（blocksPerFrame），用于预置缓冲 */
    int32_t maxBlockSize;
};

class ApeDecoderCore {
public:
    explicit ApeDecoderCore(const ApeConfig& config);
    ~ApeDecoderCore();

    ApeDecoderCore(const ApeDecoderCore&) = delete;
    ApeDecoderCore& operator=(const ApeDecoderCore&) = delete;

    /**
     * 解一帧；成功返回本帧每声道样本数，失败返回 Status 负值。
     * data 为按 4 字节字重排后的帧数据：从 seek 前的 skipBytes 字节起（含末尾预读余量），
     * frameBlocks 为该帧实际样本数；skipBytes 与官方 nSeekRemainder 一致（0..3）。
     */
    int32_t decode(const uint8_t* data, int32_t length, int32_t frameBlocks, int32_t skipBytes = 0);

    bool isValid() const;
    int32_t channelCount() const;
    int32_t sampleRate() const;
    int32_t bitDepth() const;
    int32_t sampleCount() const;
    const int32_t* const* channels() const;

private:
    struct Impl;
    Impl* impl_;
};

}  // namespace echotide

#endif  // ECHOTIDE_CODEC_APE_DECODER_CORE_H_