#include "LoudnessCore.h"

#include <cmath>
#include <cstdlib>
#include <cstring>
#include <new>

namespace echotide {
namespace {

constexpr double kPi = 3.14159265358979323846;
constexpr double kLoudnessOffset = 0.691;
constexpr double kAbsoluteGateLufs = -70.0;
constexpr double kRelativeGateLu = 10.0;
constexpr double kReferenceLufs = -18.0;
constexpr int32_t kBlockMs = 400;
constexpr int32_t kStepMs = 100;
constexpr int32_t kTaps = 12;

// BS.1770-5 Annex 2：48 阶 4 相 FIR 插值滤波器，每相 12 抽头
constexpr double kPhase0[kTaps] = {
    0.0017089843750, 0.0109863281250, -0.0196533203125, 0.0332031250000,
    -0.0594482421875, 0.1373291015625, 0.9721679687500, -0.1022949218750,
    0.0476074218750, -0.0266113281250, 0.0148925781250, -0.0083007812500,
};
constexpr double kPhase1[kTaps] = {
    -0.0291748046875, 0.0292968750000, -0.0517578125000, 0.0891113281250,
    -0.1665039062500, 0.4650878906250, 0.7797851562500, -0.2003173828125,
    0.1015625000000, -0.0582275390625, 0.0330810546875, -0.0189208984375,
};
constexpr double kPhase2[kTaps] = {
    -0.0189208984375, 0.0330810546875, -0.0582275390625, 0.1015625000000,
    -0.2003173828125, 0.7797851562500, 0.4650878906250, -0.1665039062500,
    0.0891113281250, -0.0517578125000, 0.0292968750000, -0.0291748046875,
};
constexpr double kPhase3[kTaps] = {
    -0.0083007812500, 0.0148925781250, -0.0266113281250, 0.0476074218750,
    -0.1022949218750, 0.9721679687500, 0.1373291015625, -0.0594482421875,
    0.0332031250000, -0.0196533203125, 0.0109863281250, 0.0017089843750,
};

struct Biquad {
    double b0, b1, b2, a1, a2;
    double x1, x2, y1, y2;

    float process(float sample) {
        const double x = static_cast<double>(sample);
        const double y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
        x2 = x1;
        x1 = x;
        y2 = y1;
        y1 = y;
        return static_cast<float>(y);
    }
};

Biquad HighShelf(int32_t sampleRate, double frequency, double gainDb, double q) {
    const double k = std::tan(kPi * frequency / sampleRate);
    const double vh = std::pow(10.0, gainDb / 20.0);
    const double vb = std::pow(vh, 0.4996667741545416);
    const double a0 = 1.0 + k / q + k * k;
    Biquad biquad{};
    biquad.b0 = (vh + vb * k / q + k * k) / a0;
    biquad.b1 = 2.0 * (k * k - vh) / a0;
    biquad.b2 = (vh - vb * k / q + k * k) / a0;
    biquad.a1 = 2.0 * (k * k - 1.0) / a0;
    biquad.a2 = (1.0 - k / q + k * k) / a0;
    return biquad;
}

Biquad HighPass(int32_t sampleRate, double frequency, double q) {
    const double k = std::tan(kPi * frequency / sampleRate);
    const double a0 = 1.0 + k / q + k * k;
    Biquad biquad{};
    biquad.b0 = 1.0 / a0;
    biquad.b1 = -2.0 / a0;
    biquad.b2 = 1.0 / a0;
    biquad.a1 = 2.0 * (k * k - 1.0) / a0;
    biquad.a2 = (1.0 - k / q + k * k) / a0;
    return biquad;
}

struct KWeighting {
    Biquad shelf;
    Biquad highPass;

    float process(float sample) { return highPass.process(shelf.process(sample)); }
};

struct TruePeak {
    double history[kTaps]{};
    int32_t cursor = kTaps - 1;
    double samplePeak = 0.0;
    double oversampledPeak = 0.0;

    static double InterpolatedPeak(const double* history, int32_t cursor) {
        double phase0 = 0.0;
        double phase1 = 0.0;
        double phase2 = 0.0;
        double phase3 = 0.0;
        int32_t index = cursor;
        for (int32_t tap = 0; tap < kTaps; ++tap) {
            const double value = history[index];
            phase0 += kPhase0[tap] * value;
            phase1 += kPhase1[tap] * value;
            phase2 += kPhase2[tap] * value;
            phase3 += kPhase3[tap] * value;
            index--;
            if (index < 0) index = kTaps - 1;
        }
        double peak = std::fabs(phase0);
        const double p1 = std::fabs(phase1);
        const double p2 = std::fabs(phase2);
        const double p3 = std::fabs(phase3);
        if (p1 > peak) peak = p1;
        if (p2 > peak) peak = p2;
        if (p3 > peak) peak = p3;
        return peak;
    }

    void accept(float sample) {
        const double raw = static_cast<double>(sample);
        const double magnitude = std::fabs(raw);
        if (magnitude > samplePeak) samplePeak = magnitude;
        cursor++;
        if (cursor == kTaps) cursor = 0;
        history[cursor] = raw;
        const double peak = InterpolatedPeak(history, cursor);
        if (peak > oversampledPeak) oversampledPeak = peak;
    }

    double finishedPeak() const {
        double peak = samplePeak > oversampledPeak ? samplePeak : oversampledPeak;
        double tail[kTaps];
        std::memcpy(tail, history, sizeof(tail));
        int32_t tailCursor = cursor;
        for (int32_t step = 0; step < kTaps - 1; ++step) {
            tailCursor++;
            if (tailCursor == kTaps) tailCursor = 0;
            tail[tailCursor] = 0.0;
            const double interpolated = InterpolatedPeak(tail, tailCursor);
            if (interpolated > peak) peak = interpolated;
        }
        return peak;
    }
};

// 读一个样本为 [-1,1) 的单精度值，与 Kotlin 侧 PcmFormat.read 逐位一致
inline float ReadSample(const uint8_t* p, int32_t encoding) {
    switch (encoding) {
        case static_cast<int32_t>(LoudnessPcmEncoding::kFloat): {
            uint32_t bits = static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) |
                            (static_cast<uint32_t>(p[2]) << 16) | (static_cast<uint32_t>(p[3]) << 24);
            float value;
            std::memcpy(&value, &bits, sizeof(value));
            return value;
        }
        case static_cast<int32_t>(LoudnessPcmEncoding::kInt32): {
            uint32_t bits = static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) |
                            (static_cast<uint32_t>(p[2]) << 16) | (static_cast<uint32_t>(p[3]) << 24);
            int32_t value;
            std::memcpy(&value, &bits, sizeof(value));
            return static_cast<float>(value) / 2147483648.0f;
        }
        case static_cast<int32_t>(LoudnessPcmEncoding::kInt24Packed): {
            int32_t value = static_cast<int32_t>(p[0]) | (static_cast<int32_t>(p[1]) << 8) |
                            (static_cast<int32_t>(p[2]) << 16);
            if ((value & 0x800000) != 0) value -= 0x1000000;
            return static_cast<float>(value) / 8388608.0f;
        }
        case static_cast<int32_t>(LoudnessPcmEncoding::kUInt8): {
            return static_cast<float>((static_cast<int32_t>(p[0]) & 0xFF) - 128) / 128.0f;
        }
        default: {
            const int32_t raw = static_cast<int16_t>(static_cast<uint32_t>(p[0]) |
                                                     (static_cast<uint32_t>(p[1]) << 8));
            return static_cast<float>(raw) / 32768.0f;
        }
    }
}

}  // namespace

struct LoudnessCore::Impl {
    int32_t channelCount = 1;
    int32_t weightCount = 0;
    int32_t blockFrames = 1;
    int32_t stepFrames = 1;
    double* weights = nullptr;
    KWeighting* filters = nullptr;
    float* sliding = nullptr;  // channelCount * blockFrames，按声道分段
    TruePeak* truePeak = nullptr;
    int32_t writeIndex = 0;
    int32_t framesSinceStep = 0;
    int64_t framesSeen = 0;
    double squareSum = 0.0;
    double* blocks = nullptr;
    int32_t blockCount = 0;
    int32_t blockCapacity = 0;

    ~Impl() {
        std::free(weights);
        std::free(filters);
        std::free(sliding);
        std::free(truePeak);
        std::free(blocks);
    }

    bool pushBlock(double value) {
        if (blockCount == blockCapacity) {
            const int32_t next = blockCapacity == 0 ? 64 : blockCapacity * 2;
            auto* grown = static_cast<double*>(std::realloc(blocks, sizeof(double) * static_cast<size_t>(next)));
            if (grown == nullptr) return false;
            blocks = grown;
            blockCapacity = next;
        }
        blocks[blockCount++] = value;
        return true;
    }

    template <int32_t kEncoding>
    void acceptTyped(const uint8_t* data, int32_t frames) {
        constexpr int32_t kBytes = kEncoding == static_cast<int32_t>(LoudnessPcmEncoding::kUInt8)
                                       ? 1
                                       : kEncoding == static_cast<int32_t>(LoudnessPcmEncoding::kInt16)
                                             ? 2
                                             : kEncoding == static_cast<int32_t>(LoudnessPcmEncoding::kInt24Packed)
                                                   ? 3
                                                   : 4;
        const int32_t channels = channelCount;
        for (int32_t frame = 0; frame < frames; ++frame) {
            for (int32_t channel = 0; channel < channels; ++channel) {
                const float raw = ReadSample(data, kEncoding);
                data += kBytes;
                truePeak[channel].accept(raw);
                const double weight = channel < weightCount ? weights[channel] : 1.0;
                if (weight <= 0.0) continue;
                const float filtered = filters[channel].process(raw);
                float* slot = sliding + static_cast<size_t>(channel) * blockFrames;
                const float previous = slot[writeIndex];
                const double f = static_cast<double>(filtered);
                const double p = static_cast<double>(previous);
                squareSum += weight * (f * f - p * p);
                slot[writeIndex] = filtered;
            }
            writeIndex++;
            if (writeIndex == blockFrames) writeIndex = 0;
            framesSeen++;
            if (framesSeen < blockFrames) continue;
            if (framesSinceStep == 0) {
                if (!pushBlock(squareSum / static_cast<double>(blockFrames))) return;
                framesSinceStep = stepFrames;
            }
            framesSinceStep--;
        }
    }

    void accept(const uint8_t* data, int32_t frames, int32_t encoding) {
        switch (encoding) {
            case static_cast<int32_t>(LoudnessPcmEncoding::kInt16):
                acceptTyped<static_cast<int32_t>(LoudnessPcmEncoding::kInt16)>(data, frames);
                break;
            case static_cast<int32_t>(LoudnessPcmEncoding::kUInt8):
                acceptTyped<static_cast<int32_t>(LoudnessPcmEncoding::kUInt8)>(data, frames);
                break;
            case static_cast<int32_t>(LoudnessPcmEncoding::kFloat):
                acceptTyped<static_cast<int32_t>(LoudnessPcmEncoding::kFloat)>(data, frames);
                break;
            case static_cast<int32_t>(LoudnessPcmEncoding::kInt24Packed):
                acceptTyped<static_cast<int32_t>(LoudnessPcmEncoding::kInt24Packed)>(data, frames);
                break;
            case static_cast<int32_t>(LoudnessPcmEncoding::kInt32):
                acceptTyped<static_cast<int32_t>(LoudnessPcmEncoding::kInt32)>(data, frames);
                break;
            default:
                break;
        }
    }

    bool integratedLoudness(double* loudness) const {
        const double absoluteThreshold = std::pow(10.0, (kAbsoluteGateLufs + kLoudnessOffset) / 10.0);
        double aboveSum = 0.0;
        int32_t aboveCount = 0;
        for (int32_t i = 0; i < blockCount; ++i) {
            if (blocks[i] > absoluteThreshold) {
                aboveSum += blocks[i];
                aboveCount++;
            }
        }
        if (aboveCount == 0) return false;
        const double relativeThreshold =
            (aboveSum / aboveCount) * std::pow(10.0, -kRelativeGateLu / 10.0);
        double relativeSum = 0.0;
        int32_t relativeCount = 0;
        for (int32_t i = 0; i < blockCount; ++i) {
            if (blocks[i] > relativeThreshold) {
                relativeSum += blocks[i];
                relativeCount++;
            }
        }
        if (relativeCount == 0) return false;
        const double mean = relativeSum / relativeCount;
        if (mean <= 0.0) return false;
        *loudness = -kLoudnessOffset + 10.0 * std::log10(mean);
        return true;
    }
};

LoudnessCore* LoudnessCore::create(int32_t sampleRate, int32_t channels, const double* weights,
                                   int32_t weightCount) {
    if (sampleRate <= 0 || channels <= 0 || weightCount < 0) return nullptr;
    void* storage = std::malloc(sizeof(Impl));
    if (storage == nullptr) return nullptr;
    auto* impl = new (storage) Impl();
    impl->channelCount = channels;
    impl->weightCount = weightCount;
    impl->blockFrames = (sampleRate * kBlockMs / 1000) > 0 ? (sampleRate * kBlockMs / 1000) : 1;
    impl->stepFrames = (sampleRate * kStepMs / 1000) > 0 ? (sampleRate * kStepMs / 1000) : 1;

    impl->weights = static_cast<double*>(std::calloc(static_cast<size_t>(weightCount > 0 ? weightCount : 1),
                                                     sizeof(double)));
    impl->filters = static_cast<KWeighting*>(std::calloc(static_cast<size_t>(channels), sizeof(KWeighting)));
    impl->sliding = static_cast<float*>(std::calloc(
        static_cast<size_t>(channels) * static_cast<size_t>(impl->blockFrames), sizeof(float)));
    impl->truePeak = static_cast<TruePeak*>(std::calloc(static_cast<size_t>(channels), sizeof(TruePeak)));
    if (impl->weights == nullptr || impl->filters == nullptr || impl->sliding == nullptr ||
        impl->truePeak == nullptr) {
        impl->~Impl();
        std::free(impl);
        return nullptr;
    }
    if (weightCount > 0 && weights != nullptr) {
        std::memcpy(impl->weights, weights, sizeof(double) * static_cast<size_t>(weightCount));
    }
    for (int32_t channel = 0; channel < channels; ++channel) {
        KWeighting& filter = impl->filters[channel];
        filter.shelf = HighShelf(sampleRate, 1681.974450955533, 3.999843853973347, 0.7071752369554196);
        filter.highPass = HighPass(sampleRate, 38.13547087602444, 0.5003270373238773);
        impl->truePeak[channel].cursor = kTaps - 1;
    }
    void* coreStorage = std::malloc(sizeof(LoudnessCore));
    if (coreStorage == nullptr) {
        impl->~Impl();
        std::free(impl);
        return nullptr;
    }
    return new (coreStorage) LoudnessCore(impl);
}

LoudnessCore::~LoudnessCore() {
    if (impl_ == nullptr) return;
    impl_->~Impl();
    std::free(impl_);
    impl_ = nullptr;
}

void LoudnessCore::acceptPcm(const uint8_t* data, int32_t frames, int32_t encoding) {
    if (impl_ == nullptr || data == nullptr || frames <= 0) return;
    impl_->accept(data, frames, encoding);
}

bool LoudnessCore::result(double* out) const {
    if (impl_ == nullptr || out == nullptr) return false;
    double loudness = 0.0;
    if (!impl_->integratedLoudness(&loudness)) return false;
    double peak = 0.0;
    for (int32_t channel = 0; channel < impl_->channelCount; ++channel) {
        const double channelPeak = impl_->truePeak[channel].finishedPeak();
        if (channelPeak > peak) peak = channelPeak;
    }
    out[0] = loudness;
    out[1] = kReferenceLufs - loudness;
    out[2] = peak;
    return true;
}

}  // namespace echotide