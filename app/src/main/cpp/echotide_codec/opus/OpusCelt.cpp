#include "OpusCelt.h"

#include <cmath>
#include <cstring>
#if defined(__aarch64__) || defined(__ARM_NEON)
#include <arm_neon.h>
#endif

#include "../codec_common/CodecStatus.h"
#include "OpusPlc.h"
#include "OpusTables.h"

namespace echotide {
namespace {

using namespace opus_tables;

constexpr int32_t kBitRes = 3;
constexpr int32_t kMaxFineBits = 8;
constexpr int32_t kFineOffset = 21;
constexpr int32_t kQThetaOffset = 4;
constexpr int32_t kQThetaOffsetTwophase = 16;
constexpr int32_t kAllocSteps = 6;
constexpr int32_t kLogMaxPseudo = 6;
constexpr int32_t kCombFilterMinPeriod = 15;
constexpr float kPi = 3.14159265358979323846f;
constexpr float kSqrtHalf = 0.70710678f;

const uint8_t kSmallEnergyIcdf[3] = {2, 1, 0};

int32_t IntegerLog(uint32_t value) {
    int32_t result = 0;
    if (value & 0xFFFF0000u) { value >>= 16; result += 16; }
    if (value & 0x0000FF00u) { value >>= 8; result += 8; }
    if (value & 0x000000F0u) { value >>= 4; result += 4; }
    if (value & 0x0000000Cu) { value >>= 2; result += 2; }
    if (value & 0x00000002u) { result += 1; }
    return result + static_cast<int32_t>(value != 0);
}

int32_t FracMul16(int32_t a, int32_t b) {
    return (16384 + static_cast<int32_t>(static_cast<int16_t>(a)) *
                         static_cast<int32_t>(static_cast<int16_t>(b))) >> 15;
}

/** 逐位一致的 cos 近似：分配决策依赖它，不能换成浮点 cos */
int32_t BitexactCos(int32_t x) {
    const int32_t tmp = (4096 + x * x) >> 13;
    const int32_t x2 = (32767 - tmp) +
                       FracMul16(tmp, -7651 + FracMul16(tmp, 8277 + FracMul16(-626, tmp)));
    return 1 + x2;
}

int32_t BitexactLog2Tan(int32_t isin, int32_t icos) {
    const int32_t lc = IntegerLog(static_cast<uint32_t>(icos));
    const int32_t ls = IntegerLog(static_cast<uint32_t>(isin));
    icos <<= 15 - lc;
    isin <<= 15 - ls;
    return (ls - lc) * (1 << 11) + FracMul16(isin, FracMul16(isin, -2597) + 7932) -
           FracMul16(icos, FracMul16(icos, -2597) + 7932);
}

uint32_t LcgRand(uint32_t seed) { return 1664525u * seed + 1013904223u; }

uint32_t Isqrt32(uint32_t value) {
    if (value == 0) return 0;
    uint32_t result = 0;
    int32_t shift = (IntegerLog(value) - 1) >> 1;
    uint32_t bit = 1u << shift;
    do {
        const uint32_t trial = ((result << 1) + bit) << shift;
        if (trial <= value) {
            result += bit;
            value -= trial;
        }
        bit >>= 1;
        shift--;
    } while (shift >= 0);
    return result;
}

int32_t GetPulses(int32_t i) { return i < 8 ? i : (8 + (i & 7)) << ((i >> 3) - 1); }

int32_t LaplaceFreq1(uint32_t fs0, int32_t decay) {
    const uint32_t ft = 32768u - 32u - fs0;
    return static_cast<int32_t>(ft * static_cast<uint32_t>(16384 - decay) >> 15);
}

int32_t LaplaceDecode(OpusRangeDecoder& ec, uint32_t fs, int32_t decay) {
    int32_t value = 0;
    uint32_t fl = 0;
    const uint32_t fm = ec.decodeBinary(15);
    if (fm >= fs) {
        value++;
        fl = fs;
        fs = static_cast<uint32_t>(LaplaceFreq1(fs, decay)) + 1;
        while (fs > 1 && fm >= fl + 2 * fs) {
            fs *= 2;
            fl += fs;
            fs = static_cast<uint32_t>((fs - 2) * static_cast<uint32_t>(decay) >> 15) + 1;
            value++;
        }
        if (fs <= 1) {
            const int32_t di = static_cast<int32_t>((fm - fl) >> 1);
            value += di;
            fl += 2 * di;
        }
        if (fm < fl + fs) {
            value = -value;
        } else {
            fl += fs;
        }
    }
    ec.update(fl, fl + fs < 32768 ? fl + fs : 32768, 32768);
    return value;
}

void Haar1(float* x, int32_t n0, int32_t stride) {
    n0 >>= 1;
    for (int32_t i = 0; i < stride; ++i) {
        for (int32_t j = 0; j < n0; ++j) {
            const float a = kSqrtHalf * x[stride * 2 * j + i];
            const float b = kSqrtHalf * x[stride * (2 * j + 1) + i];
            x[stride * 2 * j + i] = a + b;
            x[stride * (2 * j + 1) + i] = a - b;
        }
    }
}

const int32_t kOrderTable[30] = {
    1,  0,
    3,  0,  2,  1,
    7,  0,  4,  3,  6,  1,  5,  2,
    15, 0,  8,  7,  12, 3,  11, 4,  14, 1,  9,  6,  13, 2,  10, 5,
};

void DeinterleaveHadamard(float* x, int32_t n0, int32_t stride, bool hadamard) {
    const int32_t n = n0 * stride;
    float tmp[256];
    if (hadamard) {
        const int32_t* order = kOrderTable + stride - 2;
        for (int32_t i = 0; i < stride; ++i) {
            for (int32_t j = 0; j < n0; ++j) tmp[order[i] * n0 + j] = x[j * stride + i];
        }
    } else {
        for (int32_t i = 0; i < stride; ++i) {
            for (int32_t j = 0; j < n0; ++j) tmp[i * n0 + j] = x[j * stride + i];
        }
    }
    std::memcpy(x, tmp, sizeof(float) * n);
}

void InterleaveHadamard(float* x, int32_t n0, int32_t stride, bool hadamard) {
    const int32_t n = n0 * stride;
    float tmp[256];
    if (hadamard) {
        const int32_t* order = kOrderTable + stride - 2;
        for (int32_t i = 0; i < stride; ++i) {
            for (int32_t j = 0; j < n0; ++j) tmp[j * stride + i] = x[order[i] * n0 + j];
        }
    } else {
        for (int32_t i = 0; i < stride; ++i) {
            for (int32_t j = 0; j < n0; ++j) tmp[j * stride + i] = x[i * n0 + j];
        }
    }
    std::memcpy(x, tmp, sizeof(float) * n);
}

void RenormaliseVector(float* x, int32_t n, float gain) {
    float energy = 1e-15f;
    for (int32_t i = 0; i < n; ++i) energy += x[i] * x[i];
    const float g = gain / std::sqrt(energy);
    for (int32_t i = 0; i < n; ++i) x[i] = g * x[i];
}

void ExpRotation1(float* x, int32_t len, int32_t stride, float c, float s) {
    float* pointer = x;
    for (int32_t i = 0; i < len - stride; ++i) {
        const float x1 = pointer[0];
        const float x2 = pointer[stride];
        pointer[stride] = c * x2 + s * x1;
        *pointer++ = c * x1 - s * x2;
    }
    pointer = &x[len - 2 * stride - 1];
    for (int32_t i = len - 2 * stride - 1; i >= 0; --i) {
        const float x1 = pointer[0];
        const float x2 = pointer[stride];
        pointer[stride] = c * x2 + s * x1;
        *pointer-- = c * x1 - s * x2;
    }
}

void ExpRotation(float* x, int32_t len, int32_t direction, int32_t stride, int32_t k,
                 int32_t spread) {
    static const int32_t kSpreadFactor[3] = {15, 10, 5};
    if (2 * k >= len || spread == 0) return;
    const int32_t factor = kSpreadFactor[spread - 1];
    const float gain = static_cast<float>(len) / static_cast<float>(len + factor * k);
    const float theta = 0.5f * gain * gain;
    const float c = std::cos(0.5f * kPi * theta);
    const float s = std::cos(0.5f * kPi * (1.0f - theta));
    int32_t stride2 = 0;
    if (len >= 8 * stride) {
        stride2 = 1;
        while ((stride2 * stride2 + stride2) * stride + (stride >> 2) < len) stride2++;
    }
    len /= stride;
    for (int32_t i = 0; i < stride; ++i) {
        if (direction < 0) {
            if (stride2) ExpRotation1(x + i * len, len, stride2, s, c);
            ExpRotation1(x + i * len, len, 1, c, s);
        } else {
            ExpRotation1(x + i * len, len, 1, c, -s);
            if (stride2) ExpRotation1(x + i * len, len, stride2, s, -c);
        }
    }
}

void NormaliseResidual(const int32_t* iy, float* x, int32_t n, float ryy, float gain) {
    const float g = gain / std::sqrt(ryy);
    int32_t i = 0;
#if defined(__aarch64__) || defined(__ARM_NEON)
    const float32x4_t gVec = vdupq_n_f32(g);
    for (; i + 4 <= n; i += 4) {
        const int32x4_t v = vld1q_s32(iy + i);
        const float32x4_t f = vcvtq_f32_s32(v);
        vst1q_f32(x + i, vmulq_f32(gVec, f));
    }
#endif
    for (; i < n; ++i) x[i] = g * static_cast<float>(iy[i]);
}

uint32_t ExtractCollapseMask(const int32_t* iy, int32_t n, int32_t blocks) {
    if (blocks <= 1) return 1;
    const int32_t n0 = n / blocks;
    uint32_t mask = 0;
    for (int32_t i = 0; i < blocks; ++i) {
        uint32_t tmp = 0;
        for (int32_t j = 0; j < n0; ++j) tmp |= static_cast<uint32_t>(iy[i * n0 + j] != 0);
        mask |= tmp << i;
    }
    return mask;
}

/** PVQ 组合数 U(n,k)（对 n、k 对称），查表避免逐行递推 */
uint32_t PvqU(int32_t a, int32_t b) {
    const int32_t m = a < b ? a : b;
    if (m <= 1) return m == 0 ? 0u : 1u;
    return kPvqU[kPvqUOffset[m] + (a > b ? a : b) - m];
}

/**
 * 由 PVQ 码字下标还原脉冲向量。
 * 脉冲多于维度时按行取 U(n,·)，反之按列取 U(·,n)；二维与一维收尾有闭式解。
 */
float Cwrsi(int32_t n, int32_t k, uint32_t index, int32_t* y) {
    float yy = 0.0f;
    int32_t j = 0;
    while (n > 2) {
        if (k >= n) {
            uint32_t p = PvqU(n, k + 1);
            const int32_t s = index >= p ? -1 : 0;
            index -= p & static_cast<uint32_t>(s);
            const int32_t k0 = k;
            if (PvqU(n, n) > index) {
                k = n;
                do p = PvqU(--k, n); while (p > index);
            } else {
                while ((p = PvqU(n, k)) > index) --k;
            }
            index -= p;
            const int32_t value = (k0 - k + s) ^ s;
            y[j++] = value;
            yy += static_cast<float>(value * value);
        } else {
            const uint32_t p = PvqU(k, n);
            const uint32_t q = PvqU(k + 1, n);
            if (p <= index && index < q) {
                index -= p;
                y[j++] = 0;
            } else {
                const int32_t s = index >= q ? -1 : 0;
                index -= q & static_cast<uint32_t>(s);
                const int32_t k0 = k;
                uint32_t t;
                do t = PvqU(--k, n); while (t > index);
                index -= t;
                const int32_t value = (k0 - k + s) ^ s;
                y[j++] = value;
                yy += static_cast<float>(value * value);
            }
        }
        --n;
    }
    // n == 2：U(2,k) = 2k+1，剩下一维由奇偶决定符号
    uint32_t p = static_cast<uint32_t>(2 * k + 1);
    const int32_t s = index >= p ? -1 : 0;
    index -= p & static_cast<uint32_t>(s);
    const int32_t k0 = k;
    k = static_cast<int32_t>((index + 1) >> 1);
    if (k) index -= static_cast<uint32_t>(2 * k - 1);
    int32_t value = (k0 - k + s) ^ s;
    y[j++] = value;
    yy += static_cast<float>(value * value);
    const int32_t s1 = -static_cast<int32_t>(index);
    value = (k + s1) ^ s1;
    y[j] = value;
    yy += static_cast<float>(value * value);
    return yy;
}

float DecodePulses(int32_t* y, int32_t n, int32_t k, OpusRangeDecoder& ec) {
    const uint32_t total = PvqU(n, k) + PvqU(n, k + 1);
    return Cwrsi(n, k, ec.decodeUint(total), y);
}

uint32_t AlgUnquant(float* x, int32_t n, int32_t k, int32_t spread, int32_t blocks,
                    OpusRangeDecoder& ec, float gain) {
    int32_t iy[256];
    const float ryy = DecodePulses(iy, n, k, ec);
    NormaliseResidual(iy, x, n, ryy, gain);
    ExpRotation(x, n, -1, blocks, k, spread);
    return ExtractCollapseMask(iy, n, blocks);
}

void CombFilterConst(float* y, float* x, int32_t t, int32_t n, float g0, float g1, float g2) {
    for (int32_t i = 0; i < n; ++i) {
        y[i] = x[i] + g0 * x[i - t] + g1 * (x[i - t + 1] + x[i - t - 1]) +
               g2 * (x[i - t + 2] + x[i - t - 2]);
    }
}

}  // namespace

OpusCeltDecoder::OpusCeltDecoder() { reset(2); }

void OpusCeltDecoder::reset(int32_t channels) {
    channels_ = channels;
    streamChannels_ = channels;
    start_ = 0;
    end_ = kBandCount;
    std::memset(oldBandE_, 0, sizeof(oldBandE_));
    std::memset(oldLogE_, 0, sizeof(oldLogE_));
    std::memset(oldLogE2_, 0, sizeof(oldLogE2_));
    std::memset(backgroundLogE_, 0, sizeof(backgroundLogE_));
    std::memset(decodeMem_, 0, sizeof(decodeMem_));
    std::memset(preemphMem_, 0, sizeof(preemphMem_));
    std::memset(x_, 0, sizeof(x_));
    std::memset(norm_, 0, sizeof(norm_));
    std::memset(collapseMasks_, 0, sizeof(collapseMasks_));
    for (int32_t i = 0; i < 2 * kBandCount; ++i) {
        oldLogE_[i] = oldLogE2_[i] = backgroundLogE_[i] = -28.0f;
    }
    postfilterPeriod_ = 0;
    postfilterPeriodOld_ = 0;
    postfilterGain_ = 0.0f;
    postfilterGainOld_ = 0.0f;
    postfilterTapset_ = 0;
    postfilterTapsetOld_ = 0;
    rng_ = 0;
    plcLossDuration_ = 0;
    plcPitchIndex_ = 0;
    plcPeriodic_ = false;
    plcSkipPeriodic_ = false;
    plcPrefilterAndFold_ = false;
    std::memset(plcLpc_, 0, sizeof(plcLpc_));
}

void OpusCeltDecoder::setEndBand(int32_t end) {
    if (end > 0 && end <= kBandCount) end_ = end;
}

void OpusCeltDecoder::decodeCoarseEnergy(int32_t start, int32_t end, bool intra,
                                         int32_t streamChannels, int32_t lm,
                                         OpusRangeDecoder& ec) {
    static const float kPred[4] = {29440.0f / 32768.0f, 26112.0f / 32768.0f,
                                   21248.0f / 32768.0f, 16384.0f / 32768.0f};
    static const float kBeta[4] = {30147.0f / 32768.0f, 22282.0f / 32768.0f,
                                   12124.0f / 32768.0f, 6554.0f / 32768.0f};
    const uint8_t* model = kEnergyProbModel[lm][intra ? 1 : 0];
    const float prediction = intra ? 0.0f : kPred[lm];
    const float decay = intra ? (4915.0f / 32768.0f) : kBeta[lm];
    float prev[2] = {0.0f, 0.0f};
    const int32_t budget = ec.storage() * 8;
    for (int32_t i = start; i < end; ++i) {
        for (int32_t c = 0; c < streamChannels; ++c) {
            const int32_t tell = ec.tell();
            int32_t qi;
            if (budget - tell >= 15) {
                const int32_t band = i < 20 ? i : 20;
                qi = LaplaceDecode(ec, static_cast<uint32_t>(model[2 * band] << 7),
                                   model[2 * band + 1] << 6);
            } else if (budget - tell >= 2) {
                qi = ec.decodeIcdf(kSmallEnergyIcdf, 2);
                qi = (qi >> 1) ^ -(qi & 1);
            } else if (budget - tell >= 1) {
                qi = -ec.decodeBitLogp(1);
            } else {
                qi = -1;
            }
            float* energy = &oldBandE_[c * kBandCount + i];
            *energy = *energy < -9.0f ? -9.0f : *energy;
            const float tmp = prediction * *energy + prev[c] + static_cast<float>(qi);
            *energy = tmp;
            prev[c] = prev[c] + static_cast<float>(qi) - decay * static_cast<float>(qi);
        }
    }
}

void OpusCeltDecoder::decodeTf(int32_t start, int32_t end, bool transient, int32_t* tfRes,
                               int32_t lm, OpusRangeDecoder& ec) {
    int32_t budget = ec.storage() * 8;
    int32_t tell = ec.tell();
    int32_t logp = transient ? 2 : 4;
    const bool reserve = lm > 0 && tell + logp + 1 <= budget;
    budget -= reserve ? 1 : 0;
    int32_t current = 0;
    bool changed = false;
    for (int32_t i = start; i < end; ++i) {
        if (tell + logp <= budget) {
            current ^= ec.decodeBitLogp(logp);
            tell = ec.tell();
            changed = changed || current != 0;
        }
        tfRes[i] = current;
        logp = transient ? 4 : 5;
    }
    int32_t tfSelect = 0;
    if (reserve &&
        kTfSelectTable[lm][4 * (transient ? 1 : 0) + 0 + (changed ? 1 : 0)] !=
            kTfSelectTable[lm][4 * (transient ? 1 : 0) + 2 + (changed ? 1 : 0)]) {
        tfSelect = ec.decodeBitLogp(1);
    }
    for (int32_t i = start; i < end; ++i) {
        tfRes[i] = kTfSelectTable[lm][4 * (transient ? 1 : 0) + 2 * tfSelect + tfRes[i]];
    }
}

void OpusCeltDecoder::decodeFineEnergy(int32_t start, int32_t end, const int32_t* fineQuant,
                                       int32_t streamChannels, OpusRangeDecoder& ec) {
    for (int32_t i = start; i < end; ++i) {
        if (fineQuant[i] <= 0) continue;
        for (int32_t c = 0; c < streamChannels; ++c) {
            const int32_t q2 = static_cast<int32_t>(ec.decodeRawBits(fineQuant[i]));
            const float offset = (static_cast<float>(q2) + 0.5f) *
                                     static_cast<float>(1 << (14 - fineQuant[i])) / 16384.0f -
                                 0.5f;
            oldBandE_[c * kBandCount + i] += offset;
        }
    }
}

void OpusCeltDecoder::decodeEnergyFinalise(int32_t start, int32_t end,
                                           const int32_t* fineQuant,
                                           const int32_t* finePriority, int32_t bitsLeft,
                                           int32_t streamChannels, OpusRangeDecoder& ec) {
    for (int32_t priority = 0; priority < 2; ++priority) {
        for (int32_t i = start; i < end && bitsLeft >= streamChannels; ++i) {
            if (fineQuant[i] >= kMaxFineBits || finePriority[i] != priority) continue;
            for (int32_t c = 0; c < streamChannels; ++c) {
                const int32_t q2 = static_cast<int32_t>(ec.decodeRawBits(1));
                const float offset = (static_cast<float>(q2) - 0.5f) *
                                     static_cast<float>(1 << (14 - fineQuant[i] - 1)) / 16384.0f;
                oldBandE_[c * kBandCount + i] += offset;
                bitsLeft--;
            }
        }
    }
}

void OpusCeltDecoder::initCaps(int32_t* cap, int32_t lm, int32_t channels) const {
    for (int32_t i = 0; i < kBandCount; ++i) {
        const int32_t n = (kEBands[i + 1] - kEBands[i]) << lm;
        cap[i] = (kCacheCaps[kBandCount * (2 * lm + channels - 1) + i] + 64) * channels * n >> 2;
    }
}

int32_t OpusCeltDecoder::bitsToPulses(int32_t band, int32_t lm, int32_t bits) const {
    const uint8_t* cache = kCacheBits + kCacheIndex[(lm + 1) * kBandCount + band];
    int32_t lo = 0;
    int32_t hi = cache[0];
    bits--;
    for (int32_t i = 0; i < kLogMaxPseudo; ++i) {
        const int32_t mid = (lo + hi + 1) >> 1;
        if (static_cast<int32_t>(cache[mid]) >= bits) {
            hi = mid;
        } else {
            lo = mid;
        }
    }
    if (bits - (lo == 0 ? -1 : static_cast<int32_t>(cache[lo])) <=
        static_cast<int32_t>(cache[hi]) - bits) {
        return lo;
    }
    return hi;
}

int32_t OpusCeltDecoder::pulsesToBits(int32_t band, int32_t lm, int32_t pulses) const {
    const uint8_t* cache = kCacheBits + kCacheIndex[(lm + 1) * kBandCount + band];
    return pulses == 0 ? 0 : static_cast<int32_t>(cache[pulses]) + 1;
}

int32_t OpusCeltDecoder::interpBitsToPulses(
        int32_t start, int32_t end, int32_t skipStart, const int32_t* bits1,
        const int32_t* bits2, const int32_t* thresh, const int32_t* cap, int32_t total,
        int32_t* balance, int32_t skipReserve, int32_t* intensity, int32_t intensityReserve,
        int32_t* dualStereo, int32_t dualReserve, int32_t* bits, int32_t* ebits,
        int32_t* finePriority, int32_t channels, int32_t lm, OpusRangeDecoder& ec) {
    const int32_t allocFloor = channels << kBitRes;
    const bool stereo = channels > 1;
    const int32_t logM = lm << kBitRes;
    int32_t lo = 0;
    int32_t hi = 1 << kAllocSteps;
    for (int32_t i = 0; i < kAllocSteps; ++i) {
        const int32_t mid = (lo + hi) >> 1;
        int32_t psum = 0;
        bool done = false;
        for (int32_t j = end; j-- > start;) {
            const int32_t tmp = bits1[j] + (mid * bits2[j] >> kAllocSteps);
            if (tmp >= thresh[j] || done) {
                done = true;
                psum += tmp < cap[j] ? tmp : cap[j];
            } else if (tmp >= allocFloor) {
                psum += allocFloor;
            }
        }
        if (psum > total) {
            hi = mid;
        } else {
            lo = mid;
        }
    }
    int32_t psum = 0;
    bool done = false;
    for (int32_t j = end; j-- > start;) {
        int32_t tmp = bits1[j] + (lo * bits2[j] >> kAllocSteps);
        if (tmp < thresh[j] && !done) {
            tmp = tmp >= allocFloor ? allocFloor : 0;
        } else {
            done = true;
        }
        tmp = tmp < cap[j] ? tmp : cap[j];
        bits[j] = tmp;
        psum += tmp;
    }

    int32_t codedBands;
    for (codedBands = end;; codedBands--) {
        const int32_t j = codedBands - 1;
        if (j <= skipStart) {
            total += skipReserve;
            break;
        }
        int32_t left = total - psum;
        const int32_t perCoeff = left / (kEBands[codedBands] - kEBands[start]);
        left -= (kEBands[codedBands] - kEBands[start]) * perCoeff;
        const int32_t rem = left - (kEBands[j] - kEBands[start]) > 0
                                    ? left - (kEBands[j] - kEBands[start])
                                    : 0;
        const int32_t bandWidth = kEBands[codedBands] - kEBands[j];
        int32_t bandBits = bits[j] + perCoeff * bandWidth + rem;
        const int32_t threshold = thresh[j] > (allocFloor + (1 << kBitRes))
                                          ? thresh[j]
                                          : (allocFloor + (1 << kBitRes));
        if (bandBits >= threshold) {
            if (ec.decodeBitLogp(1)) break;
            psum += 1 << kBitRes;
            bandBits -= 1 << kBitRes;
        }
        psum -= bits[j] + intensityReserve;
        if (intensityReserve > 0) intensityReserve = kLog2FracTable[j - start];
        psum += intensityReserve;
        if (bandBits >= allocFloor) {
            psum += allocFloor;
            bits[j] = allocFloor;
        } else {
            bits[j] = 0;
        }
    }

    if (intensityReserve > 0) {
        *intensity = start + static_cast<int32_t>(
                                 ec.decodeUint(static_cast<uint32_t>(codedBands + 1 - start)));
    } else {
        *intensity = 0;
    }
    if (*intensity <= start) {
        total += dualReserve;
        dualReserve = 0;
    }
    if (dualReserve > 0) {
        *dualStereo = ec.decodeBitLogp(1);
    } else {
        *dualStereo = 0;
    }

    int32_t left = total - psum;
    const int32_t perCoeff = left / (kEBands[codedBands] - kEBands[start]);
    left -= (kEBands[codedBands] - kEBands[start]) * perCoeff;
    for (int32_t j = start; j < codedBands; ++j) {
        bits[j] += perCoeff * (kEBands[j + 1] - kEBands[j]);
    }
    for (int32_t j = start; j < codedBands; ++j) {
        const int32_t width = kEBands[j + 1] - kEBands[j];
        const int32_t tmp = left < width ? left : width;
        bits[j] += tmp;
        left -= tmp;
    }

    int32_t balanceValue = 0;
    int32_t j = start;
    for (; j < codedBands; ++j) {
        const int32_t n0 = kEBands[j + 1] - kEBands[j];
        const int32_t n = n0 << lm;
        const int32_t bit = bits[j] + balanceValue;
        int32_t excess;
        if (n > 1) {
            excess = bit - cap[j] > 0 ? bit - cap[j] : 0;
            bits[j] = bit - excess;
            int32_t den = channels * n;
            if (channels == 2 && n > 2 && !*dualStereo && j < *intensity) den++;
            const int32_t ncLogN = den * (kLogN[j] + logM);
            int32_t offset = (ncLogN >> 1) - den * kFineOffset;
            if (n == 2) offset += den << kBitRes >> 2;
            if (bits[j] + offset < den * 2 << kBitRes) {
                offset += ncLogN >> 2;
            } else if (bits[j] + offset < den * 3 << kBitRes) {
                offset += ncLogN >> 3;
            }
            int32_t rounded = bits[j] + offset + (den << (kBitRes - 1));
            if (rounded < 0) rounded = 0;
            ebits[j] = rounded / den >> kBitRes;
            if (channels * ebits[j] > (bits[j] >> kBitRes)) {
                ebits[j] = bits[j] >> (stereo ? 1 : 0) >> kBitRes;
            }
            if (ebits[j] > kMaxFineBits) ebits[j] = kMaxFineBits;
            finePriority[j] = ebits[j] * (den << kBitRes) >= bits[j] + offset;
            bits[j] -= channels * ebits[j] << kBitRes;
        } else {
            excess = bit - (channels << kBitRes) > 0 ? bit - (channels << kBitRes) : 0;
            bits[j] = bit - excess;
            ebits[j] = 0;
            finePriority[j] = 1;
        }
        if (excess > 0) {
            int32_t extraFine = excess >> (stereo + kBitRes);
            if (extraFine > kMaxFineBits - ebits[j]) extraFine = kMaxFineBits - ebits[j];
            ebits[j] += extraFine;
            const int32_t extraBits = extraFine * channels << kBitRes;
            finePriority[j] = extraBits >= excess - balanceValue;
            excess -= extraBits;
        }
        balanceValue = excess;
    }
    *balance = balanceValue;
    for (; j < end; ++j) {
        ebits[j] = bits[j] >> (stereo ? 1 : 0) >> kBitRes;
        bits[j] = 0;
        finePriority[j] = ebits[j] < 1;
    }
    return codedBands;
}

int32_t OpusCeltDecoder::computeAllocation(int32_t start, int32_t end,
                                           const int32_t* offsets, const int32_t* cap,
                                           int32_t allocTrim, int32_t* intensity,
                                           int32_t* dualStereo, int32_t total,
                                           int32_t* balance, int32_t* pulses,
                                           int32_t* fineQuant, int32_t* finePriority,
                                           int32_t channels, int32_t lm,
                                           OpusRangeDecoder& ec) {
    total = total > 0 ? total : 0;
    int32_t skipStart = start;
    int32_t skipReserve = total >= 1 << kBitRes ? 1 << kBitRes : 0;
    total -= skipReserve;
    int32_t intensityReserve = 0;
    int32_t dualReserve = 0;
    if (channels == 2) {
        intensityReserve = kLog2FracTable[end - start];
        if (intensityReserve > total) {
            intensityReserve = 0;
        } else {
            total -= intensityReserve;
            dualReserve = total >= 1 << kBitRes ? 1 << kBitRes : 0;
            total -= dualReserve;
        }
    }
    for (int32_t j = start; j < end; ++j) {
        const int32_t width = kEBands[j + 1] - kEBands[j];
        const int32_t scaled = 3 * width << lm << kBitRes >> 4;
        thresh_[j] = (channels << kBitRes) > scaled ? (channels << kBitRes) : scaled;
        trimOffset_[j] = channels * width * (allocTrim - 5 - lm) * (end - j - 1) *
                         (1 << (lm + kBitRes)) >> 6;
        if ((width << lm) == 1) trimOffset_[j] -= channels << kBitRes;
    }
    int32_t lo = 1;
    int32_t hi = kQualitySteps - 1;
    do {
        const int32_t mid = (lo + hi) >> 1;
        int32_t psum = 0;
        bool done = false;
        for (int32_t j = end; j-- > start;) {
            const int32_t width = kEBands[j + 1] - kEBands[j];
            int32_t bitsj = channels * width * kAllocVectors[mid * kBandCount + j] << lm >> 2;
            if (bitsj > 0) bitsj = bitsj + trimOffset_[j] > 0 ? bitsj + trimOffset_[j] : 0;
            bitsj += offsets[j];
            if (bitsj >= thresh_[j] || done) {
                done = true;
                psum += bitsj < cap[j] ? bitsj : cap[j];
            } else if (bitsj >= channels << kBitRes) {
                psum += channels << kBitRes;
            }
        }
        if (psum > total) {
            hi = mid - 1;
        } else {
            lo = mid + 1;
        }
    } while (lo <= hi);
    hi = lo--;
    for (int32_t j = start; j < end; ++j) {
        const int32_t width = kEBands[j + 1] - kEBands[j];
        int32_t bits1 = channels * width * kAllocVectors[lo * kBandCount + j] << lm >> 2;
        int32_t bits2 = hi >= kQualitySteps
                                ? cap[j]
                                : channels * width * kAllocVectors[hi * kBandCount + j] << lm >> 2;
        if (bits1 > 0) bits1 = bits1 + trimOffset_[j] > 0 ? bits1 + trimOffset_[j] : 0;
        if (bits2 > 0) bits2 = bits2 + trimOffset_[j] > 0 ? bits2 + trimOffset_[j] : 0;
        if (lo > 0) bits1 += offsets[j];
        bits2 += offsets[j];
        if (offsets[j] > 0) skipStart = j;
        bits2 = bits2 - bits1 > 0 ? bits2 - bits1 : 0;
        bits1_[j] = bits1;
        bits2_[j] = bits2;
    }
    return interpBitsToPulses(start, end, skipStart, bits1_, bits2_, thresh_, cap, total,
                              balance, skipReserve, intensity, intensityReserve, dualStereo,
                              dualReserve, pulses, fineQuant, finePriority, channels, lm, ec);
}
void OpusCeltDecoder::computeTheta(BandContext* ctx, SplitContext* out, float* x, float* y,
                                   int32_t n, int32_t* b, int32_t blocks, int32_t blocks0,
                                   int32_t lm, bool stereo, uint32_t* fill) {
    const int32_t i = ctx->i;
    const int32_t pulseCap = kLogN[i] + lm * (1 << kBitRes);
    const int32_t offset =
            (pulseCap >> 1) - (stereo && n == 2 ? kQThetaOffsetTwophase : kQThetaOffset);
    int32_t n2 = 2 * n - 1;
    if (stereo && n == 2) n2--;
    int32_t qb = (*b + n2 * offset) / n2;
    const int32_t capLimit = *b - pulseCap - (4 << kBitRes);
    if (qb > capLimit) qb = capLimit;
    if (qb > (8 << kBitRes)) qb = 8 << kBitRes;
    static const int32_t kExp2[8] = {16384, 17866, 19483, 21247, 23170, 25267, 27554, 30048};
    int32_t qn;
    if (qb < (1 << kBitRes >> 1)) {
        qn = 1;
    } else {
        qn = kExp2[qb & 7] >> (14 - (qb >> kBitRes));
        qn = (qn + 1) >> 1 << 1;
    }
    if (stereo && i >= ctx->intensity) qn = 1;
    const int32_t tell = ctx->ec->tellFractional();
    int32_t itheta = 0;
    int32_t inv = 0;
    if (qn != 1) {
        if (stereo && n > 2) {
            const int32_t p0 = 3;
            const int32_t x0 = qn / 2;
            const int32_t ft = p0 * (x0 + 1) + x0;
            const int32_t fs =
                    static_cast<int32_t>(ctx->ec->decode(static_cast<uint32_t>(ft)));
            if (fs < (x0 + 1) * p0) {
                itheta = fs / p0;
            } else {
                itheta = x0 + 1 + (fs - (x0 + 1) * p0);
            }
            const int32_t fl = itheta <= x0 ? p0 * itheta : (itheta - 1 - x0) + (x0 + 1) * p0;
            const int32_t fh = itheta <= x0 ? p0 * (itheta + 1) : (itheta - x0) + (x0 + 1) * p0;
            ctx->ec->update(static_cast<uint32_t>(fl), static_cast<uint32_t>(fh),
                            static_cast<uint32_t>(ft));
        } else if (blocks0 > 1 || stereo) {
            itheta = static_cast<int32_t>(ctx->ec->decodeUint(static_cast<uint32_t>(qn + 1)));
        } else {
            const int32_t ft = ((qn >> 1) + 1) * ((qn >> 1) + 1);
            const int32_t fm =
                    static_cast<int32_t>(ctx->ec->decode(static_cast<uint32_t>(ft)));
            int32_t fs;
            int32_t fl;
            if (fm < ((qn >> 1) * ((qn >> 1) + 1) >> 1)) {
                itheta = static_cast<int32_t>(
                        (Isqrt32(static_cast<uint32_t>(8 * fm + 1)) - 1) >> 1);
                fs = itheta + 1;
                fl = itheta * (itheta + 1) >> 1;
            } else {
                itheta = static_cast<int32_t>(
                        (2 * (qn + 1) - Isqrt32(static_cast<uint32_t>(8 * (ft - fm - 1) + 1))) >> 1);
                fs = qn + 1 - itheta;
                fl = ft - ((qn + 1 - itheta) * (qn + 2 - itheta) >> 1);
            }
            ctx->ec->update(static_cast<uint32_t>(fl), static_cast<uint32_t>(fl + fs),
                            static_cast<uint32_t>(ft));
        }
        itheta = static_cast<int32_t>(static_cast<uint32_t>(itheta) * 16384u /
                                      static_cast<uint32_t>(qn));
    } else if (stereo) {
        if (*b > 2 << kBitRes && ctx->remainingBits > 2 << kBitRes) {
            inv = ctx->ec->decodeBitLogp(2);
        }
        if (ctx->disableInv) inv = 0;
        itheta = 0;
    }
    const int32_t qalloc = ctx->ec->tellFractional() - tell;
    *b -= qalloc;

    if (itheta == 0) {
        out->imid = 32767;
        out->iside = 0;
        *fill &= static_cast<uint32_t>((1 << blocks) - 1);
        out->delta = -16384;
    } else if (itheta == 16384) {
        out->imid = 0;
        out->iside = 32767;
        *fill &= static_cast<uint32_t>(((1 << blocks) - 1) << blocks);
        out->delta = 16384;
    } else {
        out->imid = BitexactCos(itheta);
        out->iside = BitexactCos(16384 - itheta);
        out->delta = FracMul16((n - 1) << 7, BitexactLog2Tan(out->iside, out->imid));
    }
    out->inv = inv;
    out->itheta = itheta;
    out->qalloc = qalloc;
}

uint32_t OpusCeltDecoder::decodeBandN1(BandContext* ctx, float* x, float* y,
                                       float* lowbandOut) {
    const bool stereo = y != nullptr;
    float* current = x;
    for (int32_t c = 0; c < 1 + static_cast<int32_t>(stereo); ++c) {
        int32_t sign = 0;
        if (ctx->remainingBits >= 1 << kBitRes) {
            sign = static_cast<int32_t>(ctx->ec->decodeRawBits(1));
            ctx->remainingBits -= 1 << kBitRes;
        }
        if (ctx->resynth) current[0] = sign ? -1.0f : 1.0f;
        current = y;
    }
    if (lowbandOut) lowbandOut[0] = x[0];
    return 1;
}

uint32_t OpusCeltDecoder::decodePartition(BandContext* ctx, float* x, int32_t n, int32_t b,
                                          int32_t blocks, float* lowband, int32_t lm,
                                          float gain, uint32_t fill) {
    const int32_t i = ctx->i;
    const uint8_t* cache = kCacheBits + kCacheIndex[(lm + 1) * kBandCount + i];
    if (lm != -1 && b > static_cast<int32_t>(cache[cache[0]]) + 12 && n > 2) {
        n >>= 1;
        float* y = x + n;
        lm -= 1;
        if (blocks == 1) fill = (fill & 1) | (fill << 1);
        const int32_t blocks0 = blocks;
        blocks = (blocks + 1) >> 1;
        SplitContext split;
        computeTheta(ctx, &split, x, y, n, &b, blocks, blocks0, lm, false, &fill);
        const float mid = (1.0f / 32768.0f) * static_cast<float>(split.imid);
        const float side = (1.0f / 32768.0f) * static_cast<float>(split.iside);
        int32_t delta = split.delta;
        if (blocks0 > 1 && (split.itheta & 0x3fff)) {
            if (split.itheta > 8192) {
                delta -= delta >> (4 - lm);
            } else {
                const int32_t adjusted = delta + (n << kBitRes >> (5 - lm));
                delta = adjusted < 0 ? adjusted : 0;
            }
        }
        int32_t mbits = (b - delta) / 2;
        if (mbits > b) mbits = b;
        if (mbits < 0) mbits = 0;
        int32_t sbits = b - mbits;
        ctx->remainingBits -= split.qalloc;
        float* nextLowband2 = lowband ? lowband + n : nullptr;
        int32_t rebalance = ctx->remainingBits;
        uint32_t cm;
        if (mbits >= sbits) {
            cm = decodePartition(ctx, x, n, mbits, blocks, lowband, lm, gain * mid, fill);
            rebalance = mbits - (rebalance - ctx->remainingBits);
            if (rebalance > 3 << kBitRes && split.itheta != 0) sbits += rebalance - (3 << kBitRes);
            cm |= decodePartition(ctx, y, n, sbits, blocks, nextLowband2, lm, gain * side,
                                  fill >> blocks) << (blocks0 >> 1);
        } else {
            cm = decodePartition(ctx, y, n, sbits, blocks, nextLowband2, lm, gain * side,
                                 fill >> blocks) << (blocks0 >> 1);
            rebalance = sbits - (rebalance - ctx->remainingBits);
            if (rebalance > 3 << kBitRes && split.itheta != 16384) {
                mbits += rebalance - (3 << kBitRes);
            }
            cm |= decodePartition(ctx, x, n, mbits, blocks, lowband, lm, gain * mid, fill);
        }
        return cm;
    }

    const int32_t q = bitsToPulses(i, lm, b);
    int32_t currentBits = pulsesToBits(i, lm, q);
    ctx->remainingBits -= currentBits;
    int32_t pulses = q;
    while (ctx->remainingBits < 0 && pulses > 0) {
        ctx->remainingBits += currentBits;
        pulses--;
        currentBits = pulsesToBits(i, lm, pulses);
        ctx->remainingBits -= currentBits;
    }
    if (pulses != 0) {
        const int32_t k = GetPulses(pulses);
        return AlgUnquant(x, n, k, ctx->spread, blocks, *ctx->ec, gain);
    }
    if (!ctx->resynth) return 0;
    const uint32_t cmMask = (1u << blocks) - 1;
    fill &= cmMask;
    if (!fill) {
        std::memset(x, 0, sizeof(float) * n);
        return 0;
    }
    if (lowband == nullptr) {
        for (int32_t j = 0; j < n; ++j) {
            ctx->seed = LcgRand(ctx->seed);
            x[j] = static_cast<float>(static_cast<int32_t>(ctx->seed) >> 20);
        }
        RenormaliseVector(x, n, gain);
        return cmMask;
    }
    for (int32_t j = 0; j < n; ++j) {
        ctx->seed = LcgRand(ctx->seed);
        const float noise = (ctx->seed & 0x8000) ? 1.0f / 256.0f : -1.0f / 256.0f;
        x[j] = lowband[j] + noise;
    }
    RenormaliseVector(x, n, gain);
    return fill;
}

uint32_t OpusCeltDecoder::decodeBand(BandContext* ctx, float* x, int32_t n, int32_t b,
                                     int32_t blocks, float* lowband, int32_t lm,
                                     float* lowbandOut, float gain, float* lowbandScratch,
                                     uint32_t fill) {
    const int32_t n0 = n;
    int32_t nB = n;
    int32_t nB0;
    int32_t blocks0 = blocks;
    int32_t timeDivide = 0;
    int32_t recombine = 0;
    const bool longBlocks = blocks0 == 1;

    nB /= blocks;
    if (n == 1) return decodeBandN1(ctx, x, nullptr, lowbandOut);
    int32_t tfChange = ctx->tfChange;
    if (tfChange > 0) recombine = tfChange;
    if (lowbandScratch && lowband &&
        (recombine || ((nB & 1) == 0 && tfChange < 0) || blocks0 > 1)) {
        std::memcpy(lowbandScratch, lowband, sizeof(float) * n);
        lowband = lowbandScratch;
    }
    static const uint8_t kBitInterleave[16] = {0, 1, 1, 1, 2, 3, 3, 3, 2, 3, 3, 3, 2, 3, 3, 3};
    for (int32_t k = 0; k < recombine; ++k) {
        if (lowband) Haar1(lowband, n >> k, 1 << k);
        fill = kBitInterleave[fill & 0xF] | (kBitInterleave[fill >> 4] << 2);
    }
    blocks >>= recombine;
    nB <<= recombine;
    while ((nB & 1) == 0 && tfChange < 0) {
        if (lowband) Haar1(lowband, nB, blocks);
        fill |= fill << blocks;
        blocks <<= 1;
        nB >>= 1;
        timeDivide++;
        tfChange++;
    }
    blocks0 = blocks;
    nB0 = nB;
    if (blocks0 > 1 && lowband) {
        DeinterleaveHadamard(lowband, nB >> recombine, blocks0 << recombine, longBlocks);
    }
    uint32_t cm = decodePartition(ctx, x, n, b, blocks, lowband, lm, gain, fill);

    if (ctx->resynth) {
        if (blocks0 > 1) InterleaveHadamard(x, nB >> recombine, blocks0 << recombine, longBlocks);
        nB = nB0;
        blocks = blocks0;
        for (int32_t k = 0; k < timeDivide; ++k) {
            blocks >>= 1;
            nB <<= 1;
            cm |= cm >> blocks;
            Haar1(x, nB, blocks);
        }
        static const uint8_t kBitDeinterleave[16] = {
                0x00, 0x03, 0x0C, 0x0F, 0x30, 0x33, 0x3C, 0x3F,
                0xC0, 0xC3, 0xCC, 0xCF, 0xF0, 0xF3, 0xFC, 0xFF};
        for (int32_t k = 0; k < recombine; ++k) {
            cm = kBitDeinterleave[cm];
            Haar1(x, n0 >> k, 1 << k);
        }
        blocks <<= recombine;
        if (lowbandOut) {
            const float scale = std::sqrt(static_cast<float>(n0));
            for (int32_t j = 0; j < n0; ++j) lowbandOut[j] = scale * x[j];
        }
        cm &= static_cast<uint32_t>((1 << blocks) - 1);
    }
    return cm;
}

void OpusCeltDecoder::stereoMerge(float* x, float* y, float mid, int32_t n) {
    float xp = 0.0f;
    float side = 0.0f;
    for (int32_t j = 0; j < n; ++j) {
        xp += x[j] * y[j];
        side += y[j] * y[j];
    }
    xp *= mid;
    const float el = mid * mid + side - 2.0f * xp;
    const float er = mid * mid + side + 2.0f * xp;
    if (er < 6e-4f || el < 6e-4f) {
        std::memcpy(y, x, sizeof(float) * n);
        return;
    }
    const float lgain = 1.0f / std::sqrt(el);
    const float rgain = 1.0f / std::sqrt(er);
    for (int32_t j = 0; j < n; ++j) {
        const float l = mid * x[j];
        const float r = y[j];
        x[j] = lgain * (l - r);
        y[j] = rgain * (l + r);
    }
}

uint32_t OpusCeltDecoder::decodeBandStereo(BandContext* ctx, float* x, float* y, int32_t n,
                                           int32_t b, int32_t blocks, float* lowband,
                                           int32_t lm, float* lowbandOut, float* lowbandScratch,
                                           uint32_t fill) {
    if (n == 1) return decodeBandN1(ctx, x, y, lowbandOut);
    const uint32_t origFill = fill;
    SplitContext split;
    computeTheta(ctx, &split, x, y, n, &b, blocks, blocks, lm, true, &fill);
    const float mid = (1.0f / 32768.0f) * static_cast<float>(split.imid);
    const float side = (1.0f / 32768.0f) * static_cast<float>(split.iside);
    int32_t delta = split.delta;
    const int32_t itheta = split.itheta;
    uint32_t cm;
    if (n == 2) {
        int32_t mbits = b;
        int32_t sbits = 0;
        if (itheta != 0 && itheta != 16384) sbits = 1 << kBitRes;
        mbits -= sbits;
        const bool swap = itheta > 8192;
        ctx->remainingBits -= split.qalloc + sbits;
        float* x2 = swap ? y : x;
        float* y2 = swap ? x : y;
        int32_t sign = 0;
        if (sbits != 0) sign = static_cast<int32_t>(ctx->ec->decodeRawBits(1));
        sign = 1 - 2 * sign;
        cm = decodeBand(ctx, x2, n, mbits, blocks, lowband, lm, lowbandOut, 1.0f,
                        lowbandScratch, origFill);
        y2[0] = -sign * x2[1];
        y2[1] = sign * x2[0];
        if (ctx->resynth) {
            x[0] *= mid;
            x[1] *= mid;
            y[0] *= side;
            y[1] *= side;
            const float tmp0 = x[0];
            x[0] = tmp0 - y[0];
            y[0] = tmp0 + y[0];
            const float tmp1 = x[1];
            x[1] = tmp1 - y[1];
            y[1] = tmp1 + y[1];
        }
    } else {
        int32_t mbits = (b - delta) / 2;
        if (mbits > b) mbits = b;
        if (mbits < 0) mbits = 0;
        int32_t sbits = b - mbits;
        ctx->remainingBits -= split.qalloc;
        int32_t rebalance = ctx->remainingBits;
        if (mbits >= sbits) {
            cm = decodeBand(ctx, x, n, mbits, blocks, lowband, lm, lowbandOut, 1.0f,
                            lowbandScratch, fill);
            rebalance = mbits - (rebalance - ctx->remainingBits);
            if (rebalance > 3 << kBitRes && itheta != 0) sbits += rebalance - (3 << kBitRes);
            cm |= decodeBand(ctx, y, n, sbits, blocks, nullptr, lm, nullptr, side, nullptr,
                             fill >> blocks);
        } else {
            cm = decodeBand(ctx, y, n, sbits, blocks, nullptr, lm, nullptr, side, nullptr,
                            fill >> blocks);
            rebalance = sbits - (rebalance - ctx->remainingBits);
            if (rebalance > 3 << kBitRes && itheta != 16384) mbits += rebalance - (3 << kBitRes);
            cm |= decodeBand(ctx, x, n, mbits, blocks, lowband, lm, lowbandOut, 1.0f,
                             lowbandScratch, fill);
        }
    }
    if (ctx->resynth) {
        if (n != 2) stereoMerge(x, y, mid, n);
        if (split.inv) {
            for (int32_t j = 0; j < n; ++j) y[j] = -y[j];
        }
    }
    return cm;
}

void OpusCeltDecoder::decodeAllBands(int32_t start, int32_t end, float* xAll, float* yAll,
                                     uint8_t* collapseMasks, const int32_t* pulses,
                                     int32_t shortBlocks, int32_t spread, int32_t dualStereo,
                                     int32_t intensity, const int32_t* tfRes,
                                     int32_t totalBits, int32_t balance, OpusRangeDecoder& ec,
                                     int32_t lm, int32_t codedBands) {
    const int32_t m = 1 << lm;
    int32_t blocks = shortBlocks ? m : 1;
    const int32_t normOffset = m * kEBands[start];
    const int32_t channels = yAll != nullptr ? 2 : 1;
    float* norm = norm_;
    float* norm2 = norm + m * kEBands[kBandCount - 1] - normOffset;
    float* lowbandScratch = xAll + m * kEBands[kBandCount - 1];
    int32_t lowbandOffset = 0;
    bool updateLowband = true;

    BandContext ctx;
    ctx.ec = &ec;
    ctx.intensity = intensity;
    ctx.spread = spread;
    ctx.resynth = true;
    ctx.disableInv = channels_ == 1;
    ctx.seed = rng_;

    for (int32_t i = start; i < end; ++i) {
        ctx.i = i;
        const bool last = i == end - 1;
        float* x = xAll + m * kEBands[i];
        float* y = yAll ? yAll + m * kEBands[i] : nullptr;
        const int32_t n = m * kEBands[i + 1] - m * kEBands[i];
        const int32_t tell = ec.tellFractional();
        if (i != start) balance -= tell;
        const int32_t remainingBits = totalBits - tell - 1;
        ctx.remainingBits = remainingBits;
        int32_t b;
        if (i <= codedBands - 1) {
            const int32_t divisor = codedBands - i < 3 ? codedBands - i : 3;
            const int32_t currentBalance = balance / divisor;
            int32_t candidate = remainingBits + 1;
            if (pulses[i] + currentBalance < candidate) candidate = pulses[i] + currentBalance;
            if (candidate > 16383) candidate = 16383;
            b = candidate < 0 ? 0 : candidate;
        } else {
            b = 0;
        }

        if ((m * kEBands[i] - n >= m * kEBands[start] || i == start + 1) &&
            (updateLowband || lowbandOffset == 0)) {
            lowbandOffset = i;
        }
        if (i == start + 1) {
            const int32_t n1 = m * (kEBands[start + 1] - kEBands[start]);
            const int32_t n2 = m * (kEBands[start + 2] - kEBands[start + 1]);
            std::memcpy(&norm[n1], &norm[2 * n1 - n2], sizeof(float) * (n2 - n1));
            if (dualStereo) std::memcpy(&norm2[n1], &norm2[2 * n1 - n2], sizeof(float) * (n2 - n1));
        }

        ctx.tfChange = tfRes[i];
        if (i >= kBandCount) {
            x = norm;
            y = yAll ? norm : nullptr;
            lowbandScratch = nullptr;
        }
        if (last) lowbandScratch = nullptr;

        int32_t effectiveLowband = -1;
        uint32_t xCm;
        uint32_t yCm;
        if (lowbandOffset != 0 && (spread != 3 || blocks > 1 || ctx.tfChange < 0)) {
            effectiveLowband = m * kEBands[lowbandOffset] - normOffset - n;
            if (effectiveLowband < 0) effectiveLowband = 0;
            int32_t foldStart = lowbandOffset;
            while (m * kEBands[--foldStart] > effectiveLowband + normOffset) {}
            int32_t foldEnd = lowbandOffset - 1;
            while (++foldEnd < i && m * kEBands[foldEnd] < effectiveLowband + normOffset + n) {}
            xCm = yCm = 0;
            int32_t fold = foldStart;
            do {
                xCm |= collapseMasks[fold * channels + 0];
                yCm |= collapseMasks[fold * channels + channels - 1];
            } while (++fold < foldEnd);
        } else {
            xCm = yCm = static_cast<uint32_t>((1 << blocks) - 1);
        }

        if (dualStereo && i == intensity) {
            dualStereo = 0;
            for (int32_t j = 0; j < m * kEBands[i] - normOffset; ++j) {
                norm[j] = 0.5f * (norm[j] + norm2[j]);
            }
        }
        if (dualStereo) {
            xCm = decodeBand(&ctx, x, n, b / 2, blocks,
                             effectiveLowband != -1 ? norm + effectiveLowband : nullptr, lm,
                             last ? nullptr : norm + m * kEBands[i] - normOffset, 1.0f,
                             lowbandScratch, xCm);
            yCm = decodeBand(&ctx, y, n, b / 2, blocks,
                             effectiveLowband != -1 ? norm2 + effectiveLowband : nullptr, lm,
                             last ? nullptr : norm2 + m * kEBands[i] - normOffset, 1.0f,
                             lowbandScratch, yCm);
        } else if (y != nullptr) {
            xCm = decodeBandStereo(
                    &ctx, x, y, n, b, blocks,
                    effectiveLowband != -1 ? norm + effectiveLowband : nullptr, lm,
                    last ? nullptr : norm + m * kEBands[i] - normOffset, lowbandScratch,
                    xCm | yCm);
            yCm = xCm;
        } else {
            xCm = decodeBand(&ctx, x, n, b, blocks,
                             effectiveLowband != -1 ? norm + effectiveLowband : nullptr, lm,
                             last ? nullptr : norm + m * kEBands[i] - normOffset, 1.0f,
                             lowbandScratch, xCm | yCm);
            yCm = xCm;
        }
        collapseMasks[i * channels + 0] = static_cast<uint8_t>(xCm);
        collapseMasks[i * channels + channels - 1] = static_cast<uint8_t>(yCm);
        balance += pulses[i] + tell;
        updateLowband = b > (n << kBitRes);
    }
    rng_ = ctx.seed;
}

void OpusCeltDecoder::antiCollapse(float* xAll, const uint8_t* collapseMasks, int32_t lm,
                                   int32_t channels, int32_t size, int32_t start, int32_t end,
                                   const float* logE, const float* prev1LogE,
                                   const float* prev2LogE, const int32_t* pulses,
                                   uint32_t seed) {
    for (int32_t i = start; i < end; ++i) {
        const int32_t n0 = kEBands[i + 1] - kEBands[i];
        const int32_t depth = (1 + pulses[i]) / n0 >> lm;
        const float thresh = 0.5f * std::exp2(-0.125f * static_cast<float>(depth));
        const float sqrt1 = 1.0f / std::sqrt(static_cast<float>(n0 << lm));
        for (int32_t c = 0; c < channels; ++c) {
            float prev1 = prev1LogE[c * kBandCount + i];
            float prev2 = prev2LogE[c * kBandCount + i];
            if (channels == 1) {
                prev1 = prev1 > prev1LogE[kBandCount + i] ? prev1 : prev1LogE[kBandCount + i];
                prev2 = prev2 > prev2LogE[kBandCount + i] ? prev2 : prev2LogE[kBandCount + i];
            }
            const float minimum = prev1 < prev2 ? prev1 : prev2;
            float ediff = logE[c * kBandCount + i] - minimum;
            if (ediff < 0.0f) ediff = 0.0f;
            float r = 2.0f * std::exp2(-ediff);
            if (lm == 3) r *= 1.41421356f;
            r = thresh < r ? thresh : r;
            r *= sqrt1;
            float* x = xAll + c * size + (kEBands[i] << lm);
            bool renormalise = false;
            for (int32_t k = 0; k < 1 << lm; ++k) {
                if (!(collapseMasks[i * channels + c] & (1u << k))) {
                    for (int32_t j = 0; j < n0; ++j) {
                        seed = LcgRand(seed);
                        x[(j << lm) + k] = (seed & 0x8000) ? r : -r;
                    }
                    renormalise = true;
                }
            }
            if (renormalise) RenormaliseVector(x, n0 << lm, 1.0f);
        }
    }
}

void OpusCeltDecoder::denormaliseBands(const float* x, float* freq, const float* bandLogE,
                                       int32_t start, int32_t end, int32_t m,
                                       bool silence) const {
    const int32_t n = m * 120;
    int32_t bound = m * kEBands[end];
    if (silence) {
        bound = 0;
        start = 0;
        end = 0;
    }
    float* f = freq;
    const float* source = x + m * kEBands[start];
    for (int32_t i = 0; i < m * kEBands[start]; ++i) *f++ = 0.0f;
    for (int32_t i = start; i < end; ++i) {
        int32_t j = m * kEBands[i];
        const int32_t bandEnd = m * kEBands[i + 1];
        float lg = bandLogE[i] + kEMeans[i];
        if (lg > 32.0f) lg = 32.0f;
        const float gain = std::exp2(lg);
        do {
            *f++ = *source++ * gain;
        } while (++j < bandEnd);
    }
    for (int32_t i = bound; i < n; ++i) freq[i] = 0.0f;
}

void OpusCeltDecoder::synthesise(const float* x, float* outSyn[2], const float* oldBandE,
                                 int32_t start, int32_t effEnd, int32_t channels,
                                 int32_t outputChannels, bool transient, int32_t lm,
                                 bool silence) {
    const int32_t m = 1 << lm;
    const int32_t n = 120 << lm;
    int32_t blocks;
    int32_t nb;
    int32_t shift;
    if (transient) {
        blocks = m;
        nb = 120;
        shift = 3;
    } else {
        blocks = 1;
        nb = n;
        shift = 3 - lm;
    }

    if (outputChannels == 2 && channels == 1) {
        denormaliseBands(x, freq_, oldBandE, start, effEnd, m, silence);
        float* copy = outSyn[1] + OpusMdct::kOverlap / 2;
        std::memcpy(copy, freq_, sizeof(float) * n);
        for (int32_t b = 0; b < blocks; ++b) {
            mdct_.backward(&copy[b], outSyn[0] + nb * b, shift, blocks);
        }
        for (int32_t b = 0; b < blocks; ++b) {
            mdct_.backward(&freq_[b], outSyn[1] + nb * b, shift, blocks);
        }
    } else if (outputChannels == 1 && channels == 2) {
        float* copy = outSyn[0] + OpusMdct::kOverlap / 2;
        denormaliseBands(x, freq_, oldBandE, start, effEnd, m, silence);
        denormaliseBands(x + n, copy, oldBandE + kBandCount, start, effEnd, m, silence);
        for (int32_t i = 0; i < n; ++i) freq_[i] = 0.5f * freq_[i] + 0.5f * copy[i];
        for (int32_t b = 0; b < blocks; ++b) {
            mdct_.backward(&freq_[b], outSyn[0] + nb * b, shift, blocks);
        }
    } else {
        for (int32_t c = 0; c < outputChannels; ++c) {
            denormaliseBands(x + c * n, freq_, oldBandE + c * kBandCount, start, effEnd, m,
                             silence);
            for (int32_t b = 0; b < blocks; ++b) {
                mdct_.backward(&freq_[b], outSyn[c] + nb * b, shift, blocks);
            }
        }
    }
}

void OpusCeltDecoder::combFilter(float* y, float* x, int32_t t0, int32_t t1, int32_t n,
                                 float g0, float g1, int32_t tapset0, int32_t tapset1,
                                 const float* window, int32_t overlap) {
    static const float kGains[3][3] = {
            {0.3066406250f, 0.2170410156f, 0.1296386719f},
            {0.4638671875f, 0.2680664062f, 0.0f},
            {0.7998046875f, 0.1000976562f, 0.0f}};
    if (g0 == 0.0f && g1 == 0.0f) {
        if (x != y) std::memmove(y, x, sizeof(float) * n);
        return;
    }
    t0 = t0 > kCombFilterMinPeriod ? t0 : kCombFilterMinPeriod;
    t1 = t1 > kCombFilterMinPeriod ? t1 : kCombFilterMinPeriod;
    const float g00 = g0 * kGains[tapset0][0];
    const float g01 = g0 * kGains[tapset0][1];
    const float g02 = g0 * kGains[tapset0][2];
    const float g10 = g1 * kGains[tapset1][0];
    const float g11 = g1 * kGains[tapset1][1];
    const float g12 = g1 * kGains[tapset1][2];
    float x1 = x[-t1 + 1];
    float x2 = x[-t1];
    float x3 = x[-t1 - 1];
    float x4 = x[-t1 - 2];
    if (g0 == g1 && t0 == t1 && tapset0 == tapset1) overlap = 0;
    int32_t i;
    for (i = 0; i < overlap; ++i) {
        const float x0 = x[i - t1 + 2];
        const float f = window[i] * window[i];
        y[i] = x[i] + (1.0f - f) * g00 * x[i - t0] +
               (1.0f - f) * g01 * (x[i - t0 + 1] + x[i - t0 - 1]) +
               (1.0f - f) * g02 * (x[i - t0 + 2] + x[i - t0 - 2]) +
               f * g10 * x2 + f * g11 * (x1 + x3) + f * g12 * (x0 + x4);
        x4 = x3;
        x3 = x2;
        x2 = x1;
        x1 = x0;
    }
    if (g1 == 0.0f) {
        if (x != y) std::memmove(y + overlap, x + overlap, sizeof(float) * (n - overlap));
        return;
    }
    CombFilterConst(y + i, x + i, t1, n - i, g10, g11, g12);
}

void OpusCeltDecoder::deemphasis(float* in[2], float* pcm, int32_t n, int32_t outputChannels,
                                 int32_t streamChannels) {
    (void) streamChannels;
    for (int32_t c = 0; c < outputChannels; ++c) {
        float memory = preemphMem_[c];
        float* source = in[c];
        for (int32_t j = 0; j < n; ++j) {
            const float tmp = source[j] + 1e-30f + memory;
            memory = kPreEmphasis * tmp;
            pcm[j * outputChannels + c] = tmp * (1.0f / 32768.0f);
        }
        preemphMem_[c] = memory;
    }
}

int32_t OpusCeltDecoder::decode(const uint8_t* data, int32_t length, int32_t frameSamples,
                                float* pcm) {
    if (frameSamples < 120 || frameSamples > 960) return kHeaderOutOfRange;
    int32_t lm = 0;
    while (lm <= 3 && (120 << lm) != frameSamples) lm++;
    if (lm > 3) return kHeaderOutOfRange;
    const int32_t channels = channels_;
    const int32_t n = frameSamples;
    float* outSyn[2];
    for (int32_t c = 0; c < channels; ++c) {
        outSyn[c] = decodeMem_[c] + kDecodeMemSize - kOverlap - n;
    }

    if (data == nullptr || length <= 1) {
        // 空帧按丢包隐藏处理：时间轴照常推进，用历史外推代替静音
        return conceal(frameSamples, pcm);
    }

    OpusRangeDecoder ec(data, length);
    const int32_t result = decodeInternal(data, length, frameSamples, &ec, pcm);
    return result;
}

int32_t OpusCeltDecoder::decodeWith(OpusRangeDecoder& ec, int32_t length,
                                    int32_t frameSamples, float* pcm) {
    if (frameSamples < 120 || frameSamples > 960) return kHeaderOutOfRange;
    return decodeInternal(nullptr, length, frameSamples, &ec, pcm);
}

int32_t OpusCeltDecoder::decodeInternal(const uint8_t* data, int32_t length,
                                        int32_t frameSamples, OpusRangeDecoder* ec,
                                        float* pcm) {
    (void) data;
    const int32_t lm = [frameSamples] {
        int32_t value = 0;
        while (value <= 3 && (120 << value) != frameSamples) value++;
        return value;
    }();
    const int32_t m = 1 << lm;
    const int32_t n = frameSamples;
    const int32_t cc = channels_;
    const int32_t c = streamChannels_;
    const int32_t channels = c;
    float* outSyn[2];
    for (int32_t ch = 0; ch < cc; ++ch) {
        outSyn[ch] = decodeMem_[ch] + kDecodeMemSize - kOverlap - n;
    }

    if (c == 1) {
        for (int32_t i = 0; i < kBandCount; ++i) {
            if (oldBandE_[kBandCount + i] > oldBandE_[i]) oldBandE_[i] = oldBandE_[kBandCount + i];
        }
    }

    // 连续收到两个正常包才重新允许基音 PLC；上一段丢包时保持噪声外推
    const int32_t lossDuration = plcLossDuration_;
    if (lossDuration == 0) plcSkipPeriodic_ = false;

    const int32_t totalBits = length * 8;
    int32_t tell = ec->tell();
    bool silence = false;
    if (tell >= totalBits) {
        silence = true;
    } else if (tell == 1) {
        silence = ec->decodeBitLogp(15) != 0;
    }
    if (silence) {
        ec->forceTell(totalBits);
        tell = totalBits;
    }

    float postfilterGain = 0.0f;
    int32_t postfilterPitch = 0;
    int32_t postfilterTapset = 0;
    if (start_ == 0 && tell + 16 <= totalBits) {
        if (ec->decodeBitLogp(1)) {
            const int32_t octave = static_cast<int32_t>(ec->decodeUint(6));
            postfilterPitch = (16 << octave) + static_cast<int32_t>(
                    ec->decodeRawBits(4 + octave)) - 1;
            const int32_t qg = static_cast<int32_t>(ec->decodeRawBits(3));
            if (ec->tell() + 2 <= totalBits) {
                postfilterTapset = ec->decodeIcdf(kTapsetIcdf, 2);
            }
            postfilterGain = 0.09375f * static_cast<float>(qg + 1);
        }
        tell = ec->tell();
    }

    bool transient = false;
    if (lm > 0 && tell + 3 <= totalBits) {
        transient = ec->decodeBitLogp(3) != 0;
        tell = ec->tell();
    }
    const bool intra = tell + 3 <= totalBits ? ec->decodeBitLogp(3) != 0 : false;

    // 从丢包恢复时把能量预测压到安全范围，避免旧包络把能量推回高位
    if (!intra && lossDuration != 0) {
        const int32_t missing = (lossDuration >> lm) < 10 ? (lossDuration >> lm) : 10;
        const float safety = lm == 0 ? 1.5f : (lm == 1 ? 0.5f : 0.0f);
        for (int32_t ch = 0; ch < 2; ++ch) {
            for (int32_t i = start_; i < end_; ++i) {
                const int32_t index = ch * kBandCount + i;
                const float recent =
                        oldLogE_[index] > oldLogE2_[index] ? oldLogE_[index] : oldLogE2_[index];
                if (oldBandE_[index] < recent) {
                    // 能量本来就在下降：顺着斜率继续降，但每帧不超过 2 dB
                    const float e0 = oldBandE_[index];
                    float slope = oldLogE_[index] - e0 > 0.5f * (oldLogE2_[index] - e0)
                                          ? oldLogE_[index] - e0
                                          : 0.5f * (oldLogE2_[index] - e0);
                    if (slope > 2.0f) slope = 2.0f;
                    if (slope < 0.0f) slope = 0.0f;
                    oldBandE_[index] -= static_cast<float>(1 + missing) * slope;
                    if (oldBandE_[index] < -20.0f) oldBandE_[index] = -20.0f;
                } else {
                    // 否则取最近若干帧的最小值
                    float lowest = oldLogE_[index] < oldLogE2_[index] ? oldLogE_[index]
                                                                     : oldLogE2_[index];
                    if (oldBandE_[index] < lowest) lowest = oldBandE_[index];
                    oldBandE_[index] = lowest;
                }
                // 帧越短本底波动越自然，统一再压一点
                oldBandE_[index] -= safety;
            }
        }
    }

    decodeCoarseEnergy(start_, end_, intra, channels, lm, *ec);
    decodeTf(start_, end_, transient, tfRes_, lm, *ec);

    tell = ec->tell();
    int32_t spread = 2;
    if (tell + 4 <= totalBits) spread = ec->decodeIcdf(kSpreadIcdf, 5);

    initCaps(cap_, lm, channels);

    int32_t dynallocLogp = 6;
    int32_t totalBitsFractional = totalBits << 3;
    int32_t tellFractional = ec->tellFractional();
    for (int32_t i = start_; i < end_; ++i) {
        const int32_t width = channels * (kEBands[i + 1] - kEBands[i]) << lm;
        int32_t quanta = width << 3;
        const int32_t minimum = 6 << 3 > width ? 6 << 3 : width;
        if (quanta > minimum) quanta = minimum;
        int32_t loopLogp = dynallocLogp;
        int32_t boost = 0;
        while (tellFractional + (loopLogp << 3) < totalBitsFractional && boost < cap_[i]) {
            const int32_t flag = ec->decodeBitLogp(loopLogp);
            tellFractional = ec->tellFractional();
            if (!flag) break;
            boost += quanta;
            totalBitsFractional -= quanta;
            loopLogp = 1;
        }
        offsets_[i] = boost;
        if (boost > 0) dynallocLogp = dynallocLogp - 1 > 2 ? dynallocLogp - 1 : 2;
    }

    const int32_t allocTrim =
            tellFractional + (6 << 3) <= totalBitsFractional ? ec->decodeIcdf(kTrimIcdf, 7) : 5;

    int32_t bits = (totalBits << 3) - ec->tellFractional() - 1;
    const int32_t antiCollapseReserve =
            transient && lm >= 2 && bits >= ((lm + 2) << 3) ? (1 << 3) : 0;
    bits -= antiCollapseReserve;

    int32_t intensity = 0;
    int32_t dualStereo = 0;
    int32_t balance = 0;
    const int32_t codedBands = computeAllocation(
            start_, end_, offsets_, cap_, allocTrim, &intensity, &dualStereo, bits, &balance,
            pulses_, fineQuant_, finePriority_, channels, lm, *ec);

    decodeFineEnergy(start_, end_, fineQuant_, channels, *ec);

    for (int32_t ch = 0; ch < cc; ++ch) {
        std::memmove(decodeMem_[ch], decodeMem_[ch] + n,
                     sizeof(float) * (kDecodeMemSize - n));
    }

    std::memset(x_, 0, sizeof(float) * channels * n);
    decodeAllBands(start_, end_, x_, channels == 2 ? x_ + n : nullptr, collapseMasks_, pulses_,
                   transient ? m : 0, spread, dualStereo, intensity, tfRes_,
                   length * 8 * (1 << kBitRes) - antiCollapseReserve, balance, *ec, lm,
                   codedBands);

    int32_t antiCollapseOn = 0;
    if (antiCollapseReserve > 0) antiCollapseOn = static_cast<int32_t>(ec->decodeRawBits(1));

    decodeEnergyFinalise(start_, end_, fineQuant_, finePriority_, length * 8 - ec->tell(),
                         channels, *ec);

    if (antiCollapseOn) {
        antiCollapse(x_, collapseMasks_, lm, channels, n, start_, end_, oldBandE_, oldLogE_,
                     oldLogE2_, pulses_, rng_);
    }

    if (silence) {
        for (int32_t i = 0; i < channels * kBandCount; ++i) oldBandE_[i] = -28.0f;
    }

    const int32_t effEnd = end_ < kBandCount ? end_ : kBandCount;
    if (plcPrefilterAndFold_) prefilterAndFold(n);
    synthesise(x_, outSyn, oldBandE_, start_, effEnd, channels, cc, transient, lm, silence);

    for (int32_t ch = 0; ch < cc; ++ch) {
        postfilterPeriod_ = postfilterPeriod_ > kCombFilterMinPeriod ? postfilterPeriod_
                                                                    : kCombFilterMinPeriod;
        postfilterPeriodOld_ = postfilterPeriodOld_ > kCombFilterMinPeriod
                                       ? postfilterPeriodOld_
                                       : kCombFilterMinPeriod;
        combFilter(outSyn[ch], outSyn[ch], postfilterPeriodOld_, postfilterPeriod_, 120,
                   postfilterGainOld_, postfilterGain_, postfilterTapsetOld_,
                   postfilterTapset_, kWindow, OpusMdct::kOverlap);
        if (lm != 0) {
            combFilter(outSyn[ch] + 120, outSyn[ch] + 120, postfilterPeriod_, postfilterPitch,
                       n - 120, postfilterGain_, postfilterGain, postfilterTapset_,
                       postfilterTapset, kWindow, OpusMdct::kOverlap);
        }
    }
    postfilterPeriodOld_ = postfilterPeriod_;
    postfilterGainOld_ = postfilterGain_;
    postfilterTapsetOld_ = postfilterTapset_;
    postfilterPeriod_ = postfilterPitch;
    postfilterGain_ = postfilterGain;
    postfilterTapset_ = postfilterTapset;
    if (lm != 0) {
        postfilterPeriodOld_ = postfilterPeriod_;
        postfilterGainOld_ = postfilterGain_;
        postfilterTapsetOld_ = postfilterTapset_;
    }

    if (channels == 1) {
        std::memcpy(&oldBandE_[kBandCount], oldBandE_, sizeof(float) * kBandCount);
    }

    if (!transient) {
        std::memcpy(oldLogE2_, oldLogE_, sizeof(oldLogE_));
        std::memcpy(oldLogE_, oldBandE_, sizeof(oldBandE_));
    } else {
        for (int32_t i = 0; i < 2 * kBandCount; ++i) {
            if (oldBandE_[i] < oldLogE_[i]) oldLogE_[i] = oldBandE_[i];
        }
    }
    // 噪声地板平时只允许每秒升 2.4 dB；DTX 段丢了多少帧就一次补多少
    {
        const int32_t window = lossDuration + m < 160 ? lossDuration + m : 160;
        const float increase = static_cast<float>(window) * 0.001f;
        for (int32_t i = 0; i < 2 * kBandCount; ++i) {
            const float raised = backgroundLogE_[i] + increase;
            backgroundLogE_[i] = raised < oldBandE_[i] ? raised : oldBandE_[i];
        }
    }

    for (int32_t ch = 0; ch < 2; ++ch) {
        for (int32_t i = 0; i < start_; ++i) {
            oldBandE_[ch * kBandCount + i] = 0.0f;
            oldLogE_[ch * kBandCount + i] = oldLogE2_[ch * kBandCount + i] = -28.0f;
        }
        for (int32_t i = end_; i < kBandCount; ++i) {
            oldBandE_[ch * kBandCount + i] = 0.0f;
            oldLogE_[ch * kBandCount + i] = oldLogE2_[ch * kBandCount + i] = -28.0f;
        }
    }

    rng_ = ec->range();
    deemphasis(outSyn, pcm, n, cc, channels);
    if (ec->failed() || ec->tell() > 8 * length) return kStreamTruncated;
    // 正常解出一帧，丢包历史归零，下一段丢包重新搜索基音
    plcLossDuration_ = 0;
    plcPeriodic_ = false;
    plcPrefilterAndFold_ = false;
    return frameSamples;
}

int32_t OpusCeltDecoder::conceal(int32_t frameSamples, float* pcm) {
    // 与 libopus 的 celt_decode_lost() 对应。前 40 ms 且从全带起点开始时按基音周期外推，
    // 其余情况（首帧即丢、连续丢太久、Hybrid 的 CELT 段）用噪声填充。
    if (frameSamples < 120 || frameSamples > 960) return kHeaderOutOfRange;
    int32_t lm = 0;
    while (lm <= 3 && (120 << lm) != frameSamples) lm++;
    if (lm > 3) return kHeaderOutOfRange;
    const int32_t n = frameSamples;
    const int32_t channels = channels_;
    const int32_t cc = streamChannels_;
    // 先清零：外推分支可能因历史不足而什么都不写，输出不能带出未初始化内存
    for (int32_t i = 0; i < n * channels; ++i) pcm[i] = 0.0f;
    float* outSyn[2];
    for (int32_t ch = 0; ch < channels; ++ch) {
        outSyn[ch] = decodeMem_[ch] + kDecodeMemSize - kOverlap - n;
    }

    const bool noise = plcLossDuration_ >= 40 || start_ != 0 || plcSkipPeriodic_;
    if (noise) {
        // 噪声填充：能量包络逐帧衰减，谱形用一条伪随机序列重建
        for (int32_t ch = 0; ch < channels; ++ch) {
            std::memmove(decodeMem_[ch], decodeMem_[ch] + n,
                         sizeof(float) * (kDecodeMemSize - n));
        }
        if (plcPrefilterAndFold_) prefilterAndFold(n);
        const float decay = plcLossDuration_ == 0 ? 1.5f : 0.5f;
        for (int32_t ch = 0; ch < cc; ++ch) {
            for (int32_t band = start_; band < end_; ++band) {
                const int32_t index = ch * kBandCount + band;
                float energy = oldBandE_[index] - decay;
                if (energy < backgroundLogE_[index]) energy = backgroundLogE_[index];
                if (energy < -28.0f) energy = -28.0f;
                oldBandE_[index] = energy;
            }
        }
        uint32_t seed = rng_;
        for (int32_t ch = 0; ch < cc; ++ch) {
            for (int32_t band = start_; band < end_; ++band) {
                const int32_t offset = ch * n + (kEBands[band] << lm);
                const int32_t width = (kEBands[band + 1] - kEBands[band]) << lm;
                float norm = 0.0f;
                for (int32_t j = 0; j < width; ++j) {
                    seed = seed * 196314165u + 907633515u;
                    const float value = static_cast<float>(static_cast<int32_t>(seed) >> 20);
                    x_[offset + j] = value;
                    norm += value * value;
                }
                const float scale = norm > 0.0f ? 1.0f / std::sqrt(norm) : 0.0f;
                for (int32_t j = 0; j < width; ++j) x_[offset + j] *= scale;
            }
        }
        rng_ = seed;
        synthesise(x_, outSyn, oldBandE_, start_, end_, cc, channels, false, lm, false);
        // 后置滤波沿用上一帧参数
        for (int32_t ch = 0; ch < channels; ++ch) {
            if (postfilterPeriod_ < kCombFilterMinPeriod) postfilterPeriod_ = kCombFilterMinPeriod;
            if (postfilterPeriodOld_ < kCombFilterMinPeriod) {
                postfilterPeriodOld_ = kCombFilterMinPeriod;
            }
            const int32_t half = n >> 1;
            combFilter(outSyn[ch], outSyn[ch], postfilterPeriodOld_, postfilterPeriod_, half,
                       postfilterGainOld_, postfilterGain_, postfilterTapsetOld_,
                       postfilterTapset_, opus_tables::kWindow, kOverlap);
            combFilter(outSyn[ch] + half, outSyn[ch] + half, postfilterPeriod_, postfilterPeriod_,
                       n - half, postfilterGain_, postfilterGain_, postfilterTapset_,
                       postfilterTapset_, opus_tables::kWindow, kOverlap);
        }
        postfilterPeriodOld_ = postfilterPeriod_;
        postfilterGainOld_ = postfilterGain_;
        postfilterTapsetOld_ = postfilterTapset_;
        plcPrefilterAndFold_ = false;
        // 噪声外推之后必须先连续收到两个正常包，才回到基音外推
        plcSkipPeriodic_ = true;
        plcPeriodic_ = false;
    } else {
        // 周期外推：从最近 maxPeriod 个样本求激励，复制一个基音周期并逐周期衰减
        const int32_t maxPeriod = kPlcMaxPeriod;
        if (!plcPeriodic_) {
            const float* history[2] = {decodeMem_[0], decodeMem_[1]};
            plcPitchIndex_ = PlcPitchSearch(history, 1, channels, kDecodeMemSize);
        }
        const float fade = plcPeriodic_ ? 0.8f : 1.0f;
        int32_t excLength = 2 * plcPitchIndex_;
        if (excLength > maxPeriod) excLength = maxPeriod;
        float exc[kPlcMaxPeriod + kPlcLpcOrder];
        for (int32_t i = 0; i < maxPeriod + kPlcLpcOrder; ++i) {
            exc[i] = decodeMem_[0][kDecodeMemSize - maxPeriod - kPlcLpcOrder + i];
        }
        float* const excitation = exc + kPlcLpcOrder;
        for (int32_t ch = 0; ch < cc; ++ch) {
            if (!plcPeriodic_) {
                float ac[kPlcLpcOrder + 1];
                PlcAutocorr(excitation, ac, opus_tables::kWindow, kOverlap, kPlcLpcOrder, maxPeriod);
                ac[0] *= 1.0001f;
                for (int32_t i = 1; i <= kPlcLpcOrder; ++i) {
                    ac[i] -= ac[i] * 0.008f * 0.008f * static_cast<float>(i * i);
                }
                if (!PlcLpc(plcLpc_ + ch * kPlcLpcOrder, ac, kPlcLpcOrder)) {
                    std::memset(plcLpc_ + ch * kPlcLpcOrder, 0, sizeof(float) * kPlcLpcOrder);
                }
            }
            float firTmp[kPlcMaxPeriod];
            PlcFir(excitation + maxPeriod - excLength, plcLpc_ + ch * kPlcLpcOrder, firTmp,
                   excLength, kPlcLpcOrder, exc + maxPeriod - excLength - kPlcLpcOrder);
            std::memcpy(excitation + maxPeriod - excLength, firTmp, sizeof(float) * excLength);

            // 判断波形是否在衰减，据此决定外推的衰减量
            const int32_t decayLength = excLength >> 1;
            float e1 = 1.0f;
            float e2 = 1.0f;
            for (int32_t i = 0; i < decayLength; ++i) {
                const float a = excitation[maxPeriod - decayLength + i];
                const float b = excitation[maxPeriod - 2 * decayLength + i];
                e1 += a * a;
                e2 += b * b;
            }
            if (e1 > e2) e1 = e2;
            const float decay = std::sqrt(e1 / (e2 > 1e-20f ? e2 : 1e-20f));

            float* buf = decodeMem_[ch];
            std::memmove(buf, buf + n, sizeof(float) * (kDecodeMemSize - n));
            const int32_t offset = maxPeriod - plcPitchIndex_;
            const int32_t extrapolationLen = n + kOverlap;
            float attenuation = fade * decay;
            for (int32_t i = 0, j = 0; i < extrapolationLen; ++i, ++j) {
                if (j >= plcPitchIndex_) {
                    j -= plcPitchIndex_;
                    attenuation *= decay;
                }
                buf[kDecodeMemSize - n + i] = attenuation * excitation[offset + j];
            }
            float lpcMem[kPlcLpcOrder];
            for (int32_t i = 0; i < kPlcLpcOrder; ++i) {
                lpcMem[i] = buf[kDecodeMemSize - n - 1 - i];
            }
            float iirTmp[kPlcMaxPeriod + kOverlap];
            std::memcpy(iirTmp, buf + kDecodeMemSize - n, sizeof(float) * extrapolationLen);
            PlcIir(iirTmp, plcLpc_ + ch * kPlcLpcOrder, buf + kDecodeMemSize - n,
                   extrapolationLen, kPlcLpcOrder, lpcMem);

            // 合成能量高于预期时衰减，避免外推"爆炸"
            float s1 = 0.0f;
            float s2 = 0.0f;
            for (int32_t i = 0; i < extrapolationLen; ++i) {
                const float a = buf[kDecodeMemSize - maxPeriod - n + offset + i];
                s1 += a * a;
                const float b = buf[kDecodeMemSize - n + i];
                s2 += b * b;
            }
            if (!(s1 > 0.2f * s2)) {
                std::memset(buf + kDecodeMemSize - n, 0, sizeof(float) * extrapolationLen);
            } else if (s1 < s2) {
                const float ratio = std::sqrt((s1 + 1.0f) / (s2 + 1.0f));
                for (int32_t i = 0; i < kOverlap; ++i) {
                    const float gain = 1.0f - opus_tables::kWindow[i] * (1.0f - ratio);
                    buf[kDecodeMemSize - n + i] *= gain;
                }
                for (int32_t i = kOverlap; i < extrapolationLen; ++i) {
                    buf[kDecodeMemSize - n + i] *= ratio;
                }
            }
        }
        plcPrefilterAndFold_ = true;
        plcPeriodic_ = true;
    }
    plcLossDuration_ += n;
    if (plcLossDuration_ > 10000) plcLossDuration_ = 10000;
    for (int32_t ch = 0; ch < channels; ++ch) {
        outSyn[ch] = decodeMem_[ch] + kDecodeMemSize - kOverlap - n;
    }
    deemphasis(outSyn, pcm, n, channels, streamChannels_);
    return frameSamples;
}

void OpusCeltDecoder::prefilterAndFold(int32_t n) {
    // 噪声 PLC 的尾巴没经过 MDCT 的重叠相加，直接接正常帧会在窗内留下断点：
    // 先用反向的梳状滤波还原激励，再按窗做一次 TDAC 折叠。
    const int32_t halfOverlap = OpusMdct::kOverlap / 2;
    float etmp[OpusMdct::kOverlap];
    for (int32_t ch = 0; ch < channels_; ++ch) {
        float* mem = decodeMem_[ch] + kDecodeMemSize - n;
        combFilter(etmp, mem, postfilterPeriodOld_, postfilterPeriod_, OpusMdct::kOverlap,
                   -postfilterGainOld_, -postfilterGain_, postfilterTapsetOld_, postfilterTapset_,
                   nullptr, 0);
        for (int32_t i = 0; i < halfOverlap; ++i) {
            mem[i] = opus_tables::kWindow[i] * etmp[OpusMdct::kOverlap - 1 - i] +
                     opus_tables::kWindow[OpusMdct::kOverlap - 1 - i] * etmp[i];
        }
    }
}

}  // namespace echotide





