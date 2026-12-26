// FLAC 帧解码：帧头 → 子帧（CONSTANT/VERBATIM/FIXED/LPC）→ 残差 → 立体声解相关。
//
// 与 ALAC 核的分工相同：只出整数样本，PCM 落盘交给 codec_common/PcmWriter。
// 帧间无状态（STREAMINFO 由调用方传入），实例由单个解码线程独占。
#ifndef ECHOTIDE_CODEC_FLAC_DECODER_CORE_H_
#define ECHOTIDE_CODEC_FLAC_DECODER_CORE_H_

#include <cstdint>

#include "../codec_common/CodecStatus.h"
#include "../codec_common/MsbBitReader.h"

namespace echotide {

/** STREAMINFO 里与解码有关的字段 */
struct FlacConfig {
    int32_t sampleRate;
    int32_t channelCount;
    int32_t bitsPerSample;
    /** 单帧最大样本数，用于预置缓冲 */
    int32_t maxBlockSize;
};

class FlacDecoderCore {
public:
    explicit FlacDecoderCore(const FlacConfig& config);
    ~FlacDecoderCore();

    FlacDecoderCore(const FlacDecoderCore&) = delete;
    FlacDecoderCore& operator=(const FlacDecoderCore&) = delete;

    /**
     * 解一帧；成功返回本帧每声道样本数，失败返回 Status 负值。
     * data 只需含本帧，长度可以多给（末尾属于后续帧也无妨）。
     */
    int32_t decode(const uint8_t* data, int32_t length);

    /**
     * 容错解码：从 from 起解一帧，失败就逐字节找下一个帧头重试，跳过中间损坏字节。
     * 找到即按该帧解码，返回样本数；整段都找不到可解帧时返回 kFrameSyncLost。
     */
    int32_t decodeResynced(const uint8_t* data, int32_t length, int32_t from);

    /** 上一次 decodeResynced 为对齐帧头跳过的字节数 */
    int32_t skippedBytes() const { return skippedBytes_; }

    /**
     * 把通道缓冲清零，作为坏帧的等长静音；块长未知（首帧即坏）返回 kStateMismatch。
     * 之后照常调用写出接口即可。
     */
    int32_t prepareSilence();

    /** 上一帧实际消耗的字节数，用于在流里逐帧前进 */
    int32_t consumedBytes() const { return consumed_; }

    int32_t channelCount() const { return channelCount_; }
    int32_t sampleRate() const { return sampleRate_; }
    int32_t bitDepth() const { return frameBits_; }
    int32_t sampleCount() const { return blockSize_; }

    const int32_t* const* channels() const { return channels_; }

private:
    int32_t readFrameHeader(const uint8_t* data);
    /** 从 from 起找下一个帧头完整且 CRC-8 通过的帧；找不到返回 -1 */
    int32_t findNextFrame(const uint8_t* data, int32_t length, int32_t from);
    int32_t readCodedNumber(bool variableBlockSize);
    int32_t resolveBlockSize(int32_t code);
    int32_t resolveSampleRate(int32_t code);

    int32_t readSubframes(int32_t assignment);
    int32_t readSubframe(int32_t channel, int32_t channelBits);
    int32_t readResidual(int32_t* out, int32_t count, int32_t order);
    /** 33 位侧声道的定长有符号读法，一次可跨 32 位边界 */
    int64_t readWideSigned(int32_t bits);
    void restoreFixed(int32_t* samples, int32_t count, int32_t order);
    void restoreLpc(int32_t* samples, int32_t count, const int32_t* coefficients,
                    int32_t order, int32_t shift);
    /** 33 位侧声道：残差是 int32，样本是 int64，累加过程不截断 */
    void restoreFixedWide(const int32_t* residual, int64_t* samples, int32_t count,
                          int32_t order);
    void restoreLpcWide(const int32_t* residual, int64_t* samples, int32_t count,
                        const int32_t* coefficients, int32_t order, int32_t shift);
    /** 解出的样本必须落在帧头声明的位深内，越界整帧拒收 */
    int32_t validateSamples() const;

    void ensureCapacity(int32_t blockSize);

    const int32_t sampleRate_;
    const int32_t channelCount_;
    const int32_t bitsPerSample_;
    int32_t maxBlockSize_;

    int32_t** channels_;
    int32_t* channelSamples_;
    int32_t* residual_;
    int32_t* coefficients_;
    /** 32 位流的侧声道要多一位，只能放 int64；每帧至多一个侧声道 */
    int64_t* side_;
    /** 帧尾 CRC-16 的 8 张表，构造时生成；放可写内存比只读常量更省包体 */
    uint16_t crcTables_[8 * 256];

    MsbBitReader reader_;
    int32_t blockSize_;
    int32_t frameBits_;
    int32_t assignment_;
    int32_t consumed_;
    int32_t skippedBytes_;
    bool sideInUse_;
};

}  // namespace echotide

#endif  // ECHOTIDE_CODEC_FLAC_DECODER_CORE_H_
