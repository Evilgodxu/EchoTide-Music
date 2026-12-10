// AAC-LC 帧解码：ADTS/MP4 的 raw_data_block 进来，1024 点 PCM 出去。
#pragma once
#ifndef ECHOTIDE_CODEC_AAC_DECODER_CORE_H_
#define ECHOTIDE_CODEC_AAC_DECODER_CORE_H_

#include <cstdint>

#include "../codec_common/CodecStatus.h"
#include "../codec_common/MsbBitReader.h"

namespace echotide {

struct AacConfig {
    int32_t sampleRate;
    int32_t channelCount;
};

class AacDecoderCore {
public:
    explicit AacDecoderCore(const AacConfig& config);
    ~AacDecoderCore();

    AacDecoderCore(const AacDecoderCore&) = delete;
    AacDecoderCore& operator=(const AacDecoderCore&) = delete;

    int32_t decode(const uint8_t* data, int32_t length);

    int32_t channelCount() const { return channelCount_; }
    int32_t sampleRate() const { return sampleRate_; }
    int32_t sampleCount() const { return kFrameSamples; }

    const float* const* channels() const;

private:
    static constexpr int32_t kFrameSamples = 1024;
    static constexpr int32_t kMaxSfb = 51;
    static constexpr int32_t kMaxGroups = 8;
    static constexpr int32_t kMaxTnsFilters = 3;
    static constexpr int32_t kMaxTnsOrder = 12;

    struct Ics {
        int32_t windowSequence[2];
        int32_t useKbWindow[2];
        int32_t maxSfb;
        int32_t numSwb;
        int32_t numWindows;
        int32_t numWindowGroups;
        int32_t groupLen[kMaxGroups];
        const uint16_t* swbOffset;
        int32_t tnsMaxBands;
    };

    struct Tns {
        bool present;
        int32_t nFilt[kMaxGroups];
        int32_t length[kMaxGroups][kMaxTnsFilters];
        int32_t order[kMaxGroups][kMaxTnsFilters];
        int32_t direction[kMaxGroups][kMaxTnsFilters];
        float coef[kMaxGroups][kMaxTnsFilters][kMaxTnsOrder];
    };

    struct Pulse {
        int32_t numPulse;
        int32_t pos[4];
        int32_t amp[4];
    };

    struct Channel {
        Ics ics;
        Tns tns;
        Pulse pulse;
        bool pulsePresent;
        uint8_t bandType[kMaxGroups * kMaxSfb];
        int16_t sfo[kMaxGroups * kMaxSfb];
        float sf[kMaxGroups * kMaxSfb];
        float coef[kFrameSamples];
        float overlap[kFrameSamples];
        float pcm[kFrameSamples];
    };

    struct HuffmanNode {
        int16_t child[2];
        int16_t symbol;
    };

    struct HuffmanTree {
        HuffmanNode* nodes;
        int32_t count;
    };

    int32_t decodeSce(Channel& channel, MsbBitReader& reader);
    int32_t decodeCpe(Channel& first, Channel& second, MsbBitReader& reader);
    int32_t readChannelData(Channel& channel, MsbBitReader& reader, bool commonWindow);

    int32_t readIcsInfo(Channel& channel, MsbBitReader& reader);
    int32_t readBandTypes(Channel& channel, MsbBitReader& reader);
    int32_t readScalefactors(Channel& channel, int32_t globalGain, MsbBitReader& reader);
    int32_t readPulses(Channel& channel, MsbBitReader& reader);
    int32_t readTns(Channel& channel, MsbBitReader& reader);
    int32_t readSpectral(Channel& channel, MsbBitReader& reader);

    int32_t decodeHuffman(MsbBitReader& reader, const HuffmanTree& tree) const;
    int32_t decodeScalefactorDelta(MsbBitReader& reader) const;
    int32_t decodeTuple(float* out, int32_t codebook, uint16_t packed,
                        MsbBitReader& reader) const;

    void dequantScalefactors(Channel& channel);
    void applyMidSide(Channel& first, Channel& second, const uint8_t* msMask, int32_t maxSfb);
    void applyIntensity(Channel& first, Channel& second, bool msPresent,
                        const uint8_t* msMask);
    void applyTns(Channel& channel);
    void imdctAndWindow(Channel& channel);

    void imdct(const float* in, int32_t halfSize, float* out);
    void buildWindows();
    void buildTrees();

    const int32_t sampleRate_;
    const int32_t channelCount_;
    const int32_t sampleRateIndex_;
    int32_t parsedChannels_;

    Channel channels_[2];
    const float* channelPointers_[2];

    float longWindow_[2][1024];
    float shortWindow_[2][128];

    HuffmanTree spectralTrees_[11];
    HuffmanTree scalefactorTree_;

    uint32_t randomState_;
    MsbBitReader reader_;
};

}  // namespace echotide

#endif  // ECHOTIDE_CODEC_AAC_DECODER_CORE_H_
