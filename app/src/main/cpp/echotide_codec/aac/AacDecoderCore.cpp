#include "AacDecoderCore.h"

#include <cstdlib>
#include <cstring>

#include "../codec_common/CodecStatus.h"

namespace echotide {

namespace {

/** FDK 的错误码折成本库的统一状态码；解码成功返回 kOk */
int32_t MapDecoderError(AAC_DECODER_ERROR error) {
    switch (error) {
        case AAC_DEC_OK:
            return kOk;
        case AAC_DEC_NOT_ENOUGH_BITS:
            return kStreamTruncated;
        case AAC_DEC_TRANSPORT_SYNC_ERROR:
            return kFrameSyncLost;
        case AAC_DEC_OUTPUT_BUFFER_TOO_SMALL:
            return kOutputTooSmall;
        case AAC_DEC_INVALID_HANDLE:
            return kInvalidHandle;
        case AAC_DEC_UNSUPPORTED_FORMAT:
        case AAC_DEC_UNSUPPORTED_AOT:
        case AAC_DEC_UNSUPPORTED_ER_FORMAT:
        case AAC_DEC_UNSUPPORTED_EXTENSION_PAYLOAD:
            return kUnsupportedElement;
        default:
            return kFrameCorrupt;
    }
}

}  // namespace

namespace {

/**
 * 裸访问单元通路里的 ADTS 帧头长度；不是带头的 ADTS 帧返回 0。
 *
 * media3 会把帧头剥掉再交给解码器，但容器（MediaExtractor）交给分析链路的样本
 * 是带头的完整帧，且文件前面可能还挂着 ID3v2 标签，按文件头判定容易漏。
 * 这里退一步自保：同步字成立且帧头里的帧长与本次缓冲长度吻合，就剥掉再按裸访问单元解。
 */
int32_t AdtsHeaderSize(const uint8_t* data, int32_t length) {
    if (data == nullptr || length < 7) return 0;
    if (data[0] != 0xFF || (data[1] & 0xF6) != 0xF0) return 0;
    const bool noCrc = (data[1] & 0x01) != 0;
    const int32_t headerSize = noCrc ? 7 : 9;
    if (length <= headerSize) return 0;
    const int32_t frameLength =
            ((data[3] & 0x03) << 11) | (data[4] << 3) | ((data[5] & 0xE0) >> 5);
    return frameLength == length ? headerSize : 0;
}

}  // namespace

AacDecoderCore::AacDecoderCore(const AacConfig& config) {
    adts_ = config.adts;
    if (adts_) {
        // TT_MP4_ADTS：样本自带 7/9 字节帧头，参数在帧头里，不需要也不应再喂 csd
        handle_ = aacDecoder_Open(TT_MP4_ADTS, 1);
        if (handle_ == nullptr) return;
    } else {
        if (config.csd == nullptr || config.csdSize <= 0) return;
        // TT_MP4_RAW：容器给的是裸访问单元，码流参数由 csd 提供，不走 ADTS 同步
        handle_ = aacDecoder_Open(TT_MP4_RAW, 1);
        if (handle_ == nullptr) return;

        UCHAR* conf = const_cast<UCHAR*>(config.csd);
        UINT size = static_cast<UINT>(config.csdSize);
        if (aacDecoder_ConfigRaw(handle_, &conf, &size) != AAC_DEC_OK) {
            aacDecoder_Close(handle_);
            handle_ = nullptr;
            return;
        }
    }

    // 音乐不做电平限制，也不做双声道下混：限制器会给动态大的段落加泵感
    aacDecoder_SetParam(handle_, AAC_PCM_LIMITER_ENABLE, 0);
    // 直接取 16 位量化之前的浮点，峰值不再被夹在满刻度（见头文件说明）
    aacDecoder_SetParam(handle_, AAC_PCM_OUTPUT_FLOAT, 1);
    // 输出按 WAV 声道顺序，与其它解码核交给 PcmWriter 的排布一致
    aacDecoder_SetParam(handle_, AAC_PCM_OUTPUT_CHANNEL_MAPPING, 1);
    // 只要单声道时让核自己降混，省一半 PCM 与下游一次逐样本求和
    if (config.outputChannels > 0) {
        aacDecoder_SetParam(handle_, AAC_PCM_MAX_OUTPUT_CHANNELS, config.outputChannels);
    }

    pcm_ = static_cast<float*>(
            std::malloc(sizeof(float) * kMaxChannels * kMaxFrameSamples));
    planar_ = static_cast<float*>(
            std::malloc(sizeof(float) * kMaxChannels * kMaxFrameSamples));
    if (pcm_ == nullptr || planar_ == nullptr) {
        std::free(pcm_);
        std::free(planar_);
        pcm_ = nullptr;
        planar_ = nullptr;
        aacDecoder_Close(handle_);
        handle_ = nullptr;
    }
}

AacDecoderCore::~AacDecoderCore() {
    if (handle_ != nullptr) aacDecoder_Close(handle_);
    std::free(pcm_);
    std::free(planar_);
}

int32_t AacDecoderCore::decode(const uint8_t* data, int32_t length) {
    if (handle_ == nullptr || pcm_ == nullptr) return kInvalidHandle;
    if (data == nullptr || length <= 0) return kEmptyFrame;

    // ADTS 传输模式由核自己同步帧头；裸访问单元通路里若混进带头帧，就地剥掉
    if (!adts_) {
        const int32_t headerSize = AdtsHeaderSize(data, length);
        if (headerSize > 0) {
            data += headerSize;
            length -= headerSize;
        }
    }

    UINT bufferSize = static_cast<UINT>(length);
    UINT bytesValid = bufferSize;
    UCHAR* cursor = const_cast<UCHAR*>(data);
    if (aacDecoder_Fill(handle_, &cursor, &bufferSize, &bytesValid) != AAC_DEC_OK) {
        return kFrameCorrupt;
    }

    const int32_t status = MapDecoderError(
          aacDecoder_DecodeFrame(handle_, reinterpret_cast<INT_PCM*>(pcm_),
                                 kMaxChannels * kMaxFrameSamples, 0));
    if (status != kOk) {
        sampleCount_ = 0;
        return status;
    }

    const CStreamInfo* info = aacDecoder_GetStreamInfo(handle_);
    if (info == nullptr || info->frameSize <= 0 || info->numChannels <= 0) {
        sampleCount_ = 0;
        return kStateMismatch;
    }

    channelCount_ = info->numChannels;
    sampleRate_ = info->sampleRate;
    sampleCount_ = info->frameSize;

    // FDK 交出的是交错浮点 PCM；摊平成逐声道，交给统一的 PcmWriter
    for (int32_t channel = 0; channel < kMaxChannels; ++channel) {
        channelPointers_[channel] = planar_ + channel * kMaxFrameSamples;
    }
    for (int32_t index = 0; index < sampleCount_; ++index) {
        const float* frame = pcm_ + index * channelCount_;
        for (int32_t channel = 0; channel < channelCount_; ++channel) {
            planar_[channel * kMaxFrameSamples + index] = frame[channel];
        }
    }
    return sampleCount_;
}

void AacDecoderCore::reset() {
    if (handle_ == nullptr || pcm_ == nullptr) return;
    // 带 AACDEC_INTR 解一帧只为清状态，返回值按设计忽略
    aacDecoder_DecodeFrame(handle_, reinterpret_cast<INT_PCM*>(pcm_),
                           kMaxChannels * kMaxFrameSamples, AACDEC_INTR);
    sampleCount_ = 0;
}

}  // namespace echotide