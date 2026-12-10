#include "OpusDecoderCore.h"

#include <cstring>

#include "../codec_common/CodecStatus.h"

namespace echotide {
namespace {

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
        info = RedundancyInfo{};
        *reducedLength = frameLength;
        return info;
    }
    ec.shrinkStorage(info.bytes);
    return info;
}

int32_t OpusDecoderCore::decodeCeltOnly(const OpusPacket& packet, const uint8_t* data,
                                        int32_t length, float* pcm) {
    const int32_t streamChannels = packet.stereo ? 2 : 1;
    if (previousMode_ >= 0 && previousMode_ != 2 && !previousRedundancy_) {
        celt_.reset(channels_);
    }
    celt_.setStreamChannels(streamChannels);
    celt_.setStartBand(0);
    celt_.setEndBand(EndBandFor(packet.bandwidth));
    const int32_t samples = celt_.decode(data, length, packet.frameSamples, pcm);
    if (samples < 0) return samples;
    finalRange_ = celt_.finalRange();
    previousMode_ = 2;
    previousRedundancy_ = false;
    return samples;
}

int32_t OpusDecoderCore::decodeSilkFamily(const OpusPacket& packet, const uint8_t* data,
                                          int32_t length, float* pcm) {
    const int32_t streamChannels = packet.stereo ? 2 : 1;
    const bool hybrid = packet.mode == OpusMode::kHybrid;
    OpusRangeDecoder ec(data, length);

    const int32_t samples = silk_.decodeFrame(ec, packet.frameSamples, packet.stereo != 0,
                                              packet.bandwidth, silkPcm_);
    if (samples < 0) return samples;

    int32_t mainLength = length;
    const RedundancyInfo redundancy = parseRedundancy(ec, length, hybrid, &mainLength);
    uint32_t redundantRange = 0;

    celt_.setStreamChannels(streamChannels);
    if (redundancy.present && redundancy.celtToSilk) {
        OpusRangeDecoder tail(data + mainLength, redundancy.bytes);
        celt_.setStartBand(0);
        celt_.setEndBand(EndBandFor(packet.bandwidth));
        const int32_t ignored = celt_.decodeWith(tail, redundancy.bytes, 240, redundantPcm_);
        (void) ignored;
        redundantRange = celt_.finalRange();
    }

    if (hybrid) {
        if (previousMode_ >= 0 && previousMode_ != 1 && !previousRedundancy_) {
            celt_.reset(channels_);
            celt_.setStreamChannels(streamChannels);
        }
        celt_.setStartBand(17);
        celt_.setEndBand(EndBandFor(packet.bandwidth));
        const int32_t celtSamples =
                celt_.decodeWith(ec, mainLength, packet.frameSamples, celtPcm_);
        if (celtSamples < 0) return celtSamples;
        if (redundancy.present && !redundancy.celtToSilk) {
            // Hybrid 下冗余帧在主 CELT 之后解，清掉 CELT 状态再解尾部
            celt_.reset(channels_);
            celt_.setStreamChannels(streamChannels);
            OpusRangeDecoder tail(data + mainLength, redundancy.bytes);
            celt_.setStartBand(0);
            celt_.setEndBand(EndBandFor(packet.bandwidth));
            const int32_t ignored = celt_.decodeWith(tail, redundancy.bytes, 240, redundantPcm_);
            (void) ignored;
            redundantRange = celt_.finalRange();
        }
        for (int32_t i = 0; i < samples * channels_; ++i) {
            pcm[i] = silkPcm_[i] + celtPcm_[i];
        }
        finalRange_ = ec.range() ^ redundantRange;
    } else {
        std::memcpy(pcm, silkPcm_, sizeof(float) * samples * channels_);
        if (redundancy.present && !redundancy.celtToSilk) {
            celt_.reset(channels_);
            celt_.setStreamChannels(streamChannels);
            OpusRangeDecoder tail(data + mainLength, redundancy.bytes);
            celt_.setStartBand(0);
            celt_.setEndBand(EndBandFor(packet.bandwidth));
            const int32_t ignored = celt_.decodeWith(tail, redundancy.bytes, 240, redundantPcm_);
            (void) ignored;
            redundantRange = celt_.finalRange();
        }
        finalRange_ = ec.range() ^ redundantRange;
    }

    previousMode_ = hybrid ? 1 : 0;
    previousRedundancy_ = redundancy.present && !redundancy.celtToSilk;
    return samples;
}

int32_t OpusDecoderCore::decodeFrame(const OpusPacket& packet, const uint8_t* data,
                                     int32_t length, float* pcm) {
    if (packet.mode == OpusMode::kCeltOnly) {
        return decodeCeltOnly(packet, data, length, pcm);
    }
    return decodeSilkFamily(packet, data, length, pcm);
}

int32_t OpusDecoderCore::decodePacket(const uint8_t* data, int32_t length, float* pcm) {
    OpusPacket packet{};
    const int32_t frameCount = ParseOpusPacket(data, length, &packet);
    if (frameCount < 0) return frameCount;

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

}  // namespace echotide
