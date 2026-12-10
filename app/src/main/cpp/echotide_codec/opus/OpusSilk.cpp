#include "OpusSilk.h"

#include <cmath>
#include <cstring>

#include "../codec_common/CodecStatus.h"
#include "SilkTables.h"

namespace {
constexpr int32_t kSilkMaxSubFrameLength = 80;
}  // namespace

namespace echotide {
namespace {

using namespace silk_tables;

constexpr int32_t kSilkSubframeMs = 5;
constexpr int32_t kSilkLtpMemMs = 20;
constexpr int32_t kSilkMaxShellBlocks = kSilkMaxFrameLength / 16;
constexpr int32_t kSilkShellLength = 16;
constexpr int32_t kSilkMaxDeltaGain = 36;
constexpr int32_t kSilkMinDeltaGain = -4;
constexpr int32_t kSilkGainLevels = 64;
constexpr int32_t kSilkQuantLevelAdjustQ10 = 80;
constexpr int32_t kSilkMaxFineBits = 8;
constexpr int32_t kNlsfQuantMaxAmplitude = 4;
constexpr int32_t kLsfCosTableSize = 128;
constexpr double kPi = 3.14159265358979323846;

int32_t Clamp(int32_t value, int32_t low, int32_t high) {
    if (value < low) return low;
    if (value > high) return high;
    return value;
}

int32_t RshiftRound(int32_t value, int32_t shift) {
    if (shift == 1) return (value >> 1) + (value & 1);
    return ((value >> (shift - 1)) + 1) >> 1;
}

int32_t SmulWb(int32_t a, int32_t b) {
    return static_cast<int32_t>((static_cast<int64_t>(a) * static_cast<int16_t>(b)) >> 16);
}

int32_t SmulBb(int32_t a, int32_t b) {
    return static_cast<int16_t>(a) * static_cast<int16_t>(b);
}

int32_t SmulWw(int32_t a, int32_t b) {
    return static_cast<int32_t>((static_cast<int64_t>(a) * b) >> 16);
}

int32_t SmlaWb(int32_t a, int32_t b, int32_t c) {
    return a + static_cast<int32_t>((static_cast<int64_t>(b) * static_cast<int16_t>(c)) >> 16);
}

int16_t Sat16(int32_t value) {
    if (value > 32767) return 32767;
    if (value < -32768) return -32768;
    return static_cast<int16_t>(value);
}

/** RFC 4.2.7.4 的 2^(x/128) 近似 */
int32_t SilkLog2Lin(int32_t logQ7) {
    if (logQ7 < 0) return 0;
    if (logQ7 >= 3967) return 0x7FFFFFFF;
    int32_t out = 1 << (logQ7 >> 7);
    const int32_t frac = logQ7 & 0x7F;
    const int32_t correction =
            frac + static_cast<int32_t>((static_cast<int64_t>(SmulBb(frac, 128 - frac)) * -174) >> 16);
    if (logQ7 < 2048) {
        out += static_cast<int32_t>((static_cast<int64_t>(out) * correction) >> 7);
    } else {
        out += static_cast<int32_t>(static_cast<int64_t>(out >> 7) * correction);
    }
    return out;
}

uint32_t SilkRand(uint32_t seed) {
    return 907633515u + seed * 196314165u;
}

/** 归一化 LSF 的安全化：把过近的系数推开，RFC 4.2.7.5.4 */
void StabiliseNlsf(int16_t* nlsf, const int16_t* deltaMin, int32_t order) {
    for (int32_t loops = 0; loops < 20; ++loops) {
        int32_t minDiff = nlsf[0] - deltaMin[0];
        int32_t index = 0;
        for (int32_t i = 1; i < order; ++i) {
            const int32_t diff = nlsf[i] - (nlsf[i - 1] + deltaMin[i]);
            if (diff < minDiff) {
                minDiff = diff;
                index = i;
            }
        }
        const int32_t lastDiff = (1 << 15) - (nlsf[order - 1] + deltaMin[order]);
        if (lastDiff < minDiff) {
            minDiff = lastDiff;
            index = order;
        }
        if (minDiff >= 0) return;
        if (index == 0) {
            nlsf[0] = deltaMin[0];
        } else if (index == order) {
            nlsf[order - 1] = static_cast<int16_t>((1 << 15) - deltaMin[order]);
        } else {
            int32_t minCenter = 0;
            for (int32_t k = 0; k < index; ++k) minCenter += deltaMin[k];
            minCenter += deltaMin[index] >> 1;
            int32_t maxCenter = 1 << 15;
            for (int32_t k = order; k > index; --k) maxCenter -= deltaMin[k];
            maxCenter -= deltaMin[index] >> 1;
            int32_t center = RshiftRound(nlsf[index - 1] + nlsf[index], 1);
            center = Clamp(center, minCenter, maxCenter);
            nlsf[index - 1] = static_cast<int16_t>(center - (deltaMin[index] >> 1));
            nlsf[index] = static_cast<int16_t>(nlsf[index - 1] + deltaMin[index]);
        }
    }
}

/** LSF → LPC：与规范相同的多项式构造，系数用双精度算，最后量化到 Q12 */
int32_t Clz32(uint32_t value);
int32_t Smmul(int32_t a, int32_t b);
int32_t Inverse32VarQ(int32_t b, int32_t qres);

int32_t RshiftRound64(int64_t value, int32_t shift) {
    if (shift == 1) return static_cast<int32_t>((value >> 1) + (value & 1));
    return static_cast<int32_t>(((value >> (shift - 1)) + 1) >> 1);
}

int32_t SubSat32(int32_t a, int32_t b) {
    if (b > 0 && a < -0x7FFFFFFF - 1 + b) return -0x7FFFFFFF - 1;
    if (b < 0 && a > 0x7FFFFFFF + b) return 0x7FFFFFFF;
    return a - b;
}

int32_t Mul32FracQ(int32_t a, int32_t b, int32_t q) {
    return RshiftRound64(static_cast<int64_t>(a) * b, q);
}

void Bwexpander32(int32_t* ar, int32_t d, int32_t chirpQ16) {
    const int32_t chirpMinusOne = chirpQ16 - 65536;
    for (int32_t i = 0; i < d - 1; ++i) {
        ar[i] = SmulWw(chirpQ16, ar[i]);
        chirpQ16 += RshiftRound(
                static_cast<int32_t>(static_cast<uint32_t>(chirpQ16) *
                                     static_cast<uint32_t>(chirpMinusOne)),
                16);
    }
    ar[d - 1] = SmulWw(chirpQ16, ar[d - 1]);
}

/** 与 silk_LPC_inverse_pred_gain 相同的稳定性判定；0 表示不稳定 */
int32_t LpcInversePredGain(const int32_t* aQ12, int32_t order) {
    constexpr int32_t kQa = 24;
    constexpr int32_t kALimit = 16773022;  // SILK_FIX_CONST(0.99975, 24)
    constexpr int32_t kMinGain = 107374;   // SILK_FIX_CONST(1/1e4, 30)
    int32_t coeff[kSilkMaxLpcOrder];
    int32_t sum = 0;
    for (int32_t i = 0; i < order; ++i) {
        sum += aQ12[i];
        coeff[i] = static_cast<int32_t>(static_cast<uint32_t>(aQ12[i]) << (kQa - 12));
    }
    if (sum >= 4096) return 0;

    int32_t invGain = 1 << 30;
    int32_t k = order - 1;
    for (; k > 0; --k) {
        if (coeff[k] > kALimit || coeff[k] < -kALimit) return 0;
        const int32_t rcQ31 = -static_cast<int32_t>(static_cast<uint32_t>(coeff[k]) << (31 - kQa));
        int32_t rcMult1 = static_cast<int32_t>(static_cast<uint32_t>(1 << 30) -
                                               static_cast<uint32_t>(Smmul(rcQ31, rcQ31)));
        invGain = static_cast<int32_t>(static_cast<uint32_t>(Smmul(invGain, rcMult1)) << 2);
        if (invGain < kMinGain) return 0;
        const int32_t mult2Q =
                32 - Clz32(static_cast<uint32_t>(rcMult1 < 0 ? -rcMult1 : rcMult1));
        const int32_t rcMult2 = Inverse32VarQ(rcMult1, mult2Q + 30);
        for (int32_t n = 0; n < (k + 1) >> 1; ++n) {
            const int32_t tmp1 = coeff[n];
            const int32_t tmp2 = coeff[k - n - 1];
            int64_t tmp64 = RshiftRound64(
                    static_cast<int64_t>(SubSat32(tmp1, Mul32FracQ(tmp2, rcQ31, 31))) * rcMult2,
                    mult2Q);
            if (tmp64 > 0x7FFFFFFF || tmp64 < (-0x7FFFFFFF - 1)) return 0;
            coeff[n] = static_cast<int32_t>(tmp64);
            tmp64 = RshiftRound64(
                    static_cast<int64_t>(SubSat32(tmp2, Mul32FracQ(tmp1, rcQ31, 31))) * rcMult2,
                    mult2Q);
            if (tmp64 > 0x7FFFFFFF || tmp64 < (-0x7FFFFFFF - 1)) return 0;
            coeff[k - n - 1] = static_cast<int32_t>(tmp64);
        }
    }
    if (coeff[k] > kALimit || coeff[k] < -kALimit) return 0;
    const int32_t rcQ31 = -static_cast<int32_t>(static_cast<uint32_t>(coeff[0]) << (31 - kQa));
    const int32_t rcMult1 = static_cast<int32_t>(static_cast<uint32_t>(1 << 30) -
                                                 static_cast<uint32_t>(Smmul(rcQ31, rcQ31)));
    invGain = static_cast<int32_t>(static_cast<uint32_t>(Smmul(invGain, rcMult1)) << 2);
    if (invGain < kMinGain) return 0;
    return invGain;
}

void LpcFit(int32_t* output, int32_t* input, int32_t qOut, int32_t qIn, int32_t d) {
    int32_t index = 0;
    int32_t iteration = 0;
    for (; iteration < 10; ++iteration) {
        int32_t maxAbs = 0;
        for (int32_t k = 0; k < d; ++k) {
            const int32_t absValue = input[k] < 0 ? -input[k] : input[k];
            if (absValue > maxAbs) {
                maxAbs = absValue;
                index = k;
            }
        }
        maxAbs = RshiftRound(maxAbs, qIn - qOut);
        if (maxAbs > 32767) {
            if (maxAbs > 163838) maxAbs = 163838;
            const int32_t numerator =
                    static_cast<int32_t>(static_cast<uint32_t>(maxAbs - 32767) << 14);
            const int32_t product = static_cast<int32_t>(
                    static_cast<uint32_t>(maxAbs) * static_cast<uint32_t>(index + 1));
            const int32_t chirp = 65470 - numerator / (product >> 2);
            Bwexpander32(input, d, chirp);
        } else {
            break;
        }
    }
    if (iteration == 10) {
        for (int32_t k = 0; k < d; ++k) {
            output[k] = Sat16(RshiftRound(input[k], qIn - qOut));
            input[k] = static_cast<int32_t>(static_cast<uint32_t>(output[k]) << (qIn - qOut));
        }
    } else {
        for (int32_t k = 0; k < d; ++k) {
            output[k] = Sat16(RshiftRound(input[k], qIn - qOut));
        }
    }
}

/** LSF → LPC：与 RFC / 参考实现相同的定点多项式构造 */
void NlsfToLpc(const int16_t* nlsfQ15, int32_t order, int32_t* aQ12) {
    static const int32_t kOrdering16[16] = {0, 15, 8, 7, 4, 11, 12, 3, 2, 13, 10, 5, 6, 9, 14, 1};
    static const int32_t kOrdering10[10] = {0, 9, 6, 3, 4, 5, 8, 1, 2, 7};
    const int32_t* ordering = order == 16 ? kOrdering16 : kOrdering10;
    constexpr int32_t kQa = 16;
    constexpr int32_t kMaxOrder = 16;
    int32_t cosLsfQa[kMaxOrder] = {};

    for (int32_t k = 0; k < order; ++k) {
        const int32_t index = nlsfQ15[k] >> 8;
        const int32_t fraction = nlsfQ15[k] - (index << 8);
        const int32_t low = kLsfcostabFixQ12[index];
        const int32_t delta = kLsfcostabFixQ12[index + 1] - low;
        const int32_t value = RshiftRound((low << 8) + delta * fraction, 20 - kQa);
        cosLsfQa[ordering[k]] = value;
    }

    int32_t p[kMaxOrder / 2 + 1] = {};
    int32_t q[kMaxOrder / 2 + 1] = {};
    auto findPoly = [&](int32_t* out, const int32_t* c, int32_t dd) {
        out[0] = 1 << kQa;
        out[1] = -c[0];
        for (int32_t k = 1; k < dd; ++k) {
            const int32_t ftmp = c[2 * k];
            out[k + 1] = (out[k - 1] << 1) -
                         static_cast<int32_t>(
                                 RshiftRound64(static_cast<int64_t>(ftmp) * out[k], kQa));
            for (int32_t n = k; n > 1; --n) {
                out[n] += out[n - 2] -
                          static_cast<int32_t>(
                                  RshiftRound64(static_cast<int64_t>(ftmp) * out[n - 1], kQa));
            }
            out[1] -= ftmp;
        }
    };
    const int32_t half = order >> 1;
    findPoly(p, cosLsfQa, half);
    findPoly(q, cosLsfQa + 1, half);

    int32_t a32Qa1[kMaxOrder] = {};
    for (int32_t k = 0; k < half; ++k) {
        const int32_t pTmp = p[k + 1] + p[k];
        const int32_t qTmp = q[k + 1] - q[k];
        a32Qa1[k] = -qTmp - pTmp;
        a32Qa1[order - k - 1] = qTmp - pTmp;
    }

    LpcFit(aQ12, a32Qa1, 12, kQa + 1, order);
    for (int32_t i = 0; LpcInversePredGain(aQ12, order) == 0 && i < 10; ++i) {
        Bwexpander32(a32Qa1, order, 65536 - (2 << i));
        for (int32_t k = 0; k < order; ++k) {
            aQ12[k] = RshiftRound(a32Qa1[k], kQa + 1 - 12);
        }
    }
}

int32_t CodebookLag(const int8_t* codebook, int32_t subframe, int32_t contour, int32_t size) {
    return codebook[subframe * size + contour];
}

/** 计算 LPC 预测误差增益是否稳定；不稳定就做带宽扩展。这里不追求逐位一致。 */
void StabiliseLpc(int32_t* aQ12, int32_t order) {
    for (int32_t iteration = 0; iteration < 10; ++iteration) {
        double energy = 0.0;
        for (int32_t i = 0; i < order; ++i) {
            energy += static_cast<double>(aQ12[i]) * aQ12[i];
        }
        if (energy < 10.0 * 4096.0 * 4096.0) return;
        const double chirp = 0.99;
        for (int32_t i = 0; i < order; ++i) {
            const double scale = std::pow(chirp, static_cast<double>(i + 1));
            aQ12[i] = static_cast<int32_t>(std::lrint(static_cast<double>(aQ12[i]) * scale));
        }
    }
}

}  // namespace

OpusSilkDecoder::OpusSilkDecoder() { reset(2); }

void OpusSilkDecoder::reset(int32_t outputChannels) {
    outputChannels_ = outputChannels;
    channels_[0] = SilkChannelState{};
    channels_[1] = SilkChannelState{};
    setChannelFs(channels_[0], 16, true);
    setChannelFs(channels_[1], 16, true);
    stereoPredQ13_[0] = stereoPredQ13_[1] = 0;
    std::memset(stereoMid_, 0, sizeof(stereoMid_));
    std::memset(stereoSide_, 0, sizeof(stereoSide_));
    previousMidOnly_ = false;
    previousInternalChannels_ = 0;
}

void OpusSilkDecoder::setChannelFs(SilkChannelState& channel, int32_t fsKhz, bool fullReset) {
    channel.fsKhz = fsKhz;
    channel.subframeLength = kSilkSubframeMs * fsKhz;
    channel.frameLength = channel.nbSubframes * channel.subframeLength;
    channel.ltpMemLength = kSilkLtpMemMs * fsKhz;
    channel.lpcOrder = fsKhz == 16 ? 16 : 10;
    channel.firstFrameAfterReset = true;
    channel.lagPrev = 100;
    channel.lastGainIndex = 10;
    if (fullReset) {
        channel.ecPrevSignalType = kSilkTypeNoVoiceActivity;
        channel.ecPrevLagIndex = 0;
    }
    std::memset(channel.outBuf, 0, sizeof(channel.outBuf));
    std::memset(channel.lpcHistoryQ14, 0, sizeof(channel.lpcHistoryQ14));
    channel.resampler.configure(fsKhz);
}

void OpusSilkDecoder::decodeStereoPred(OpusRangeDecoder& ec, int32_t* predQ13) {
    const int32_t joint = ec.decodeIcdf(kStereoPredJointIcdf, 8);
    int32_t ix[2][2];
    ix[0][1] = joint / 5;
    ix[1][1] = joint - 5 * ix[0][1];
    for (int32_t i = 0; i < 2; ++i) {
        ix[i][0] = ec.decodeIcdf(kUniform3Icdf, 8);
        const int32_t fine = ec.decodeIcdf(kUniform5Icdf, 8);
        ix[i][0] += 3 * ix[i][1];
        const int32_t low = kStereoPredQuantQ13[ix[i][0]];
        const int32_t step = SmulWb(kStereoPredQuantQ13[ix[i][0] + 1] - low, 6554);
        predQ13[i] = low + SmulBb(step, 2 * fine + 1);
    }
    predQ13[0] -= predQ13[1];
}

int32_t OpusSilkDecoder::decodeMidOnly(OpusRangeDecoder& ec) {
    return ec.decodeIcdf(kStereoOnlyCodeMidIcdf, 8);
}

void OpusSilkDecoder::decodeIndices(SilkChannelState& channel, OpusRangeDecoder& ec,
                                    int32_t frameIndex, bool decodeLbrr, int32_t condCoding) {
    (void) frameIndex;
    int32_t ix;
    if (decodeLbrr || channel.vadFlags[channel.nFramesDecoded]) {
        ix = ec.decodeIcdf(kTypeOffsetVadIcdf, 8) + 2;
    } else {
        ix = ec.decodeIcdf(kTypeOffsetNoVadIcdf, 8);
    }
    channel.signalType = ix >> 1;
    channel.quantOffsetType = ix & 1;

    if (condCoding == kSilkCodeConditionally) {
        channel.gainIndices[0] = ec.decodeIcdf(kDeltaGainIcdf, 8);
    } else {
        channel.gainIndices[0] =
                ec.decodeIcdf(kGainIcdf + channel.signalType * 8, 8) << 3;
        channel.gainIndices[0] += ec.decodeIcdf(kUniform8Icdf, 8);
    }
    for (int32_t i = 1; i < channel.nbSubframes; ++i) {
        channel.gainIndices[i] = ec.decodeIcdf(kDeltaGainIcdf, 8);
    }

    const uint8_t* cb1 = channel.lpcOrder == 16 ? kNlsfCb1IcdfWb : kNlsfCb1IcdfNbMb;
    channel.nlsfIndices[0] =
            ec.decodeIcdf(cb1 + (channel.signalType >> 1) * 32, 8);
    const uint8_t* select = channel.lpcOrder == 16 ? kNlsfCb2SelectWb : kNlsfCb2SelectNbMb;
    const uint8_t* eco = channel.lpcOrder == 16 ? kNlsfCb2IcdfWb : kNlsfCb2IcdfNbMb;
    const uint8_t* selected = select + channel.nlsfIndices[0] * (channel.lpcOrder / 2);
    for (int32_t i = 0; i < channel.lpcOrder; i += 2) {
        const int32_t entry = selected[i >> 1];
        const int32_t ix0 = (entry >> 1) & 7;
        const int32_t ix1 = (entry >> 5) & 7;
        int32_t value = ec.decodeIcdf(eco + ix0 * (2 * kNlsfQuantMaxAmplitude + 1), 8);
        if (value == 0) {
            value -= ec.decodeIcdf(kNlsfExtIcdf, 8);
        } else if (value == 2 * kNlsfQuantMaxAmplitude) {
            value += ec.decodeIcdf(kNlsfExtIcdf, 8);
        }
        channel.nlsfIndices[i + 1] = value - kNlsfQuantMaxAmplitude;

        value = ec.decodeIcdf(eco + ix1 * (2 * kNlsfQuantMaxAmplitude + 1), 8);
        if (value == 0) {
            value -= ec.decodeIcdf(kNlsfExtIcdf, 8);
        } else if (value == 2 * kNlsfQuantMaxAmplitude) {
            value += ec.decodeIcdf(kNlsfExtIcdf, 8);
        }
        channel.nlsfIndices[i + 2] = value - kNlsfQuantMaxAmplitude;
    }

    if (channel.nbSubframes == kSilkMaxSubframes) {
        channel.nlsfInterpCoefQ2 = ec.decodeIcdf(kNlsfInterpolationFactorIcdf, 8);
    } else {
        channel.nlsfInterpCoefQ2 = 4;
    }

    if (channel.signalType == kSilkTypeVoiced) {
        bool absolute = true;
        int32_t deltaLag = 0;
        if (condCoding == kSilkCodeConditionally &&
            channel.ecPrevSignalType == kSilkTypeVoiced) {
            deltaLag = ec.decodeIcdf(kPitchDeltaIcdf, 8);
            if (deltaLag > 0) {
                deltaLag -= 9;
                channel.lagIndex = channel.ecPrevLagIndex + deltaLag;
                absolute = false;
            }
        }
        if (absolute) {
            channel.lagIndex = ec.decodeIcdf(kPitchLagIcdf, 8) * (channel.fsKhz >> 1);
            const uint8_t* lowBits = channel.fsKhz == 16
                                             ? kUniform8Icdf
                                             : (channel.fsKhz == 12 ? kUniform6Icdf : kUniform4Icdf);
            channel.lagIndex += ec.decodeIcdf(lowBits, 8);
        }
        channel.ecPrevLagIndex = channel.lagIndex;

        const uint8_t* contour = channel.fsKhz == 8
                                         ? (channel.nbSubframes == 4 ? kPitchContourNbIcdf
                                                                     : kPitchContour10MsNbIcdf)
                                         : (channel.nbSubframes == 4 ? kPitchContourIcdf
                                                                     : kPitchContour10MsIcdf);
        channel.contourIndex = ec.decodeIcdf(contour, 8);
        channel.perIndex = ec.decodeIcdf(kLtpPerIndexIcdf, 8);
        const uint8_t* ltpGain = channel.perIndex == 0
                                         ? kLtpGainIcdf0
                                         : (channel.perIndex == 1 ? kLtpGainIcdf1 : kLtpGainIcdf2);
        for (int32_t k = 0; k < channel.nbSubframes; ++k) {
            channel.ltpIndex[k] = ec.decodeIcdf(ltpGain, 8);
        }
        if (condCoding == kSilkCodeIndependently) {
            channel.ltpScaleIndex = ec.decodeIcdf(kLtpscaleIcdf, 8);
        } else {
            channel.ltpScaleIndex = 0;
        }
    }
    channel.ecPrevSignalType = channel.signalType;
    channel.seed = ec.decodeIcdf(kUniform4Icdf, 8);
}

void OpusSilkDecoder::decodePulses(OpusRangeDecoder& ec, int16_t* pulses,
                                   int32_t signalType, int32_t quantOffsetType,
                                   int32_t frameLength) {
    const int32_t rateLevel = ec.decodeIcdf(kRateLevelsIcdf + (signalType >> 1) * 9, 8);
    int32_t iter = frameLength >> 4;
    if ((iter << 4) < frameLength) iter++;

    int32_t sumPulses[kSilkMaxShellBlocks] = {};
    int32_t nLs[kSilkMaxShellBlocks] = {};
    const uint8_t* cdf = kPulsesPerBlockIcdf + rateLevel * 18;
    for (int32_t i = 0; i < iter; ++i) {
        sumPulses[i] = ec.decodeIcdf(cdf, 8);
        while (sumPulses[i] == 16 + 1) {
            nLs[i]++;
            sumPulses[i] = ec.decodeIcdf(
                    kPulsesPerBlockIcdf + 9 * 18 + (nLs[i] == 10 ? 1 : 0), 8);
        }
    }

    for (int32_t i = 0; i < iter; ++i) {
        int16_t* block = pulses + i * 16;
        if (sumPulses[i] > 0) {
            int16_t pulses3[2];
            int16_t pulses2[4];
            int16_t pulses1[8];
            auto split = [&](int16_t* child1, int16_t* child2, int32_t p, const uint8_t* table) {
                if (p > 0) {
                    *child1 = static_cast<int16_t>(ec.decodeIcdf(table + kShellCodeTableOffsets[p], 8));
                    *child2 = static_cast<int16_t>(p - *child1);
                } else {
                    *child1 = 0;
                    *child2 = 0;
                }
            };
            split(&pulses3[0], &pulses3[1], sumPulses[i], kShellCodeTable3);
            split(&pulses2[0], &pulses2[1], pulses3[0], kShellCodeTable2);
            split(&pulses1[0], &pulses1[1], pulses2[0], kShellCodeTable1);
            split(&block[0], &block[1], pulses1[0], kShellCodeTable0);
            split(&block[2], &block[3], pulses1[1], kShellCodeTable0);
            split(&pulses1[2], &pulses1[3], pulses2[1], kShellCodeTable1);
            split(&block[4], &block[5], pulses1[2], kShellCodeTable0);
            split(&block[6], &block[7], pulses1[3], kShellCodeTable0);
            split(&pulses2[2], &pulses2[3], pulses3[1], kShellCodeTable2);
            split(&pulses1[4], &pulses1[5], pulses2[2], kShellCodeTable1);
            split(&block[8], &block[9], pulses1[4], kShellCodeTable0);
            split(&block[10], &block[11], pulses1[5], kShellCodeTable0);
            split(&pulses1[6], &pulses1[7], pulses2[3], kShellCodeTable1);
            split(&block[12], &block[13], pulses1[6], kShellCodeTable0);
            split(&block[14], &block[15], pulses1[7], kShellCodeTable0);
        } else {
            std::memset(block, 0, sizeof(int16_t) * 16);
        }
    }

    for (int32_t i = 0; i < iter; ++i) {
        if (nLs[i] > 0) {
            int16_t* block = pulses + i * 16;
            for (int32_t k = 0; k < 16; ++k) {
                int32_t value = block[k];
                for (int32_t j = 0; j < nLs[i]; ++j) {
                    value <<= 1;
                    value += ec.decodeIcdf(kLsbIcdf, 8);
                }
                block[k] = static_cast<int16_t>(value);
            }
            sumPulses[i] |= nLs[i] << 5;
        }
    }

    const int32_t offset = 7 * (quantOffsetType + (signalType << 1));
    const uint8_t* signCdf = kSignIcdf + offset;
    const int32_t blockCount = (frameLength + 8) >> 4;
    for (int32_t i = 0; i < blockCount; ++i) {
        int32_t p = sumPulses[i];
        if (p > 0) {
            int32_t index = p & 0x1F;
            if (index > 6) index = 6;
            const int32_t cdf = signCdf[index];
            for (int32_t j = 0; j < 16; ++j) {
                int16_t* value = &pulses[i * 16 + j];
                if (*value > 0) {
                    const uint8_t table[2] = {static_cast<uint8_t>(cdf), 0};
                    const int32_t sign = ec.decodeIcdf(table, 8);
                    *value = static_cast<int16_t>(*value * ((sign << 1) - 1));
                }
            }
        }
    }
}

void OpusSilkDecoder::decodeParameters(SilkChannelState& channel, int32_t condCoding) {
    // 子帧增益
    const bool conditionalFirst = condCoding == kSilkCodeConditionally;
    for (int32_t k = 0; k < channel.nbSubframes; ++k) {
        if (k == 0 && !conditionalFirst) {
            channel.lastGainIndex = channel.gainIndices[0] > channel.lastGainIndex - 16
                                            ? channel.gainIndices[0]
                                            : channel.lastGainIndex - 16;
        } else {
            const int32_t delta = channel.gainIndices[k] + kSilkMinDeltaGain;
            const int32_t threshold =
                    2 * kSilkMaxDeltaGain - kSilkGainLevels + channel.lastGainIndex;
            if (delta > threshold) {
                channel.lastGainIndex += (delta << 1) - threshold;
            } else {
                channel.lastGainIndex += delta;
            }
        }
        channel.lastGainIndex = Clamp(channel.lastGainIndex, 0, kSilkGainLevels - 1);
        const int32_t logGain = Clamp(SmulWb(1907825, channel.lastGainIndex) + 2090, 0, 3967);
        channel.gainsQ16[k] = SilkLog2Lin(logGain);
    }

    // NLSF 反量化
    int16_t nlsfQ15[kSilkMaxLpcOrder] = {};
    const int32_t order = channel.lpcOrder;
    const uint8_t* cb1 = (order == 16 ? kNlsfCb1WbQ8 : kNlsfCb1NbMbQ8) +
                         channel.nlsfIndices[0] * order;
    const int16_t* weights = (order == 16 ? kNlsfCb1WbWghtQ9 : kNlsfCb1WghtQ9) +
                             channel.nlsfIndices[0] * order;
    const uint8_t* pred = order == 16 ? kNlsfPredWbQ8 : kNlsfPredNbMbQ8;
    const uint8_t* select = (order == 16 ? kNlsfCb2SelectWb : kNlsfCb2SelectNbMb) +
                            channel.nlsfIndices[0] * (order / 2);

    int32_t predictorQ8[kSilkMaxLpcOrder] = {};
    for (int32_t i = 0; i < order; i += 2) {
        const int32_t entry = select[i >> 1];
        predictorQ8[i] = pred[i + (entry & 1) * (order - 1)];
        predictorQ8[i + 1] = pred[i + ((entry >> 4) & 1) * (order - 1) + 1];
    }

    const int32_t quantStepQ16 = order == 16 ? 9830 : 11796;  // 0.15 / 0.18 in Q16
    int32_t residualQ10[kSilkMaxLpcOrder] = {};
    int32_t outQ10 = 0;
    for (int32_t i = order - 1; i >= 0; --i) {
        const int32_t predQ10 = SmulBb(outQ10, predictorQ8[i]) >> 8;
        outQ10 = channel.nlsfIndices[i + 1] << 10;
        if (outQ10 > 0) {
            outQ10 -= 102;  // 0.1 in Q10
        } else if (outQ10 < 0) {
            outQ10 += 102;
        }
        outQ10 = predQ10 + static_cast<int32_t>((static_cast<int64_t>(outQ10) * quantStepQ16) >> 16);
        residualQ10[i] = outQ10;
    }

    for (int32_t i = 0; i < order; ++i) {
        const int32_t value = static_cast<int32_t>(
                (static_cast<int64_t>(residualQ10[i]) << 14) / weights[i]) +
                (cb1[i] << 7);
        nlsfQ15[i] = static_cast<int16_t>(Clamp(value, 0, 32767));
    }
    StabiliseNlsf(nlsfQ15, order == 16 ? kNlsfDeltaMinWbQ15 : kNlsfDeltaMinNbMbQ15, order);

    int16_t interpQ15[kSilkMaxLpcOrder];
    if (channel.firstFrameAfterReset) channel.nlsfInterpCoefQ2 = 4;
    for (int32_t i = 0; i < order; ++i) {
        interpQ15[i] = static_cast<int16_t>(
                channel.prevNlsfQ15[i] +
                ((channel.nlsfInterpCoefQ2 * (nlsfQ15[i] - channel.prevNlsfQ15[i])) >> 2));
    }
    NlsfToLpc(nlsfQ15, order, channel.lpcQ12[1]);
    if (channel.nlsfInterpCoefQ2 < 4) {
        NlsfToLpc(interpQ15, order, channel.lpcQ12[0]);
    } else {
        std::memcpy(channel.lpcQ12[0], channel.lpcQ12[1], sizeof(int32_t) * order);
    }
    for (int32_t i = 0; i < order; ++i) channel.prevNlsfQ15[i] = nlsfQ15[i];

    // 音高与 LTP 系数
    if (channel.signalType == kSilkTypeVoiced) {
        const int32_t minLag = 2 * channel.fsKhz;
        const int32_t maxLag = 18 * channel.fsKhz;
        const int8_t* codebook;
        int32_t codebookSize;
        if (channel.fsKhz == 8) {
            codebook = channel.nbSubframes == 4 ? kCbLagsStage2 : kCbLagsStage210Ms;
            codebookSize = channel.nbSubframes == 4 ? 11 : 3;
        } else {
            codebook = channel.nbSubframes == 4 ? kCbLagsStage3 : kCbLagsStage310Ms;
            codebookSize = channel.nbSubframes == 4 ? 34 : 12;
        }
        const int32_t lag = minLag + channel.lagIndex;
        for (int32_t k = 0; k < channel.nbSubframes; ++k) {
            channel.pitchLags[k] = Clamp(lag + CodebookLag(codebook, k, channel.contourIndex, codebookSize),
                                         minLag, maxLag);
        }
        const int8_t* vq = channel.perIndex == 0 ? kLtpGainVq0
                                                 : (channel.perIndex == 1 ? kLtpGainVq1 : kLtpGainVq2);
        for (int32_t k = 0; k < channel.nbSubframes; ++k) {
            for (int32_t i = 0; i < kSilkLtpOrder; ++i) {
                channel.ltpCoefQ14[k * kSilkLtpOrder + i] =
                        vq[channel.ltpIndex[k] * kSilkLtpOrder + i] << 7;
            }
        }
        channel.ltpScaleQ14 = kLtpscalesTableQ14[channel.ltpScaleIndex];
    } else {
        std::memset(channel.pitchLags, 0, sizeof(channel.pitchLags));
        std::memset(channel.ltpCoefQ14, 0, sizeof(channel.ltpCoefQ14));
        channel.perIndex = 0;
        channel.ltpScaleQ14 = 0;
    }
    channel.firstFrameAfterReset = false;
}


namespace {

int32_t Clz32(uint32_t value) {
    int32_t count = 0;
    if (value == 0) return 32;
    while ((value & 0x80000000u) == 0) {
        value <<= 1;
        ++count;
    }
    return count;
}

int32_t Smmul(int32_t a, int32_t b) {
    return static_cast<int32_t>((static_cast<int64_t>(a) * b) >> 32);
}

int32_t LshiftSat32(int32_t value, int32_t shift) {
    const int32_t limit = 0x7FFFFFFF >> shift;
    if (value > limit) value = limit;
    if (value < (-0x7FFFFFFF - 1) >> shift) value = (-0x7FFFFFFF - 1) >> shift;
    return value << shift;
}

int32_t AddSat32(int32_t a, int32_t b) {
    if (b > 0 && a > 0x7FFFFFFF - b) return 0x7FFFFFFF;
    if (b < 0 && a < (-0x7FFFFFFF - 1) - b) return -0x7FFFFFFF - 1;
    return a + b;
}

int32_t Div32VarQ(int32_t a, int32_t b, int32_t qres) {
    const int32_t aHead = Clz32(static_cast<uint32_t>(a < 0 ? -a : a)) - 1;
    int32_t aNorm = static_cast<int32_t>(static_cast<uint32_t>(a) << aHead);
    const int32_t bHead = Clz32(static_cast<uint32_t>(b < 0 ? -b : b)) - 1;
    int32_t bNorm = b << bHead;
    int32_t bInv = (0x7FFFFFFF >> 2) / (bNorm >> 16);
    int32_t result = SmulWb(aNorm, bInv);
    aNorm = static_cast<int32_t>(static_cast<uint32_t>(aNorm) -
                                 (static_cast<uint32_t>(Smmul(bNorm, result)) << 3));
    result = result + SmulWb(aNorm, bInv);
    const int32_t lshift = 29 + aHead - bHead - qres;
    if (lshift < 0) return LshiftSat32(result, -lshift);
    if (lshift < 32) return result >> lshift;
    return 0;
}

int32_t Inverse32VarQ(int32_t b, int32_t qres) {
    const int32_t bHead = Clz32(static_cast<uint32_t>(b < 0 ? -b : b)) - 1;
    int32_t bNorm = b << bHead;
    int32_t bInv = (0x7FFFFFFF >> 2) / (bNorm >> 16);
    int32_t result = static_cast<int32_t>(static_cast<uint32_t>(bInv) << 16);
    int32_t err = (static_cast<int32_t>(1u << 29) - SmulWb(bNorm, bInv));
    err = static_cast<int32_t>(static_cast<uint32_t>(err) << 3);
    result = result + static_cast<int32_t>((static_cast<int64_t>(err) * bInv) >> 16);
    const int32_t lshift = 61 - bHead - qres;
    if (lshift < 0) return LshiftSat32(result, -lshift);
    if (lshift < 32) return result >> lshift;
    return 0;
}

/** 与 silk_LPC_analysis_filter 相同的定点语义，状态由调用方给出 */
void LpcAnalysisFilter(int16_t* out, const int16_t* in, const int32_t* aQ12, int32_t length,
                       int32_t order) {
    for (int32_t ix = order; ix < length; ++ix) {
        int32_t sum = 0;
        for (int32_t j = 0; j < order; ++j) {
            sum += static_cast<int32_t>(in[ix - 1 - j]) * aQ12[j];
        }
        int32_t residual = (static_cast<int32_t>(in[ix]) << 12) - sum;
        out[ix] = Sat16(RshiftRound(residual, 12));
    }
    std::memset(out, 0, sizeof(int16_t) * order);
}

}  // namespace

void SilkResampler::configure(int32_t fsKhz) {
    if (fsKhz == this->fsKhz && factor != 0) return;
    this->fsKhz = fsKhz;
    factor = 48000 / (fsKhz * 1000);
    taps = kMaxTaps;
    historyCount = 0;
    std::memset(history, 0, sizeof(history));

    const int32_t length = taps * factor;
    const double center = 0.5 * length;
    double prototype[6 * kMaxTaps];
    for (int32_t n = 0; n < length; ++n) {
        const double t = (static_cast<double>(n) - center) / factor;
        const double sinc = t == 0.0 ? 1.0 : std::sin(kPi * t) / (kPi * t);
        const double window = 0.42 - 0.5 * std::cos(2.0 * kPi * n / (length - 1)) +
                              0.08 * std::cos(4.0 * kPi * n / (length - 1));
        prototype[n] = sinc * window;
    }
    for (int32_t phase = 0; phase < factor; ++phase) {
        double sum = 0.0;
        for (int32_t d = 0; d < taps; ++d) {
            coefficients[phase][d] = prototype[d * factor + phase];
            sum += coefficients[phase][d];
        }
        if (sum != 0.0) {
            for (int32_t d = 0; d < taps; ++d) coefficients[phase][d] /= sum;
        }
    }
}

void SilkResampler::process(const int16_t* input, int32_t count, float* out, int32_t stride) {
    double samples[kMaxTaps + kSilkMaxFrameLength];
    for (int32_t i = 0; i < historyCount; ++i) samples[i] = history[i];
    for (int32_t i = 0; i < count; ++i) samples[historyCount + i] = input[i];
    const int32_t base = historyCount;
    for (int32_t m = 0; m < count * factor; ++m) {
        const int32_t q = m / factor;
        const int32_t phase = m - q * factor;
        double sum = 0.0;
        for (int32_t d = 0; d < taps; ++d) {
            const int32_t index = base + q - d;
            if (index < 0) break;
            sum += samples[index] * coefficients[phase][d];
        }
        out[m * stride] = static_cast<float>(sum / 32768.0);
    }
    const int32_t keep = taps - 1;
    const int32_t available = historyCount + count;
    const int32_t from = available > keep ? available - keep : 0;
    historyCount = available - from;
    for (int32_t i = 0; i < historyCount; ++i) history[i] = samples[from + i];
}


void OpusSilkDecoder::decodeCore(SilkChannelState& ch, const int16_t* pulses, int16_t* out) {
    const int32_t frameLength = ch.frameLength;
    const int32_t subframeLength = ch.subframeLength;
    const int32_t order = ch.lpcOrder;
    const int32_t offsetQ10 =
            kQuantizationOffsetsQ10[(ch.signalType >> 1) * 2 + ch.quantOffsetType];

    int32_t excitation[kSilkMaxFrameLength];
    uint32_t seed = static_cast<uint32_t>(ch.seed);
    for (int32_t i = 0; i < frameLength; ++i) {
        seed = 907633515u + seed * 196314165u;
        int32_t value = static_cast<int32_t>(
                static_cast<uint32_t>(static_cast<int16_t>(pulses[i])) << 14);
        if (value > 0) {
            value -= kSilkQuantLevelAdjustQ10 << 4;
        } else if (value < 0) {
            value += kSilkQuantLevelAdjustQ10 << 4;
        }
        value += offsetQ10 << 4;
        if (static_cast<int32_t>(seed) < 0) value = -value;
        excitation[i] = value;
        seed += static_cast<uint32_t>(pulses[i]);
    }

    int32_t sLpcQ14[kSilkMaxLpcOrder + kSilkMaxSubFrameLength] = {};
    std::memcpy(sLpcQ14, ch.lpcHistoryQ14, sizeof(int32_t) * kSilkMaxLpcOrder);
    int16_t sLtp[kSilkMaxFrameLength + kSilkMaxSubFrameLength] = {};
    int32_t sLtpQ15[2 * kSilkMaxFrameLength + 16] = {};
    int32_t prevGain = ch.prevGainQ16;
    int32_t sLtpIndex = ch.ltpMemLength;
    const int32_t* excitationPtr = excitation;
    int16_t* outPtr = out;

    for (int32_t k = 0; k < ch.nbSubframes; ++k) {
        const int32_t gain = ch.gainsQ16[k];
        int32_t invGain = Inverse32VarQ(gain, 47);
        int32_t gainAdj = 1 << 16;
        if (gain != prevGain && prevGain != 0) {
            gainAdj = Div32VarQ(prevGain, gain, 16);
            for (int32_t i = 0; i < kSilkMaxLpcOrder; ++i) {
                sLpcQ14[i] = SmulWw(gainAdj, sLpcQ14[i]);
            }
        }
        prevGain = gain;
        const int32_t gainQ10 = gain >> 6;
        const int32_t* ltpCoef = &ch.ltpCoefQ14[k * kSilkLtpOrder];
        const int32_t* lpcCoef = ch.lpcQ12[k >> 1];
        int32_t lag = 0;

        if (ch.signalType == kSilkTypeVoiced) {
            lag = ch.pitchLags[k];
            if (k == 0 || (k == 2 && ch.nlsfInterpCoefQ2 < 4)) {
                int32_t startIndex = ch.ltpMemLength - lag - order - kSilkLtpOrder / 2;
                if (startIndex < 0) startIndex = 0;
                if (k == 2) {
                    std::memcpy(&ch.outBuf[ch.ltpMemLength], out,
                                sizeof(int16_t) * 2 * subframeLength);
                }
                LpcAnalysisFilter(&sLtp[startIndex], &ch.outBuf[startIndex + k * subframeLength],
                                  lpcCoef, ch.ltpMemLength - startIndex, order);
                if (k == 0) {
                    invGain = static_cast<int32_t>(
                            static_cast<uint32_t>(SmulWb(invGain, ch.ltpScaleQ14)) << 2);
                }
                for (int32_t i = 0; i < lag + kSilkLtpOrder / 2; ++i) {
                    sLtpQ15[sLtpIndex - i - 1] =
                            SmulWb(invGain, sLtp[ch.ltpMemLength - i - 1]);
                }
            } else if (gainAdj != 1 << 16) {
                for (int32_t i = 0; i < lag + kSilkLtpOrder / 2; ++i) {
                    sLtpQ15[sLtpIndex - i - 1] = SmulWw(gainAdj, sLtpQ15[sLtpIndex - i - 1]);
                }
            }
        }

        const int32_t* pres;
        int32_t presBuffer[kSilkMaxSubFrameLength];
        if (ch.signalType == kSilkTypeVoiced) {
            const int32_t* predictor = &sLtpQ15[sLtpIndex - lag + kSilkLtpOrder / 2];
            for (int32_t i = 0; i < subframeLength; ++i) {
                int32_t ltpPredQ13 = 2;
                ltpPredQ13 = SmlaWb(ltpPredQ13, predictor[0], ltpCoef[0]);
                ltpPredQ13 = SmlaWb(ltpPredQ13, predictor[-1], ltpCoef[1]);
                ltpPredQ13 = SmlaWb(ltpPredQ13, predictor[-2], ltpCoef[2]);
                ltpPredQ13 = SmlaWb(ltpPredQ13, predictor[-3], ltpCoef[3]);
                ltpPredQ13 = SmlaWb(ltpPredQ13, predictor[-4], ltpCoef[4]);
                ++predictor;
                const int32_t presQ14 = static_cast<int32_t>(
                        static_cast<uint32_t>(excitationPtr[i]) +
                        (static_cast<uint32_t>(ltpPredQ13) << 1));
                presBuffer[i] = presQ14;
                sLtpQ15[sLtpIndex] = static_cast<int32_t>(static_cast<uint32_t>(presQ14) << 1);
                ++sLtpIndex;
            }
            pres = presBuffer;
        } else {
            pres = excitationPtr;
        }

        for (int32_t i = 0; i < subframeLength; ++i) {
            int32_t lpcPredQ10 = order >> 1;
            for (int32_t j = 0; j < order; ++j) {
                lpcPredQ10 = SmlaWb(lpcPredQ10, sLpcQ14[kSilkMaxLpcOrder + i - j - 1], lpcCoef[j]);
            }
            sLpcQ14[kSilkMaxLpcOrder + i] = AddSat32(
                    pres[i], LshiftSat32(lpcPredQ10, 4));
            outPtr[i] = Sat16(RshiftRound(
                    SmulWw(sLpcQ14[kSilkMaxLpcOrder + i], gainQ10), 8));
        }
        std::memcpy(sLpcQ14, &sLpcQ14[subframeLength], sizeof(int32_t) * kSilkMaxLpcOrder);
        excitationPtr += subframeLength;
        outPtr += subframeLength;
    }

    std::memcpy(ch.lpcHistoryQ14, sLpcQ14, sizeof(int32_t) * kSilkMaxLpcOrder);
    ch.prevGainQ16 = prevGain;
    if (ch.ltpMemLength > ch.frameLength) {
        std::memmove(ch.outBuf, ch.outBuf + ch.frameLength,
                     sizeof(int16_t) * (ch.ltpMemLength - ch.frameLength));
    }
    std::memcpy(ch.outBuf + (ch.ltpMemLength - ch.frameLength), out,
                sizeof(int16_t) * ch.frameLength);
}

void OpusSilkDecoder::stereoMsToLr(int16_t* left, int16_t* right, const int32_t* predQ13,
                                   int32_t fsKhz, int32_t frameLength) {
    int16_t x1[kSilkMaxFrameLength + 2];
    int16_t x2[kSilkMaxFrameLength + 2];
    std::memcpy(x1, stereoMid_, sizeof(stereoMid_));
    std::memcpy(x2, stereoSide_, sizeof(stereoSide_));
    std::memcpy(x1 + 2, left, sizeof(int16_t) * frameLength);
    std::memcpy(x2 + 2, right, sizeof(int16_t) * frameLength);
    std::memcpy(stereoMid_, x1 + frameLength, sizeof(stereoMid_));
    std::memcpy(stereoSide_, x2 + frameLength, sizeof(stereoSide_));

    const int32_t interpolation = 5 * fsKhz;
    const int32_t denom = 65536 / interpolation;
    int32_t pred0 = stereoPredQ13_[0];
    int32_t pred1 = stereoPredQ13_[1];
    const int32_t delta0 = RshiftRound(SmulBb(predQ13[0] - pred0, denom), 16);
    const int32_t delta1 = RshiftRound(SmulBb(predQ13[1] - pred1, denom), 16);
    int32_t n = 0;
    for (; n < interpolation; ++n) {
        pred0 += delta0;
        pred1 += delta1;
        int32_t sum = static_cast<int32_t>(
                static_cast<uint32_t>(x1[n] + static_cast<int32_t>(x1[n + 2]) +
                                      (static_cast<int32_t>(x1[n + 1]) << 1))
                << 9);
        sum = SmlaWb(static_cast<int32_t>(static_cast<uint32_t>(x2[n + 1]) << 8), sum, pred0);
        sum = SmlaWb(sum, static_cast<int32_t>(static_cast<uint32_t>(x1[n + 1]) << 11), pred1);
        x2[n + 1] = Sat16(RshiftRound(sum, 8));
    }
    pred0 = predQ13[0];
    pred1 = predQ13[1];
    for (; n < frameLength; ++n) {
        int32_t sum = static_cast<int32_t>(
                static_cast<uint32_t>(x1[n] + static_cast<int32_t>(x1[n + 2]) +
                                      (static_cast<int32_t>(x1[n + 1]) << 1))
                << 9);
        sum = SmlaWb(static_cast<int32_t>(static_cast<uint32_t>(x2[n + 1]) << 8), sum, pred0);
        sum = SmlaWb(sum, static_cast<int32_t>(static_cast<uint32_t>(x1[n + 1]) << 11), pred1);
        x2[n + 1] = Sat16(RshiftRound(sum, 8));
    }
    stereoPredQ13_[0] = predQ13[0];
    stereoPredQ13_[1] = predQ13[1];

    for (int32_t i = 0; i < frameLength; ++i) {
        const int32_t sum = x1[i + 1] + static_cast<int32_t>(x2[i + 1]);
        const int32_t diff = x1[i + 1] - static_cast<int32_t>(x2[i + 1]);
        left[i] = Sat16(sum);
        right[i] = Sat16(diff);
    }
}

int32_t OpusSilkDecoder::decodeFrame(OpusRangeDecoder& ec, int32_t frameSamples48k, bool stereo,
                                     int32_t bandwidth, float* pcm) {
    const int32_t durationMs = frameSamples48k / 48;
    const int32_t fsKhz = bandwidth == 0 ? 8 : (bandwidth == 1 ? 12 : 16);
    int32_t nbSubframes;
    int32_t nbInternal;
    if (durationMs == 10) {
        nbSubframes = 2;
        nbInternal = 1;
    } else if (durationMs == 20) {
        nbSubframes = 4;
        nbInternal = 1;
    } else if (durationMs == 40) {
        nbSubframes = 4;
        nbInternal = 2;
    } else if (durationMs == 60) {
        nbSubframes = 4;
        nbInternal = 3;
    } else {
        return kHeaderOutOfRange;
    }

    const int32_t internalChannels = stereo ? 2 : 1;
    for (int32_t n = 0; n < internalChannels; ++n) {
        SilkChannelState& channel = channels_[n];
        const bool fsChanged = channel.fsKhz != fsKhz || channel.nbSubframes != nbSubframes;
        channel.nbSubframes = nbSubframes;
        if (fsChanged) setChannelFs(channel, fsKhz, false);
        channel.frameLength = channel.nbSubframes * channel.subframeLength;
        channel.nFramesPerPacket = nbInternal;
        channel.nFramesDecoded = 0;
    }
    if (stereo && previousInternalChannels_ != 2) {
        SilkChannelState& side = channels_[1];
        std::memset(side.outBuf, 0, sizeof(side.outBuf));
        std::memset(side.lpcHistoryQ14, 0, sizeof(side.lpcHistoryQ14));
        side.lagPrev = 100;
        side.lastGainIndex = 10;
        side.ecPrevSignalType = kSilkTypeNoVoiceActivity;
        side.firstFrameAfterReset = true;
        std::memset(stereoMid_, 0, sizeof(stereoMid_));
        std::memset(stereoSide_, 0, sizeof(stereoSide_));
        stereoPredQ13_[0] = stereoPredQ13_[1] = 0;
        previousMidOnly_ = false;
    }
    previousInternalChannels_ = internalChannels;

    for (int32_t n = 0; n < internalChannels; ++n) {
        SilkChannelState& channel = channels_[n];
        for (int32_t i = 0; i < nbInternal; ++i) {
            channel.vadFlags[i] = ec.decodeBitLogp(1) != 0;
        }
        channel.lbrrFlag = ec.decodeBitLogp(1) != 0;
    }
    for (int32_t n = 0; n < internalChannels; ++n) {
        SilkChannelState& channel = channels_[n];
        std::memset(channel.lbrrFlags, 0, sizeof(channel.lbrrFlags));
        if (channel.lbrrFlag) {
            if (nbInternal == 1) {
                channel.lbrrFlags[0] = true;
            } else {
                const uint8_t* cdf = nbInternal == 2 ? kLbrrFlags2Icdf : kLbrrFlags3Icdf;
                const int32_t symbol = ec.decodeIcdf(cdf, 8) + 1;
                for (int32_t i = 0; i < nbInternal; ++i) {
                    channel.lbrrFlags[i] = ((symbol >> i) & 1) != 0;
                }
            }
        }
    }

    for (int32_t i = 0; i < nbInternal; ++i) {
        for (int32_t n = 0; n < internalChannels; ++n) {
            SilkChannelState& channel = channels_[n];
            if (!channel.lbrrFlags[i]) continue;
            int32_t lbrrPredQ13[2];
            if (internalChannels == 2 && n == 0) {
                decodeStereoPred(ec, lbrrPredQ13);
                if (!channels_[1].lbrrFlags[i]) decodeMidOnly(ec);
            }
            const int32_t cond = (i > 0 && channel.lbrrFlags[i - 1])
                                         ? kSilkCodeConditionally
                                         : kSilkCodeIndependently;
            channel.nFramesDecoded = i;
            decodeIndices(channel, ec, i, true, cond);
            int16_t pulses[kSilkMaxFrameLength + 16];
            decodePulses(ec, pulses, channel.signalType, channel.quantOffsetType,
                         channel.frameLength);
        }
    }

    const int32_t perInterval = frameSamples48k / nbInternal;
    int32_t predQ13[2] = {0, 0};
    bool midOnly = false;
    bool prevMidOnly = previousMidOnly_;
    for (int32_t i = 0; i < nbInternal; ++i) {
        if (internalChannels == 2) {
            decodeStereoPred(ec, predQ13);
            midOnly = channels_[1].vadFlags[i] ? false : (decodeMidOnly(ec) != 0);
        }
        if (internalChannels == 2 && !midOnly && prevMidOnly) {
            SilkChannelState& side = channels_[1];
            std::memset(side.outBuf, 0, sizeof(side.outBuf));
            std::memset(side.lpcHistoryQ14, 0, sizeof(side.lpcHistoryQ14));
            side.lagPrev = 100;
            side.lastGainIndex = 10;
            side.ecPrevSignalType = kSilkTypeNoVoiceActivity;
            side.firstFrameAfterReset = true;
        }
        const bool hasSide = !midOnly;
        int16_t midFrame[kSilkMaxFrameLength] = {};
        int16_t sideFrame[kSilkMaxFrameLength] = {};
        for (int32_t n = 0; n < internalChannels; ++n) {
            if (n == 0 || hasSide) {
                SilkChannelState& channel = channels_[n];
                int32_t cond;
                if (i <= 0) {
                    cond = kSilkCodeIndependently;
                } else if (n > 0 && prevMidOnly) {
                    cond = kSilkCodeIndependentlyNoLtpScaling;
                } else {
                    cond = kSilkCodeConditionally;
                }
                channel.nFramesDecoded = i;
                decodeIndices(channel, ec, i, false, cond);
                int16_t pulses[kSilkMaxFrameLength + 16];
                decodePulses(ec, pulses, channel.signalType, channel.quantOffsetType,
                             channel.frameLength);
                decodeParameters(channel, cond);
                decodeCore(channel, pulses, n == 0 ? midFrame : sideFrame);
            }
        }

        float* dst = pcm + static_cast<size_t>(i) * perInterval * outputChannels_;
        const int32_t fs = channels_[0].fsKhz;
        const int32_t length = channels_[0].frameLength;
        if (internalChannels == 2 && outputChannels_ == 2) {
            stereoMsToLr(midFrame, sideFrame, predQ13, fs, length);
            channels_[0].resampler.process(midFrame, length, dst, 2);
            channels_[1].resampler.process(sideFrame, length, dst + 1, 2);
        } else if (internalChannels == 2) {
            channels_[0].resampler.process(midFrame, length, dst, 1);
        } else if (outputChannels_ == 1) {
            channels_[0].resampler.process(midFrame, length, dst, 1);
        } else {
            float mono[960];
            channels_[0].resampler.process(midFrame, length, mono, 1);
            for (int32_t j = 0; j < perInterval; ++j) {
                dst[2 * j] = mono[j];
                dst[2 * j + 1] = mono[j];
            }
        }

        prevMidOnly = midOnly;
        for (int32_t n = 0; n < internalChannels; ++n) channels_[n].nFramesDecoded = i + 1;
    }
    previousMidOnly_ = prevMidOnly;
    lossCount_ = 0;
    return frameSamples48k;
}

int32_t OpusSilkDecoder::conceal(int32_t frameSamples48k, bool stereo, float* pcm) {
    // 与 libopus 的 silk_PLC 对应：保持上一帧的线性预测滤波与增益，用历史激励做外推；
    // 连续丢包时逐帧衰减，避免一直"嗡嗡"响。时间轴照常推进。
    (void) stereo;
    if (frameSamples48k <= 0) return kHeaderOutOfRange;
    ++lossCount_;
    const int32_t length = channels_[0].frameLength;
    if (length <= 0) {
        for (int32_t i = 0; i < frameSamples48k * outputChannels_; ++i) pcm[i] = 0.0f;
        return frameSamples48k;
    }
    SilkChannelState& channel = channels_[0];
    const int32_t order = channel.lpcOrder;
    const int32_t subframeLength = channel.subframeLength;
    const int32_t subframes = channel.nbSubframes;
    // 每多丢一帧，增益再降一档，最长连续丢 5 帧衰减到几乎静音
    const float fade = lossCount_ > 1 ? (lossCount_ > 5 ? 0.0f : std::pow(0.8f, static_cast<float>(lossCount_ - 1))) : 1.0f;
    int16_t out[kSilkMaxFrameLength];
    int32_t sLpcQ14[kSilkMaxLpcOrder + kSilkMaxSubFrameLength] = {};
    std::memcpy(sLpcQ14, channel.lpcHistoryQ14, sizeof(int32_t) * kSilkMaxLpcOrder);
    for (int32_t k = 0; k < subframes; ++k) {
        // 用上一帧最后一个子帧的 LPC 与增益做外推
        const int32_t* lpcCoef = channel.lpcQ12[1];
        const int32_t gain = channel.gainsQ16[k < subframes ? k : subframes - 1];
        const float gainScale = static_cast<float>(gain) / 65536.0f;
        int16_t* outPtr = out + k * subframeLength;
        for (int32_t n = 0; n < subframeLength; ++n) {
            int32_t acc = 0;
            for (int32_t i = 0; i < order; ++i) {
                acc += static_cast<int32_t>(
                        (static_cast<int64_t>(lpcCoef[i]) * sLpcQ14[n + i]) >> 12);
            }
            const int32_t value = static_cast<int32_t>(acc * gainScale * fade);
            const int32_t clamped = value > 32767 ? 32767 : (value < -32768 ? -32768 : value);
            sLpcQ14[n + order] = clamped << 14;
            outPtr[n] = static_cast<int16_t>(clamped);
        }
        std::memcpy(sLpcQ14, sLpcQ14 + subframeLength, sizeof(int32_t) * order);
    }
    std::memcpy(channel.lpcHistoryQ14, sLpcQ14, sizeof(int32_t) * order);
    const int32_t perInterval = frameSamples48k;
    float* dst = pcm;
    if (outputChannels_ == 2) {
        channel.resampler.process(out, length, dst, 2);
        for (int32_t j = 0; j < perInterval; ++j) dst[2 * j + 1] = dst[2 * j];
    } else {
        channel.resampler.process(out, length, dst, 1);
    }
    // 推进 LTP 历史，连续丢包时外推才不会读到过期样本
    std::memmove(channel.outBuf, channel.outBuf + length,
                 sizeof(int16_t) * (channel.ltpMemLength - length));
    std::memcpy(channel.outBuf + channel.ltpMemLength - length, out,
                sizeof(int16_t) * length);
    return frameSamples48k;
}

}  // namespace echotide




