#include "OpusDecoderCore.h"

#include <cstring>

#include "../codec_common/CodecStatus.h"
#include "OpusTables.h"

namespace echotide {
namespace {

constexpr int32_t kModeSilkOnly = 0;
constexpr int32_t kModeHybrid = 1;
constexpr int32_t kModeCeltOnly = 2;

int32_t EndBandFor(int32_t bandwidth) {
    switch (bandwidth) {
        case 0: return 13;  // NB
        case 1:
        case 2: return 17;  // MB / WB
        case 3: return 19;  // SWB
        default: return 21; // FB
    }
}

}  // namespace

OpusDecoderCore::OpusDecoderCore() { reset(2); }

void OpusDecoderCore::reset(int32_t channels) {
    channels_ = channels;
    celt_.reset(channels);
    silk_.reset(channels);
    previousMode_ = -1;
    previousRedundancy_ = false;
    finalRange_ = 0;
    previousFrameSamples_ = 960;
    previousStereo_ = false;
}

void OpusDecoderCore::smoothFade(const float* in1, const float* in2, float* out,
                                 int32_t overlap) {
    for (int32_t i = 0; i < overlap; ++i) {
        const float w = opus_tables::kWindow[i] * opus_tables::kWindow[i];
        for (int32_t c = 0; c < channels_; ++c) {
            const int32_t index = i * channels_ + c;
            out[index] = w * in2[index] + (1.0f - w) * in1[index];
        }
    }
}

OpusDecoderCore::RedundancyInfo OpusDecoderCore::parseRedundancy(OpusRangeDecoder& ec,
                                                                 int32_t frameLength,
                                                                 bool hybrid,
                                                                 int32_t* reducedLength) {
    RedundancyInfo info;
    *reducedLength = frameLength;
    const int32_t threshold = 17 + (hybrid ? 20 : 0);
    if (ec.tell() + threshold > 8 * frameLength) return info;
    int32_t redundancy = 1;
    if (hybrid) redundancy = ec.decodeBitLogp(12);
    if (!redundancy) return info;
    info.present = true;
    info.celtToSilk = ec.decodeBitLogp(1) != 0;
    info.bytes = hybrid ? static_cast<int32_t>(ec.decodeUint(256)) + 2
                        : frameLength - ((ec.tell() + 7) >> 3);
    *reducedLength = frameLength - info.bytes;
    if (*reducedLength < 0 || *reducedLength * 8 < ec.tell()) {
        // 自检失败：主层当作没有有效数据，交给丢包隐藏，避免拿残缺码流解出爆音
        info = RedundancyInfo{};
        *reducedLength = 0;
        return info;
    }
    ec.shrinkStorage(info.bytes);
    return info;
}

int32_t OpusDecoderCore::concealFrame(int32_t frameSamples, float* pcm) {
    const int32_t mode = previousRedundancy_ ? kModeCeltOnly : previousMode_;
    if (mode < 0) {
        // 还没收到过任何包：没有历史可外推，按等长静音推进时间轴
        for (int32_t i = 0; i < frameSamples * channels_; ++i) pcm[i] = 0.0f;
        return frameSamples;
    }
    int32_t target = frameSamples;
    if (target > kSamples20Ms) {
        // libopus 不按大于 20 ms 的长度做 PLC，按 20 ms 逐段切
        int32_t produced = 0;
        while (produced < target) {
            const int32_t chunk = target - produced < kSamples20Ms ? target - produced
                                                                   : kSamples20Ms;
            const int32_t ret = concealFrame(chunk, pcm + produced * channels_);
            if (ret < 0) return ret;
            produced += ret;
        }
        return produced;
    }
    if (target < kSamples20Ms) {
        // SILK 内部只能出 10 / 20 ms，CELT 只能出 2.5 / 5 / 10 / 20 ms
        if (target > kSamples10Ms) {
            target = kSamples10Ms;
        } else if (mode != kModeSilkOnly && target > kSamples5Ms && target < kSamples10Ms) {
            target = kSamples5Ms;
        }
    }

    int32_t samples;
    if (mode == kModeCeltOnly) {
        celt_.setStreamChannels(previousStereo_ ? 2 : 1);
        celt_.setStartBand(0);
        samples = celt_.conceal(target, pcm);
    } else {
        samples = silk_.conceal(target, previousStereo_, pcm);
        if (samples > 0 && mode == kModeHybrid) {
            // Hybrid 丢包时上带（CELT 段）也一并外推，否则频谱突然塌陷
            celt_.conceal(target, celtPcm_);
            for (int32_t i = 0; i < samples * channels_; ++i) pcm[i] += celtPcm_[i];
        }
    }
    if (samples < 0) return samples;
    previousMode_ = mode;
    previousRedundancy_ = false;
    finalRange_ = 0;
    return samples;
}

int32_t OpusDecoderCore::decodeCeltOnly(const OpusPacket& packet, const uint8_t* data,
                                        int32_t length, float* pcm) {
    const int32_t frameSamples = packet.frameSamples;
    const bool transition = needsTransition(packet);
    if (transition) {
        // 过渡段要用上一模式的解码器状态外推，必须在重置 CELT 之前取
        concealFrame(frameSamples < kSamples5Ms ? frameSamples : kSamples5Ms, transitionPcm_);
    }
    if (transition) celt_.reset(channels_);
    celt_.setStreamChannels(packet.stereo ? 2 : 1);
    celt_.setStartBand(0);
    celt_.setEndBand(EndBandFor(packet.bandwidth));
    const int32_t samples = celt_.decode(data, length, frameSamples, pcm);
    if (samples < 0) return samples;
    finalRange_ = celt_.finalRange();
    previousMode_ = kModeCeltOnly;
    previousRedundancy_ = false;
    if (transition) applyTransition(pcm, frameSamples);
    return samples;
}

int32_t OpusDecoderCore::decodeSilkFamily(const OpusPacket& packet, const uint8_t* data,
                                          int32_t length, float* pcm) {
    const int32_t frameSamples = packet.frameSamples;
    const bool stereo = packet.stereo != 0;
    const int32_t streamChannels = stereo ? 2 : 1;
    const bool hybrid = packet.mode == OpusMode::kHybrid;
    bool transition = needsTransition(packet);

    // 从 CELT 切进 SILK：CELT 只解过频谱，SILK 的 LPC/增益历史是陈旧的
    if (previousMode_ == kModeCeltOnly) silk_.reset(channels_);

    OpusRangeDecoder ec(data, length);
    const int32_t samples =
            silk_.decodeFrame(ec, frameSamples, stereo, packet.bandwidth, silkPcm_);
    if (samples < 0) return samples;

    int32_t mainLength = length;
    const RedundancyInfo redundancy = parseRedundancy(ec, length, hybrid, &mainLength);
    uint32_t redundantRange = 0;
    // 有冗余帧时不做模式过渡淡化，冗余帧自己负责衔接
    if (redundancy.present) transition = false;

    // 过渡段要用上一帧留下的 CELT 声道数与频带范围外推，必须在重新设置之前取
    if (transition) {
        concealFrame(frameSamples < kSamples5Ms ? frameSamples : kSamples5Ms, transitionPcm_);
    }
    celt_.setStreamChannels(streamChannels);
    celt_.setEndBand(EndBandFor(packet.bandwidth));
    // 参考实现里 SILK 家族（含 Hybrid）的 CELT 起点固定是 17：丢包隐藏据此改用噪声外推
    celt_.setStartBand(17);


    if (redundancy.present && redundancy.celtToSilk) {
        // CELT→SILK 的冗余帧要在主层解码之前用 CELT 的当前状态解出来
        OpusRangeDecoder tail(data + mainLength, redundancy.bytes);
        celt_.setStartBand(0);
        const int32_t redundantSamples =
                celt_.decodeWith(tail, redundancy.bytes, kSamples5Ms, redundantPcm_);
        if (redundantSamples < 0) return redundantSamples;
        redundantRange = celt_.finalRange();
        // 冗余帧借用 0 起点解，主层仍从 17 起
        celt_.setStartBand(17);
    }

    if (hybrid) {
        if (previousMode_ >= 0 && previousMode_ != kModeHybrid && !previousRedundancy_) {
            celt_.reset(channels_);
            celt_.setStreamChannels(streamChannels);
            celt_.setEndBand(EndBandFor(packet.bandwidth));
        }
        celt_.setStartBand(17);
        int32_t celtSamples;
        if (mainLength <= 1) {
            // 冗余自检失败时主层没有可用数据：CELT 段按丢包隐藏处理，SILK 段照常输出
            celtSamples = celt_.conceal(frameSamples, celtPcm_);
        } else {
            celtSamples = celt_.decodeWith(ec, mainLength, frameSamples, celtPcm_);
        }
        if (celtSamples < 0) return celtSamples;
        for (int32_t i = 0; i < samples * channels_; ++i) {
            pcm[i] = silkPcm_[i] + celtPcm_[i];
        }
        finalRange_ = ec.range() ^ redundantRange;
    } else {
        std::memcpy(pcm, silkPcm_, sizeof(float) * samples * channels_);
        // Hybrid→SILK：解一个 2.5 ms 的静音 CELT 帧，让 MDCT 的重叠尾巴自然淡出
        const bool fadeOut =
                previousMode_ == kModeHybrid &&
                !(redundancy.present && redundancy.celtToSilk && previousRedundancy_);
        if (fadeOut) {
            static const uint8_t kSilence[2] = {0xFF, 0xFF};
            celt_.setStartBand(0);
            celt_.setStreamChannels(streamChannels);
            if (celt_.decode(kSilence, 2, kSamples2_5Ms, celtPcm_) > 0) {
                for (int32_t i = 0; i < kSamples2_5Ms * channels_; ++i) pcm[i] += celtPcm_[i];
            }
        }
        finalRange_ = ec.range() ^ redundantRange;
    }

    if (redundancy.present && !redundancy.celtToSilk) {
        // SILK→CELT：冗余帧解出来后覆盖主输出最后 2.5 ms
        celt_.reset(channels_);
        celt_.setStreamChannels(streamChannels);
        celt_.setStartBand(0);
        celt_.setEndBand(EndBandFor(packet.bandwidth));
        OpusRangeDecoder tail(data + mainLength, redundancy.bytes);
        const int32_t redundantSamples =
                celt_.decodeWith(tail, redundancy.bytes, kSamples5Ms, redundantPcm_);
        if (redundantSamples < 0) return redundantSamples;
        redundantRange = celt_.finalRange();
        smoothFade(pcm + (frameSamples - kSamples2_5Ms) * channels_,
                   redundantPcm_ + kSamples2_5Ms * channels_,
                   pcm + (frameSamples - kSamples2_5Ms) * channels_, kSamples2_5Ms);
    }

    if (redundancy.present && redundancy.celtToSilk &&
        (previousMode_ != kModeSilkOnly || previousRedundancy_)) {
        // CELT→SILK：冗余音频接在开头；上一帧不是 CELT 时 CELT 状态是陈旧的，丢弃音频只留区间
        std::memcpy(pcm, redundantPcm_, sizeof(float) * kSamples2_5Ms * channels_);
        smoothFade(redundantPcm_ + kSamples2_5Ms * channels_,
                   pcm + kSamples2_5Ms * channels_, pcm + kSamples2_5Ms * channels_,
                   kSamples2_5Ms);
    }

    if (transition) applyTransition(pcm, frameSamples);

    // SILK 不做 tell 越界判定：合法码流收尾时区间解码器可能多读一个字节（读到补零），
    // 这个上界超过 8*len 属正常现象，参考实现同样只对 CELT 做该判定
    if (ec.failed()) return kStreamTruncated;

    previousMode_ = hybrid ? kModeHybrid : kModeSilkOnly;
    previousRedundancy_ = redundancy.present && !redundancy.celtToSilk;
    return samples;
}

bool OpusDecoderCore::needsTransition(const OpusPacket& packet) const {
    if (previousMode_ < 0) return false;
    if (packet.mode == OpusMode::kCeltOnly) {
        return previousMode_ != kModeCeltOnly && !previousRedundancy_;
    }
    return previousMode_ == kModeCeltOnly;
}

void OpusDecoderCore::applyTransition(float* pcm, int32_t frameSamples) {
    if (frameSamples >= kSamples5Ms) {
        std::memcpy(pcm, transitionPcm_, sizeof(float) * kSamples2_5Ms * channels_);
        smoothFade(transitionPcm_ + kSamples2_5Ms * channels_, pcm + kSamples2_5Ms * channels_,
                   pcm + kSamples2_5Ms * channels_, kSamples2_5Ms);
    } else {
        smoothFade(transitionPcm_, pcm, pcm, kSamples2_5Ms);
    }
}

int32_t OpusDecoderCore::decodeFrame(const OpusPacket& packet, const uint8_t* data,
                                     int32_t length, float* pcm) {
    if (length <= 1) {
        // DTX：帧里没有有效数据，按上一模式外推同样长度（长度取 TOC 声明的帧长）
        return concealFrame(packet.frameSamples, pcm);
    }
    if (packet.mode == OpusMode::kCeltOnly) {
        return decodeCeltOnly(packet, data, length, pcm);
    }
    return decodeSilkFamily(packet, data, length, pcm);
}

int32_t OpusDecoderCore::decodePacket(const uint8_t* data, int32_t length, float* pcm) {
    OpusPacket packet{};
    const int32_t frameCount = ParseOpusPacket(data, length, &packet);
    if (frameCount < 0) return frameCount;

    // 帧型先记下来：包内某帧是 DTX 时，丢包隐藏要按本包声明的帧长与声道数外推
    previousFrameSamples_ = packet.frameSamples;
    previousStereo_ = packet.stereo != 0;

    int32_t produced = 0;
    for (int32_t i = 0; i < frameCount; ++i) {
        const int32_t samples = decodeFrame(
                packet, data + packet.frameOffset[i], packet.frameLength[i],
                pcm + produced * channels_);
        if (samples < 0) return samples;
        produced += samples;
    }
    return produced;
}

int32_t OpusDecoderCore::concealPacket(float* pcm) {
    // 丢包补多长由调用方定：libopus 的 opus_decode(NULL) 按请求的 frame_size 外推
    int32_t total = concealSamples_ > 0 ? concealSamples_ : previousFrameSamples_;
    if (total <= 0) total = kSamples20Ms;
    if (total > kMaxFrameSamples) total = kMaxFrameSamples;
    // 与 opus_decode_native 一致：丢包长度必须是 2.5 ms 的整数倍
    if (total % kSamples2_5Ms != 0) return kHeaderOutOfRange;

    int32_t produced = 0;
    while (produced < total) {
        const int32_t ret = concealFrame(total - produced, pcm + produced * channels_);
        if (ret < 0) return ret;
        produced += ret;
    }
    return produced;
}

}  // namespace echotide
