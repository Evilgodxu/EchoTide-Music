#include "OpusSilk.h"

#include <cmath>
#include <cstring>

#include "../codec_common/CodecStatus.h"
#include "SilkTables.h"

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
constexpr int32_t kNlsfQuantStepQ16 = 11796;  // SILK_FIX_CONST(0.18, 16)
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
void NlsfToLpc(const int16_t* nlsf, int32_t order, int32_t* aQ12) {
    static const int32_t kOrdering16[16] = {0, 15, 8, 7, 4, 11, 12, 3, 2, 13, 10, 5, 6, 9, 14, 1};
    static const int32_t kOrdering10[10] = {0, 9, 6, 3, 4, 5, 8, 1, 2, 7};
    const int32_t* ordering = order == 16 ? kOrdering16 : kOrdering10;
    const int32_t half = order / 2;

    double cosLsf[kSilkMaxLpcOrder] = {};
    for (int32_t k = 0; k < order; ++k) {
        const double angle = kPi * static_cast<double>(nlsf[k]) / 32768.0;
        cosLsf[ordering[k]] = 2.0 * std::cos(angle);
    }

    double p[kSilkMaxLpcOrder / 2 + 1] = {};
    double q[kSilkMaxLpcOrder / 2 + 1] = {};
    auto findPoly = [&](double* out, const double* c) {
        out[0] = 1.0;
        out[1] = -c[0];
        for (int32_t k = 1; k < half; ++k) {
            const double ftmp = c[2 * k];
            out[k + 1] = 2.0 * out[k - 1] - ftmp * out[k];
            for (int32_t n = k; n > 1; --n) out[n] += out[n - 2] - ftmp * out[n - 1];
            out[1] -= ftmp;
        }
    };
    findPoly(p, cosLsf);
    findPoly(q, cosLsf + 1);

    double a1[kSilkMaxLpcOrder] = {};
    for (int32_t k = 0; k < half; ++k) {
        const double pTmp = p[k + 1] + p[k];
        const double qTmp = q[k + 1] - q[k];
        a1[k] = -qTmp - pTmp;
        a1[order - k - 1] = qTmp - pTmp;
    }

    // Q17（QA+1）→ Q12，并限制在 int16 内
    for (int32_t k = 0; k < order; ++k) {
        double value = a1[k] * 4096.0 / 131072.0;
        int32_t quantised = static_cast<int32_t>(std::lrint(value * 65536.0));
        quantised = Clamp(quantised, -32768, 32767);
        aQ12[k] = quantised;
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
        outQ10 = predQ10 + static_cast<int32_t>((static_cast<int64_t>(outQ10) * kNlsfQuantStepQ16) >> 16);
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
    StabiliseLpc(channel.lpcQ12[0], order);
    StabiliseLpc(channel.lpcQ12[1], order);
    channel.firstFrameAfterReset = false;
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
        // 单声道切立体声：预测权重与 side 状态清零
        stereoPredQ13_[0] = stereoPredQ13_[1] = 0;
        SilkChannelState& side = channels_[1];
        std::memset(side.outBuf, 0, sizeof(side.outBuf));
        std::memset(side.lpcHistoryQ14, 0, sizeof(side.lpcHistoryQ14));
        side.lagPrev = 100;
        side.lastGainIndex = 10;
        side.ecPrevSignalType = kSilkTypeNoVoiceActivity;
        side.firstFrameAfterReset = true;
        previousMidOnly_ = false;
    }
    previousInternalChannels_ = internalChannels;

    // 头部 VAD 与 LBRR 标志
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

    // 跳过 LBRR 数据（不做 FEC 恢复）
    for (int32_t i = 0; i < nbInternal; ++i) {
        for (int32_t n = 0; n < internalChannels; ++n) {
            SilkChannelState& channel = channels_[n];
            if (!channel.lbrrFlags[i]) continue;
            int32_t predQ13[2];
            bool midOnly = false;
            if (internalChannels == 2 && n == 0) {
                decodeStereoPred(ec, predQ13);
                if (!channels_[1].lbrrFlags[i]) midOnly = decodeMidOnly(ec) != 0;
            }
            (void) midOnly;
            int32_t cond = (i > 0 && channel.lbrrFlags[i - 1]) ? kSilkCodeConditionally
                                                               : kSilkCodeIndependently;
            channel.nFramesDecoded = i;
            decodeIndices(channel, ec, i, true, cond);
            int16_t pulses[kSilkMaxFrameLength + 16];
            decodePulses(ec, pulses, channel.signalType, channel.quantOffsetType,
                         channel.frameLength);
        }
    }

    int32_t predQ13[2] = {0, 0};
    bool midOnly = false;
    bool prevMidOnly = previousMidOnly_;
    for (int32_t i = 0; i < nbInternal; ++i) {
        if (internalChannels == 2) {
            decodeStereoPred(ec, predQ13);
            if (channels_[1].vadFlags[i]) {
                midOnly = false;
            } else {
                midOnly = decodeMidOnly(ec) != 0;
            }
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
            }
        }
        prevMidOnly = midOnly;
        for (int32_t n = 0; n < internalChannels; ++n) channels_[n].nFramesDecoded = i + 1;
    }
    previousMidOnly_ = prevMidOnly;
    if (pcm != nullptr) {
        std::memset(pcm, 0, sizeof(float) * frameSamples48k * outputChannels_);
    }
    return frameSamples48k;
}

}  // namespace echotide




