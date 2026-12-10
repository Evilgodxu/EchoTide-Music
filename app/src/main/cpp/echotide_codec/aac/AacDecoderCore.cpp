#include "AacDecoderCore.h"

#include <cmath>
#include <cstdlib>
#include <cstring>

#include "AacTables.h"

namespace echotide {

namespace {

constexpr double kPi = 3.14159265358979323846;
constexpr int32_t kFrameSamples = 1024;
constexpr int32_t kWindowSamples = 128;

constexpr int32_t kZeroBt = 0;
constexpr int32_t kNoiseBt = 13;
constexpr int32_t kIntensityBt = 14;
constexpr int32_t kIntensityBt2 = 15;

constexpr int32_t kScaleDiffZero = 60;
constexpr int32_t kNoiseOffset = 90;
constexpr int32_t kNoisePreBits = 9;
constexpr int32_t kNoisePre = 256;

constexpr int32_t kOnlyLong = 0;
constexpr int32_t kLongStart = 1;
constexpr int32_t kEightShort = 2;
constexpr int32_t kLongStop = 3;

int32_t RateIndex(int32_t sampleRate) {
    switch (sampleRate) {
        case 96000: return 0;
        case 88200: return 1;
        case 64000: return 2;
        case 48000: return 3;
        case 44100: return 4;
        case 32000: return 5;
        case 24000: return 6;
        case 22050: return 7;
        case 16000: return 8;
        case 12000: return 9;
        case 11025: return 10;
        case 8000: return 11;
        case 7350: return 12;
        default: return 3;
    }
}

float Pow43Magnitude(int32_t value) {
    if (value < 16) return kAacPow43[value];
    const float magnitude = static_cast<float>(value);
    return magnitude * std::cbrt(magnitude);
}

float Pow43Signed(int32_t value) {
    return value < 0 ? -Pow43Magnitude(-value) : Pow43Magnitude(value);
}

float ScaleFromSfo(int32_t sfo) {
    return std::exp2(static_cast<float>(sfo) * 0.25f);
}

float BesselI0(float value) {
    float sum = 1.0f;
    float term = 1.0f;
    const float square = value * value * 0.25f;
    for (int32_t index = 1; index < 32; ++index) {
        term *= square / static_cast<float>(index * index);
        sum += term;
        if (term < 1e-9f) break;
    }
    return sum;
}

void BuildKbdWindow(float* window, int32_t n, float alpha) {
    float temp[1024 / 2 + 1];
    const float coefficient = 4.0f * static_cast<float>(alpha * kPi / n) *
                              static_cast<float>(alpha * kPi / n);
    float scale = 0.0f;
    for (int32_t index = 0; index <= n / 2; ++index) {
        const float argument = std::sqrt(static_cast<float>(index * (n - index)) * coefficient);
        temp[index] = BesselI0(argument);
        scale += temp[index] * ((index && index < n / 2) ? 2.0f : 1.0f);
    }
    scale = 1.0f / (scale + 1.0f);
    float sum = 0.0f;
    for (int32_t index = 0; index <= n / 2; ++index) {
        sum += temp[index];
        window[index] = std::sqrt(sum * scale);
    }
    for (int32_t index = n / 2 + 1; index < n; ++index) {
        sum += temp[n - index];
        window[index] = std::sqrt(sum * scale);
    }
}

void BuildSineWindow(float* window, int32_t n) {
    for (int32_t index = 0; index < n; ++index) {
        window[index] = std::sin(static_cast<float>((index + 0.5) * (kPi / (2.0 * n))));
    }
}

}  // namespace

void Fft(float* re, float* im, int32_t count) {
    for (int32_t i = 1, j = 0; i < count; ++i) {
        int32_t bit = count >> 1;
        for (; (j & bit) != 0; bit >>= 1) j ^= bit;
        j ^= bit;
        if (i < j) {
            float temp = re[i]; re[i] = re[j]; re[j] = temp;
            temp = im[i]; im[i] = im[j]; im[j] = temp;
        }
    }
    for (int32_t length = 2; length <= count; length <<= 1) {
        const double angle = 2.0 * kPi / length;
        const double stepCos = std::cos(angle);
        const double stepSin = std::sin(angle);
        for (int32_t start = 0; start < count; start += length) {
            double cosine = 1.0;
            double sine = 0.0;
            for (int32_t offset = 0; offset < length / 2; ++offset) {
                const int32_t first = start + offset;
                const int32_t second = first + length / 2;
                const double real = re[second] * cosine - im[second] * sine;
                const double imaginary = re[second] * sine + im[second] * cosine;
                const double evenReal = re[first];
                const double evenImaginary = im[first];
                re[first] = static_cast<float>(evenReal + real);
                im[first] = static_cast<float>(evenImaginary + imaginary);
                re[second] = static_cast<float>(evenReal - real);
                im[second] = static_cast<float>(evenImaginary - imaginary);
                const double next = cosine * stepCos - sine * stepSin;
                sine = sine * stepCos + cosine * stepSin;
                cosine = next;
            }
        }
    }
}

AacDecoderCore::AacDecoderCore(const AacConfig& config)
    : sampleRate_(config.sampleRate),
      channelCount_(config.channelCount),
      sampleRateIndex_(RateIndex(config.sampleRate)),
      parsedChannels_(0),
      scalefactorTree_{nullptr, 0},
      randomState_(1) {
    std::memset(channels_, 0, sizeof(channels_));
    std::memset(spectralTrees_, 0, sizeof(spectralTrees_));
    channelPointers_[0] = channels_[0].pcm;
    channelPointers_[1] = channels_[1].pcm;
    buildWindows();
    buildTrees();
}

AacDecoderCore::~AacDecoderCore() {
    for (auto& tree : spectralTrees_) std::free(tree.nodes);
    std::free(scalefactorTree_.nodes);
}

const float* const* AacDecoderCore::channels() const {
    return channelPointers_;
}

void AacDecoderCore::buildWindows() {
    BuildSineWindow(longWindow_[0], 1024);
    BuildKbdWindow(longWindow_[1], 1024, 4.0f);
    BuildSineWindow(shortWindow_[0], 128);
    BuildKbdWindow(shortWindow_[1], 128, 6.0f);
}

void AacDecoderCore::buildTrees() {
    auto build = [](HuffmanTree& tree, const AacHuffmanCode* codes, int32_t count) {
        int32_t capacity = 1;
        for (int32_t index = 0; index < count; ++index) capacity += codes[index].bits;
        tree.nodes = static_cast<HuffmanNode*>(std::malloc(
                static_cast<size_t>(capacity) * sizeof(HuffmanNode)));
        if (tree.nodes == nullptr) {
            tree.count = 0;
            return;
        }
        std::memset(tree.nodes, 0xFF, static_cast<size_t>(capacity) * sizeof(HuffmanNode));
        tree.count = 1;
        for (int32_t index = 0; index < count; ++index) {
            const AacHuffmanCode& code = codes[index];
            int32_t node = 0;
            for (int32_t bit = code.bits - 1; bit >= 0; --bit) {
                const int32_t branch = (code.code >> bit) & 1;
                if (bit == 0) {
                    if (tree.nodes[node].child[branch] >= 0) return;
                    const int32_t leaf = tree.count++;
                    tree.nodes[leaf].symbol = static_cast<int16_t>(code.symbol);
                    tree.nodes[node].child[branch] = static_cast<int16_t>(leaf);
                } else {
                    int32_t next = tree.nodes[node].child[branch];
                    if (next < 0) {
                        next = tree.count++;
                        tree.nodes[node].child[branch] = static_cast<int16_t>(next);
                    }
                    node = next;
                }
            }
        }
    };
    for (int32_t book = 0; book < 11; ++book) {
        build(spectralTrees_[book], kAacSpectralTables[book].codes,
              kAacSpectralTables[book].count);
    }
    build(scalefactorTree_, kAacScalefactorCodes, 121);
}

int32_t AacDecoderCore::decodeHuffman(MsbBitReader& reader, const HuffmanTree& tree) const {
    int32_t node = 0;
    for (int32_t depth = 0; depth < 24; ++depth) {
        if (reader.bitsLeft() <= 0) return -1;
        const int32_t branch = static_cast<int32_t>(reader.read(1));
        const int32_t next = tree.nodes[node].child[branch];
        if (next < 0) return -1;
        if (tree.nodes[next].symbol >= 0) return tree.nodes[next].symbol;
        node = next;
    }
    return -1;
}

int32_t AacDecoderCore::decodeScalefactorDelta(MsbBitReader& reader) const {
    const int32_t symbol = decodeHuffman(reader, scalefactorTree_);
    if (symbol < 0) return -1000;
    return symbol - kScaleDiffZero;
}

int32_t AacDecoderCore::decode(const uint8_t* data, int32_t length) {
    if (data == nullptr || length <= 0) return kEmptyFrame;
    if (spectralTrees_[0].count == 0 || scalefactorTree_.count == 0) return kStateMismatch;
    if (channelCount_ < 1 || channelCount_ > 2) return kStateMismatch;
    parsedChannels_ = 0;
    reader_.reset(data, length * 8);
    bool sawEnd = false;
    while (reader_.bitsLeft() >= 3) {
        const int32_t element = static_cast<int32_t>(reader_.read(3));
        if (element == 7) {
            sawEnd = true;
            break;
        }
        if (reader_.bitsLeft() < 4) return kStreamTruncated;
        const int32_t instanceTag = static_cast<int32_t>(reader_.read(4));
        switch (element) {
            case 0:
            case 3: {
                if (parsedChannels_ >= channelCount_) return kStateMismatch;
                const int32_t status = decodeSce(channels_[parsedChannels_], reader_);
                if (status != kOk) return status;
                ++parsedChannels_;
                break;
            }
            case 1: {
                if (parsedChannels_ + 1 >= channelCount_) return kStateMismatch;
                const int32_t status = decodeCpe(channels_[parsedChannels_],
                                                 channels_[parsedChannels_ + 1], reader_);
                if (status != kOk) return status;
                parsedChannels_ += 2;
                break;
            }
            case 4: {
                const int32_t byteAlign = static_cast<int32_t>(reader_.read(1));
                int32_t count = static_cast<int32_t>(reader_.read(8));
                if (count == 255) count += static_cast<int32_t>(reader_.read(8));
                if (reader_.bitsLeft() < count * 8) return kStreamTruncated;
                if (byteAlign) reader_.align();
                reader_.skip(count * 8);
                break;
            }
            case 6: {
                int32_t count = instanceTag;
                if (count == 15) count += static_cast<int32_t>(reader_.read(8)) - 1;
                if (count < 0 || reader_.bitsLeft() < count * 8) return kStreamTruncated;
                reader_.skip(count * 8);
                break;
            }
            default:
                return kUnsupportedElement;
        }
        if (reader_.position() > reader_.sizeBits()) return kStreamTruncated;
    }
    if (!sawEnd && reader_.bitsLeft() > 0) return kStreamTruncated;
    if (parsedChannels_ != channelCount_) return kStateMismatch;
    for (int32_t index = 0; index < channelCount_; ++index) {
        applyTns(channels_[index]);
        imdctAndWindow(channels_[index]);
    }
    return kFrameSamples;
}

int32_t AacDecoderCore::decodeSce(Channel& channel, MsbBitReader& reader) {
    return readChannelData(channel, reader, false);
}

int32_t AacDecoderCore::decodeCpe(Channel& first, Channel& second, MsbBitReader& reader) {
    const int32_t commonWindow = static_cast<int32_t>(reader.read(1));
    uint8_t msMask[kMaxGroups * kMaxSfb];
    std::memset(msMask, 0, sizeof(msMask));
    int32_t msPresent = 0;
    if (commonWindow) {
        if (readIcsInfo(first, reader) != kOk) return kHeaderOutOfRange;
        const int32_t previousSequence = second.ics.windowSequence[0];
        const int32_t previousShape = second.ics.useKbWindow[0];
        second.ics = first.ics;
        second.ics.windowSequence[1] = previousSequence;
        second.ics.useKbWindow[1] = previousShape;
        msPresent = static_cast<int32_t>(reader.read(2));
        if (msPresent == 3) return kUnsupportedElement;
        const int32_t count = first.ics.numWindowGroups * first.ics.maxSfb;
        if (msPresent == 1) {
            for (int32_t index = 0; index < count; ++index) {
                msMask[index] = static_cast<uint8_t>(reader.read(1));
            }
        } else if (msPresent == 2) {
            std::memset(msMask, 1, static_cast<size_t>(count));
        }
    }
    if (readChannelData(first, reader, commonWindow != 0) != kOk) return kHeaderOutOfRange;
    if (readChannelData(second, reader, commonWindow != 0) != kOk) return kHeaderOutOfRange;
    if (commonWindow && msPresent != 0) {
        applyMidSide(first, second, msMask, first.ics.maxSfb);
    }
    applyIntensity(first, second, msPresent != 0, msMask);
    return kOk;
}

int32_t AacDecoderCore::readIcsInfo(Channel& channel, MsbBitReader& reader) {
    Ics& ics = channel.ics;
    if (reader.read(1) != 0) return kHeaderOutOfRange;
    ics.windowSequence[1] = ics.windowSequence[0];
    ics.windowSequence[0] = static_cast<int32_t>(reader.read(2));
    ics.useKbWindow[1] = ics.useKbWindow[0];
    ics.useKbWindow[0] = static_cast<int32_t>(reader.read(1));
    ics.numWindowGroups = 1;
    ics.groupLen[0] = 1;
    if (ics.windowSequence[0] == kEightShort) {
        ics.maxSfb = static_cast<int32_t>(reader.read(4));
        for (int32_t index = 0; index < 7; ++index) {
            if (reader.read(1) != 0) {
                ++ics.groupLen[ics.numWindowGroups - 1];
            } else {
                ics.groupLen[ics.numWindowGroups] = 1;
                ++ics.numWindowGroups;
            }
        }
        ics.numWindows = 8;
        ics.swbOffset = kAacSwbOffsetShort[sampleRateIndex_];
        ics.numSwb = kAacSwbCountShort[sampleRateIndex_];
        ics.tnsMaxBands = kAacTnsMaxBandsShort[sampleRateIndex_];
    } else {
        ics.maxSfb = static_cast<int32_t>(reader.read(6));
        ics.numWindows = 1;
        ics.swbOffset = kAacSwbOffsetLong[sampleRateIndex_];
        ics.numSwb = kAacSwbCountLong[sampleRateIndex_];
        ics.tnsMaxBands = kAacTnsMaxBandsLong[sampleRateIndex_];
        if (reader.read(1) != 0) return kUnsupportedElement;
    }
    if (ics.maxSfb > ics.numSwb) return kHeaderOutOfRange;
    return kOk;
}

int32_t AacDecoderCore::readBandTypes(Channel& channel, MsbBitReader& reader) {
    const Ics& ics = channel.ics;
    const int32_t bits = ics.windowSequence[0] == kEightShort ? 3 : 5;
    const int32_t escape = (1 << bits) - 1;
    for (int32_t group = 0; group < ics.numWindowGroups; ++group) {
        int32_t sfb = 0;
        while (sfb < ics.maxSfb) {
            const int32_t codebook = static_cast<int32_t>(reader.read(4));
            if (codebook == 12) return kHeaderOutOfRange;
            int32_t sectionEnd = sfb;
            int32_t increment;
            do {
                increment = static_cast<int32_t>(reader.read(bits));
                sectionEnd += increment;
                if (sectionEnd > ics.maxSfb) return kHeaderOutOfRange;
            } while (increment == escape);
            for (; sfb < sectionEnd; ++sfb) {
                channel.bandType[group * ics.maxSfb + sfb] = static_cast<uint8_t>(codebook);
            }
        }
    }
    return kOk;
}

int32_t AacDecoderCore::readScalefactors(Channel& channel, int32_t globalGain,
                                         MsbBitReader& reader) {
    const Ics& ics = channel.ics;
    int32_t offset[3] = {globalGain, globalGain - kNoiseOffset, 0};
    bool firstNoise = true;
    for (int32_t group = 0; group < ics.numWindowGroups; ++group) {
        for (int32_t sfb = 0; sfb < ics.maxSfb; ++sfb) {
            const int32_t index = group * ics.maxSfb + sfb;
            const int32_t codebook = channel.bandType[index];
            if (codebook == kZeroBt) {
                channel.sfo[index] = 0;
                continue;
            }
            if (codebook == kIntensityBt || codebook == kIntensityBt2) {
                offset[2] += decodeScalefactorDelta(reader);
                if (offset[2] < -155) offset[2] = -155;
                if (offset[2] > 100) offset[2] = 100;
                channel.sfo[index] = static_cast<int16_t>(offset[2] - 100);
                continue;
            }
            if (codebook == kNoiseBt) {
                if (firstNoise) {
                    firstNoise = false;
                    offset[1] += static_cast<int32_t>(reader.read(kNoisePreBits)) - kNoisePre;
                } else {
                    offset[1] += decodeScalefactorDelta(reader);
                }
                if (offset[1] < -100) offset[1] = -100;
                if (offset[1] > 155) offset[1] = 155;
                channel.sfo[index] = static_cast<int16_t>(offset[1]);
                continue;
            }
            offset[0] += decodeScalefactorDelta(reader);
            if (offset[0] < 0 || offset[0] > 255) return kHeaderOutOfRange;
            channel.sfo[index] = static_cast<int16_t>(offset[0] - 100);
        }
    }
    return kOk;
}

int32_t AacDecoderCore::readChannelData(Channel& channel, MsbBitReader& reader,
                                        bool commonWindow) {
    const int32_t globalGain = static_cast<int32_t>(reader.read(8));
    if (!commonWindow) {
        const int32_t status = readIcsInfo(channel, reader);
        if (status != kOk) return status;
    }
    int32_t status = readBandTypes(channel, reader);
    if (status != kOk) return status;
    status = readScalefactors(channel, globalGain, reader);
    if (status != kOk) return status;
    dequantScalefactors(channel);
    channel.pulsePresent = false;
    channel.tns.present = false;
    if (reader.read(1) != 0) {
        if (channel.ics.windowSequence[0] == kEightShort) return kHeaderOutOfRange;
        status = readPulses(channel, reader);
        if (status != kOk) return status;
        channel.pulsePresent = true;
    }
    if (reader.read(1) != 0) {
        channel.tns.present = true;
        status = readTns(channel, reader);
        if (status != kOk) return status;
    }
    if (reader.read(1) != 0) return kUnsupportedElement;
    return readSpectral(channel, reader);
}

int32_t AacDecoderCore::readPulses(Channel& channel, MsbBitReader& reader) {
    Pulse& pulse = channel.pulse;
    pulse.numPulse = static_cast<int32_t>(reader.read(2)) + 1;
    const int32_t sfb = static_cast<int32_t>(reader.read(6));
    if (sfb >= channel.ics.numSwb) return kHeaderOutOfRange;
    pulse.pos[0] = channel.ics.swbOffset[sfb] + static_cast<int32_t>(reader.read(5));
    if (pulse.pos[0] >= channel.ics.swbOffset[channel.ics.numSwb]) return kHeaderOutOfRange;
    pulse.amp[0] = static_cast<int32_t>(reader.read(4));
    for (int32_t index = 1; index < pulse.numPulse; ++index) {
        pulse.pos[index] = pulse.pos[index - 1] + static_cast<int32_t>(reader.read(5));
        if (pulse.pos[index] >= channel.ics.swbOffset[channel.ics.numSwb]) {
            return kHeaderOutOfRange;
        }
        pulse.amp[index] = static_cast<int32_t>(reader.read(4));
    }
    return kOk;
}

int32_t AacDecoderCore::readTns(Channel& channel, MsbBitReader& reader) {
    Tns& tns = channel.tns;
    const bool isShort = channel.ics.windowSequence[0] == kEightShort;
    const int32_t maxOrder = isShort ? 7 : 12;
    std::memset(tns.nFilt, 0, sizeof(tns.nFilt));
    for (int32_t window = 0; window < channel.ics.numWindows; ++window) {
        tns.nFilt[window] = static_cast<int32_t>(reader.read(isShort ? 1 : 2));
        if (tns.nFilt[window] == 0) continue;
        const int32_t coefficientResolution = static_cast<int32_t>(reader.read(1));
        for (int32_t filter = 0; filter < tns.nFilt[window]; ++filter) {
            tns.length[window][filter] = static_cast<int32_t>(reader.read(isShort ? 4 : 6));
            tns.order[window][filter] = static_cast<int32_t>(reader.read(isShort ? 3 : 5));
            if (tns.order[window][filter] > maxOrder) return kHeaderOutOfRange;
            if (tns.order[window][filter] == 0) continue;
            tns.direction[window][filter] = static_cast<int32_t>(reader.read(1));
            const int32_t coefficientCompress = static_cast<int32_t>(reader.read(1));
            const int32_t coefficientBits = coefficientResolution + 3 - coefficientCompress;
            const int32_t mapIndex = 2 * coefficientCompress + coefficientResolution;
            for (int32_t index = 0; index < tns.order[window][filter]; ++index) {
                const int32_t raw = static_cast<int32_t>(reader.read(coefficientBits));
                tns.coef[window][filter][index] = kAacTnsMaps[mapIndex][raw];
            }
        }
    }
    return kOk;
}

void AacDecoderCore::dequantScalefactors(Channel& channel) {
    const Ics& ics = channel.ics;
    for (int32_t group = 0; group < ics.numWindowGroups; ++group) {
        for (int32_t sfb = 0; sfb < ics.maxSfb; ++sfb) {
            const int32_t index = group * ics.maxSfb + sfb;
            const int32_t sfo = channel.sfo[index];
            switch (channel.bandType[index]) {
                case kZeroBt:
                    channel.sf[index] = 0.0f;
                    break;
                case kIntensityBt:
                case kIntensityBt2:
                    channel.sf[index] = std::exp2(static_cast<float>(-sfo - 100) * 0.25f);
                    break;
                case kNoiseBt:
                default:
                    channel.sf[index] = ScaleFromSfo(sfo);
                    break;
            }
        }
    }
}

int32_t AacDecoderCore::decodeTuple(float* out, int32_t codebook, uint16_t packed,
                                    MsbBitReader& reader) const {
    if (codebook <= 2) {
        for (int32_t index = 0; index < 4; ++index) {
            out[index] = Pow43Signed(((packed >> (2 * index)) & 3) - 1);
        }
        return kOk;
    }
    if (codebook <= 4) {
        const int32_t nonzero = (packed >> 8) & 15;
        if (reader.bitsLeft() < nonzero) return kStreamTruncated;
        uint32_t sign = nonzero != 0 ? reader.read(nonzero) << (32 - nonzero) : 0;
        int32_t count = packed >> 12;
        for (int32_t index = 0; index < 4; ++index) {
            const float magnitude = Pow43Magnitude((packed >> (2 * index)) & 3);
            out[index] = ((sign & 0x80000000u) != 0) ? -magnitude : magnitude;
            sign <<= (count & 1);
            count >>= 1;
        }
        return kOk;
    }
    if (codebook <= 6) {
        for (int32_t index = 0; index < 2; ++index) {
            out[index] = Pow43Signed(((packed >> (4 * index)) & 15) - 4);
        }
        return kOk;
    }
    if (codebook <= 10) {
        const int32_t nonzero = (packed >> 8) & 15;
        if (reader.bitsLeft() < nonzero) return kStreamTruncated;
        const uint32_t signBits = nonzero != 0 ? reader.read(nonzero) : 0;
        const uint32_t sign = signBits << (packed >> 12);
        const float first = Pow43Magnitude(packed & 15);
        const float second = Pow43Magnitude((packed >> 4) & 15);
        out[0] = (sign & 2u) != 0 ? -first : first;
        out[1] = (sign & 1u) != 0 ? -second : second;
        return kOk;
    }
    if (packed == 0) {
        out[0] = 0.0f;
        out[1] = 0.0f;
        return kOk;
    }
    const int32_t nonzero = packed >> 12;
    const int32_t escapeMask = packed >> 8;
    if (reader.bitsLeft() < nonzero) return kStreamTruncated;
    uint32_t sign = nonzero != 0 ? reader.read(nonzero) << (32 - nonzero) : 0;
    int32_t field = packed & 0xFF;
    for (int32_t index = 0; index < 2; ++index) {
        int32_t magnitude;
        if ((escapeMask & (1 << index)) != 0) {
            int32_t prefix = 0;
            while (prefix < 9) {
                if (reader.bitsLeft() <= 0) return kStreamTruncated;
                if (reader.read(1) != 0) {
                    ++prefix;
                } else {
                    break;
                }
            }
            if (prefix >= 9) return kStreamTruncated;
            const int32_t bits = prefix + 4;
            if (reader.bitsLeft() < bits) return kStreamTruncated;
            magnitude = (1 << bits) + static_cast<int32_t>(reader.read(bits));
        } else {
            magnitude = field & 15;
        }
        const float value = Pow43Magnitude(magnitude);
        out[index] = (sign & 0x80000000u) != 0 ? -value : value;
        if (magnitude != 0) sign <<= 1;
        field >>= 4;
    }
    return kOk;
}

int32_t AacDecoderCore::readSpectral(Channel& channel, MsbBitReader& reader) {
    const Ics& ics = channel.ics;
    const int32_t windowSamples = ics.numWindows == 8 ? kWindowSamples : kFrameSamples;
    for (int32_t window = 0; window < ics.numWindows; ++window) {
        const int32_t base = window * kWindowSamples + ics.swbOffset[ics.maxSfb];
        std::memset(channel.coef + base, 0,
                    static_cast<size_t>(windowSamples - ics.swbOffset[ics.maxSfb]) *
                            sizeof(float));
    }
    int32_t groupWindow = 0;
    for (int32_t group = 0; group < ics.numWindowGroups; ++group) {
        const int32_t groupLength = ics.groupLen[group];
        for (int32_t sfb = 0; sfb < ics.maxSfb; ++sfb) {
            const int32_t index = group * ics.maxSfb + sfb;
            const int32_t codebook = channel.bandType[index];
            const int32_t bandStart = ics.swbOffset[sfb];
            const int32_t width = ics.swbOffset[sfb + 1] - bandStart;
            float* const base = channel.coef + groupWindow * kWindowSamples;
            if (codebook == kZeroBt || codebook >= kIntensityBt) {
                for (int32_t window = 0; window < groupLength; ++window) {
                    std::memset(base + window * kWindowSamples + bandStart, 0,
                                static_cast<size_t>(width) * sizeof(float));
                }
                continue;
            }
            if (codebook == kNoiseBt) {
                for (int32_t window = 0; window < groupLength; ++window) {
                    float* dst = base + window * kWindowSamples + bandStart;
                    float energy = 0.0f;
                    for (int32_t k = 0; k < width; ++k) {
                        randomState_ = randomState_ * 1664525u + 1013904223u;
                        dst[k] = static_cast<float>(static_cast<int32_t>(randomState_));
                        energy += dst[k] * dst[k];
                    }
                    const float scale = energy > 0.0f
                                                ? channel.sf[index] / std::sqrt(energy)
                                                : 0.0f;
                    for (int32_t k = 0; k < width; ++k) dst[k] *= scale;
                }
                continue;
            }
            const AacSpectralTable& table = kAacSpectralTables[codebook - 1];
            const HuffmanTree& tree = spectralTrees_[codebook - 1];
            const int32_t tuple = table.tupleSize;
            if (width % tuple != 0) return kHeaderOutOfRange;
            for (int32_t window = 0; window < groupLength; ++window) {
                float* dst = base + window * kWindowSamples + bandStart;
                for (int32_t offset = 0; offset < width; offset += tuple) {
                    const int32_t symbol = decodeHuffman(reader, tree);
                    if (symbol < 0) return kStreamTruncated;
                    if (decodeTuple(dst + offset, codebook, table.vectors[symbol], reader) !=
                        kOk) {
                        return kStreamTruncated;
                    }
                }
                for (int32_t k = 0; k < width; ++k) dst[k] *= channel.sf[index];
            }
        }
        groupWindow += groupLength;
    }
    if (channel.pulsePresent) {
        const Pulse& pulse = channel.pulse;
        int32_t index = 0;
        for (int32_t i = 0; i < pulse.numPulse; ++i) {
            while (ics.swbOffset[index + 1] <= pulse.pos[i]) ++index;
            const int32_t position = pulse.pos[i];
            float value = channel.coef[position];
            if (channel.bandType[index] != kNoiseBt && channel.sf[index] != 0.0f) {
                float correction = -pulse.amp[i];
                if (value != 0.0f) {
                    const float normalized = value / channel.sf[index];
                    correction = normalized / std::sqrt(std::sqrt(std::fabs(normalized))) +
                                 (normalized > 0.0f ? -correction : correction);
                }
                channel.coef[position] =
                        std::cbrt(std::fabs(correction)) * correction * channel.sf[index];
            }
        }
    }
    return kOk;
}

void AacDecoderCore::applyMidSide(Channel& first, Channel& second, const uint8_t* msMask,
                                  int32_t maxSfb) {
    const Ics& ics = first.ics;
    int32_t windowBase = 0;
    for (int32_t group = 0; group < ics.numWindowGroups; ++group) {
        for (int32_t sfb = 0; sfb < maxSfb; ++sfb) {
            const int32_t index = group * maxSfb + sfb;
            if (msMask[index] == 0) continue;
            if (first.bandType[group * ics.maxSfb + sfb] >= kNoiseBt) continue;
            if (second.bandType[group * ics.maxSfb + sfb] >= kNoiseBt) continue;
            for (int32_t window = 0; window < ics.groupLen[group]; ++window) {
                const int32_t base = (windowBase + window) * kWindowSamples + ics.swbOffset[sfb];
                const int32_t width = ics.swbOffset[sfb + 1] - ics.swbOffset[sfb];
                for (int32_t k = 0; k < width; ++k) {
                    const float mid = first.coef[base + k];
                    const float side = second.coef[base + k];
                    first.coef[base + k] = mid + side;
                    second.coef[base + k] = mid - side;
                }
            }
        }
        windowBase += ics.groupLen[group];
    }
}

void AacDecoderCore::applyIntensity(Channel& first, Channel& second, bool msPresent,
                                    const uint8_t* msMask) {
    const Ics& ics = second.ics;
    int32_t windowBase = 0;
    for (int32_t group = 0; group < ics.numWindowGroups; ++group) {
        for (int32_t sfb = 0; sfb < ics.maxSfb; ++sfb) {
            const int32_t index = group * ics.maxSfb + sfb;
            const int32_t codebook = second.bandType[index];
            if (codebook != kIntensityBt && codebook != kIntensityBt2) continue;
            int32_t sign = -1 + 2 * (codebook - kIntensityBt);
            if (msPresent) sign *= 1 - 2 * msMask[index];
            const float scale = static_cast<float>(sign) * second.sf[index];
            for (int32_t window = 0; window < ics.groupLen[group]; ++window) {
                const int32_t base = (windowBase + window) * kWindowSamples + ics.swbOffset[sfb];
                const int32_t width = ics.swbOffset[sfb + 1] - ics.swbOffset[sfb];
                for (int32_t k = 0; k < width; ++k) {
                    second.coef[base + k] = first.coef[base + k] * scale;
                }
            }
        }
        windowBase += ics.groupLen[group];
    }
}

void AacDecoderCore::applyTns(Channel& channel) { 
    if (!channel.tns.present) return;
    const Ics& ics = channel.ics;
    const int32_t maxBands = ics.tnsMaxBands < ics.maxSfb ? ics.tnsMaxBands : ics.maxSfb;
    if (maxBands <= 0) return;
    for (int32_t window = 0; window < ics.numWindows; ++window) {
        int32_t bottom = ics.numSwb;
        for (int32_t filter = 0; filter < channel.tns.nFilt[window]; ++filter) {
            const int32_t top = bottom;
            bottom = top - channel.tns.length[window][filter];
            if (bottom < 0) bottom = 0;
            const int32_t order = channel.tns.order[window][filter];
            if (order == 0) continue;
            float lpc[12];
            for (int32_t i = 0; i < order; ++i) {
                const float reflection = -channel.tns.coef[window][filter][i];
                float previous[12];
                std::memcpy(previous, lpc, static_cast<size_t>(i) * sizeof(float));
                lpc[i] = reflection;
                for (int32_t j = 0; j < (i + 1) / 2; ++j) {
                    const float forward = previous[j];
                    const float backward = previous[i - 1 - j];
                    lpc[j] = forward + reflection * backward;
                    lpc[i - 1 - j] = backward + reflection * forward;
                }
            }
            int32_t start = ics.swbOffset[bottom < maxBands ? bottom : maxBands];
            const int32_t end = ics.swbOffset[top < maxBands ? top : maxBands];
            int32_t size = end - start;
            if (size <= 0) continue;
            int32_t increment = 1;
            if (channel.tns.direction[window][filter] != 0) {
                increment = -1;
                start = end - 1;
            }
            start += window * kWindowSamples;
            for (int32_t m = 0; m < size; ++m, start += increment) {
                const int32_t limit = m < order ? m : order;
                for (int32_t i = 1; i <= limit; ++i) {
                    channel.coef[start] -=
                            channel.coef[start - i * increment] * lpc[i - 1];
                }
            }
        }
    }
}

void AacDecoderCore::imdctAndWindow(Channel& channel) {
    const Ics& ics = channel.ics;
    float buffer[2048];
    std::memset(buffer, 0, sizeof(buffer));
    const bool currentKb = ics.useKbWindow[0] != 0;
    const bool previousKb = ics.useKbWindow[1] != 0;
    const float* longPrevious = previousKb ? longWindow_[1] : longWindow_[0];
    const float* longCurrent = currentKb ? longWindow_[1] : longWindow_[0];
    const float* shortPrevious = previousKb ? shortWindow_[1] : shortWindow_[0];
    const float* shortCurrent = currentKb ? shortWindow_[1] : shortWindow_[0];
    if (ics.windowSequence[0] == kEightShort) {
        for (int32_t window = 0; window < 8; ++window) {
            float block[256];
            imdct(channel.coef + window * kWindowSamples, kWindowSamples, block);
            const float* left = window == 0 ? shortPrevious : shortCurrent;
            for (int32_t n = 0; n < kWindowSamples; ++n) {
                block[n] *= left[n];
                block[kWindowSamples + n] *= shortCurrent[kWindowSamples - 1 - n];
            }
            float* destination = buffer + 448 + window * kWindowSamples;
            for (int32_t n = 0; n < 2 * kWindowSamples; ++n) destination[n] += block[n];
        }
    } else {
        float block[2048];
        imdct(channel.coef, kFrameSamples, block);
        switch (ics.windowSequence[0]) {
            case kOnlyLong:
                for (int32_t n = 0; n < kFrameSamples; ++n) {
                    buffer[n] = block[n] * longPrevious[n];
                    buffer[kFrameSamples + n] =
                            block[kFrameSamples + n] * longCurrent[kFrameSamples - 1 - n];
                }
                break;
            case kLongStart:
                for (int32_t n = 0; n < kFrameSamples; ++n) {
                    buffer[n] = block[n] * longPrevious[n];
                }
                // 长窗到短窗的过渡：下一帧的前 448 个样本直接取本帧 IMDCT 的右半部分原值
                for (int32_t n = 0; n < 512; ++n) {
                    buffer[kFrameSamples + n] = block[kFrameSamples + n];
                }
                break;
            case kLongStop:
                for (int32_t n = 0; n < kWindowSamples; ++n) {
                    buffer[448 + n] = block[448 + n] * shortPrevious[n];
                }
                // 短窗回到长窗：短窗之后的 448 个样本取 IMDCT 原值
                for (int32_t n = 0; n < 448; ++n) {
                    buffer[576 + n] = block[576 + n];
                }
                for (int32_t n = 0; n < kFrameSamples; ++n) {
                    buffer[kFrameSamples + n] =
                            block[kFrameSamples + n] * longCurrent[kFrameSamples - 1 - n];
                }
                break;
            default:
                break;
        }
    }
    for (int32_t n = 0; n < kFrameSamples; ++n) {
        channel.pcm[n] = buffer[n] + channel.overlap[n];
    }
    std::memcpy(channel.overlap, buffer + kFrameSamples, sizeof(channel.overlap));
}

void AacDecoderCore::imdct(const float* in, int32_t halfSize, float* out) {
    // IMDCT 用 4N 点 FFT 实现：只有 2k+1 的谱线非零，N=1024 时是 4096 点变换。
    const int32_t fftSize = 4 * halfSize;
    float re[4096];
    float im[4096];
    std::memset(re, 0, static_cast<size_t>(fftSize) * sizeof(float));
    std::memset(im, 0, static_cast<size_t>(fftSize) * sizeof(float));
    for (int32_t k = 0; k < halfSize; ++k) {
        const double angle = 0.5 * kPi * (k + 0.5) / halfSize;
        re[2 * k + 1] = static_cast<float>(in[k] * std::cos(angle));
        im[2 * k + 1] = static_cast<float>(in[k] * std::sin(angle));
    }
    Fft(re, im, fftSize);
    const double normalization = 1.0 / (static_cast<double>(halfSize) * 32768.0);
    const int32_t shift = halfSize / 2;
    for (int32_t n = 0; n < 2 * halfSize; ++n) {
        out[n] = re[(n + shift) % fftSize] * static_cast<float>(normalization);
    }
}

}  // namespace echotide
