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
    // 输出按 WAV 声道顺序，与其它解码核交给 PcmWriter 的排布一致
    aacDecoder_SetParam(handle_, AAC_PCM_OUTPUT_CHANNEL_MAPPING, 1);
    // 只要单声道时让核自己降混，省一半 PCM 与下游一次逐样本求和
    if (config.outputChannels > 0) {
        aacDecoder_SetParam(handle_, AAC_PCM_MAX_OUTPUT_CHANNELS, config.outputChannels);
    }

    pcm_ = static_cast<INT_PCM*>(
            std::malloc(sizeof(INT_PCM) * kMaxChannels * kMaxFrameSamples));
    planar_ = static_cast<int32_t*>(
            std::malloc(sizeof(int32_t) * kMaxChannels * kMaxFrameSamples));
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

    UINT bufferSize = static_cast<UINT>(length);
    UINT bytesValid = bufferSize;
    UCHAR* cursor = const_cast<UCHAR*>(data);
    if (aacDecoder_Fill(handle_, &cursor, &bufferSize, &bytesValid) != AAC_DEC_OK) {
        return kFrameCorrupt;
    }

    const int32_t status = MapDecoderError(
            aacDecoder_DecodeFrame(handle_, pcm_, kMaxChannels * kMaxFrameSamples, 0));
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

    // FDK 交出的是交错 PCM；摊平成逐声道，交给统一的 PcmWriter
    for (int32_t channel = 0; channel < kMaxChannels; ++channel) {
        channelPointers_[channel] = planar_ + channel * kMaxFrameSamples;
    }
    for (int32_t index = 0; index < sampleCount_; ++index) {
        const INT_PCM* frame = pcm_ + index * channelCount_;
        for (int32_t channel = 0; channel < channelCount_; ++channel) {
            planar_[channel * kMaxFrameSamples + index] = frame[channel];
        }
    }
    return sampleCount_;
}

void AacDecoderCore::reset() {
    if (handle_ == nullptr || pcm_ == nullptr) return;
    // 带 AACDEC_INTR 解一帧只为清状态，返回值按设计忽略
    aacDecoder_DecodeFrame(handle_, pcm_, kMaxChannels * kMaxFrameSamples, AACDEC_INTR);
    sampleCount_ = 0;
}

}  // namespace echotide