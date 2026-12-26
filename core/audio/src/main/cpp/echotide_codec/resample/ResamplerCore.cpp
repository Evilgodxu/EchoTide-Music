#include "ResamplerCore.h"

#include <cmath>
#include <cstdlib>
#include <cstring>

namespace echotide {
namespace {

/** 左对齐 32 位整型的满幅刻度，2 的幂缩放不引入舍入 */
constexpr double kIntScale = 2147483648.0;

/** 初始历史容量，扩容按倍数走 */
constexpr int32_t kInitialFrames = 1024;

inline uint32_t readU8(const uint8_t* p) {
    return p[0];
}

inline int32_t read16Le(const uint8_t* p) {
    return static_cast<int32_t>((static_cast<uint32_t>(p[0]) << 16) |
                                (static_cast<uint32_t>(p[1]) << 24));
}

inline int32_t read24Le(const uint8_t* p) {
    return static_cast<int32_t>((static_cast<uint32_t>(p[0]) << 8) |
                                (static_cast<uint32_t>(p[1]) << 16) |
                                (static_cast<uint32_t>(p[2]) << 24));
}

inline int32_t read32Le(const uint8_t* p) {
    return static_cast<int32_t>(static_cast<uint32_t>(p[0]) |
                                (static_cast<uint32_t>(p[1]) << 8) |
                                (static_cast<uint32_t>(p[2]) << 16) |
                                (static_cast<uint32_t>(p[3]) << 24));
}

inline float readFloatLe(const uint8_t* p) {
    const uint32_t bits = static_cast<uint32_t>(read32Le(p));
    float value;
    std::memcpy(&value, &bits, sizeof(value));
    return value;
}

}  // namespace

ResamplerCore::ResamplerCore(const double* coefficients, int32_t phases, int32_t taps,
                             int32_t sourceStep, int32_t channels)
        : coefficients_(nullptr),
          history_(nullptr),
          phases_(phases),
          taps_(taps),
          halfTaps_(taps / 2),
          sourceStep_(sourceStep),
          channels_(channels),
          historyCapacityFrames_(taps + kInitialFrames),
          historyFrames_(0),
          phaseAccumulator_(0),
          tailFlushed_(false) {
    const size_t coefficientCount = static_cast<size_t>(phases) * static_cast<size_t>(taps);
    coefficients_ = static_cast<double*>(std::malloc(coefficientCount * sizeof(double)));
    history_ = static_cast<double*>(
            std::malloc(static_cast<size_t>(historyCapacityFrames_) * channels * sizeof(double)));
    if (coefficients_ != nullptr) {
        std::memcpy(coefficients_, coefficients, coefficientCount * sizeof(double));
    }
    reset();
}

ResamplerCore::~ResamplerCore() {
    std::free(coefficients_);
    std::free(history_);
}

void ResamplerCore::reset() {
    if (history_ == nullptr) return;
    historyFrames_ = halfTaps_;
    std::memset(history_, 0, static_cast<size_t>(historyFrames_) * channels_ * sizeof(double));
    phaseAccumulator_ = static_cast<int64_t>(halfTaps_) * phases_;
    tailFlushed_ = false;
}

int32_t ResamplerCore::process(const uint8_t* input, int32_t inputOffset, int32_t frames,
                               int32_t encoding, double* output, int32_t maxFrames) {
    if (frames > 0) {
        const int32_t status = appendInput(input + inputOffset, frames, encoding);
        if (status < 0) return status;
    }
    return render(output, maxFrames);
}

int32_t ResamplerCore::drain(double* output, int32_t maxFrames) {
    if (tailFlushed_) return 0;
    tailFlushed_ = true;
    if (!appendSilence(halfTaps_ + 1)) return kStatusOutOfMemory;
    return render(output, maxFrames);
}

int32_t ResamplerCore::appendInput(const uint8_t* input, int32_t frames, int32_t encoding) {
    if (!ensureHistory(frames)) return kStatusOutOfMemory;
    const int32_t count = frames * channels_;
    double* target = history_ + static_cast<size_t>(historyFrames_) * channels_;
    switch (encoding) {
        case kEncodingFloat: {
            for (int32_t sample = 0; sample < count; ++sample) {
                target[sample] = static_cast<double>(readFloatLe(input + sample * 4));
            }
            break;
        }
        case kEncoding8Bit: {
            for (int32_t sample = 0; sample < count; ++sample) {
                target[sample] = static_cast<double>((static_cast<int32_t>(readU8(input + sample)) - 128) << 24) /
                                 kIntScale;
            }
            break;
        }
        case kEncoding16Bit: {
            for (int32_t sample = 0; sample < count; ++sample) {
                target[sample] = static_cast<double>(read16Le(input + sample * 2)) / kIntScale;
            }
            break;
        }
        case kEncoding24Bit: {
            for (int32_t sample = 0; sample < count; ++sample) {
                target[sample] = static_cast<double>(read24Le(input + sample * 3)) / kIntScale;
            }
            break;
        }
        case kEncoding32Bit: {
            for (int32_t sample = 0; sample < count; ++sample) {
                target[sample] = static_cast<double>(read32Le(input + sample * 4)) / kIntScale;
            }
            break;
        }
        default:
            return kStatusEncodingUnsupported;
    }
    historyFrames_ += frames;
    return 0;
}

bool ResamplerCore::appendSilence(int32_t frames) {
    if (!ensureHistory(frames)) return false;
    std::memset(history_ + static_cast<size_t>(historyFrames_) * channels_, 0,
                static_cast<size_t>(frames) * channels_ * sizeof(double));
    historyFrames_ += frames;
    return true;
}

bool ResamplerCore::ensureHistory(int32_t extraFrames) {
    const int32_t needed = historyFrames_ + extraFrames;
    if (needed <= historyCapacityFrames_) return true;
    int32_t capacity = historyCapacityFrames_;
    while (capacity < needed) capacity *= 2;
    auto* grown = static_cast<double*>(std::realloc(
            history_, static_cast<size_t>(capacity) * channels_ * sizeof(double)));
    if (grown == nullptr) return false;
    history_ = grown;
    historyCapacityFrames_ = capacity;
    return true;
}

int32_t ResamplerCore::render(double* output, int32_t maxFrames) {
    int32_t written = 0;
    const int32_t channels = channels_;
    const int32_t taps = taps_;
    while (written < maxFrames) {
        const int64_t index = phaseAccumulator_ / phases_;
        if (index + halfTaps_ >= historyFrames_) break;
        const int32_t phase = static_cast<int32_t>(phaseAccumulator_ % phases_);
        const double* coefficients = coefficients_ + static_cast<size_t>(phase) * taps;
        const double* history =
                history_ + (static_cast<int32_t>(index) - halfTaps_ + 1) * channels;
        double* destination = output + static_cast<size_t>(written) * channels;
        if (channels == 2) {
            // 双声道单独展开：两条累加链互不依赖，编译器可整段向量化
            double left = 0.0;
            double right = 0.0;
            for (int32_t tap = 0; tap < taps; ++tap) {
                const double coefficient = coefficients[tap];
                left += coefficient * history[tap * 2];
                right += coefficient * history[tap * 2 + 1];
            }
            destination[0] = left;
            destination[1] = right;
        } else {
            for (int32_t channel = 0; channel < channels; ++channel) destination[channel] = 0.0;
            for (int32_t tap = 0; tap < taps; ++tap) {
                const double coefficient = coefficients[tap];
                const double* samples = history + tap * channels;
                for (int32_t channel = 0; channel < channels; ++channel) {
                    destination[channel] += coefficient * samples[channel];
                }
            }
        }
        phaseAccumulator_ += sourceStep_;
        ++written;
    }
    discardConsumed();
    return written;
}

void ResamplerCore::discardConsumed() {
    const int32_t index = static_cast<int32_t>(phaseAccumulator_ / phases_);
    int32_t drop = index - halfTaps_ + 1;
    if (drop < 0) drop = 0;
    if (drop > historyFrames_) drop = historyFrames_;
    if (drop <= 0) return;
    const size_t kept = static_cast<size_t>(historyFrames_ - drop) * channels_;
    std::memmove(history_, history_ + static_cast<size_t>(drop) * channels_,
                 kept * sizeof(double));
    historyFrames_ -= drop;
    phaseAccumulator_ -= static_cast<int64_t>(drop) * phases_;
}

}  // namespace echotide
