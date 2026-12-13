#include "Mp3DecoderCore.h"

#include <atomic>
#include <cmath>
#include <cstdlib>
#include <cstring>

namespace echotide {

namespace {

constexpr double kPi = 3.14159265358979323846;

/** 整数 |is|^(4/3)：0..15 的精确常数，更大的值查全表 */
const float kPow43Small[16] = {
    0.0f, 1.0f, 2.5198421f, 4.3267487f, 6.3496042f,
    8.5498797f, 10.9027236f, 13.3905178f, 16.0f, 18.7207542f,
    21.5443469f, 24.4637806f, 27.4731418f, 30.5673298f, 33.7413909f, 36.9908640f,
};

/** 全表上限：15 + 13 位 linbits 的最大值 */
constexpr int32_t kPow43Limit = 15 + (1 << 13);

/**
 * |is|^(4/3) 全表，首次使用时按与逐样本计算完全相同的算式生成。
 *
 * 大于 15 的样本在高码率流里很常见（linbits 展开），逐样本 cbrt 是热点。
 * 表用进程级指针 + 原子交接发布，不用函数内静态量：那会引入 __cxa_guard 一整套守卫运行时，
 * 实测把 libc++abi 的栈展开设施一并拖进包里，多出约 28 KB。
 */
std::atomic<float*> gPow43Table{nullptr};

const float* Pow43Table() {
    float* table = gPow43Table.load(std::memory_order_acquire);
    if (table != nullptr) return table;
    auto* fresh = static_cast<float*>(std::malloc(sizeof(float) * kPow43Limit));
    if (fresh == nullptr) return nullptr;
    for (int32_t i = 0; i < 16; ++i) fresh[i] = kPow43Small[i];
    for (int32_t i = 16; i < kPow43Limit; ++i) {
        const float magnitude = static_cast<float>(i);
        fresh[i] = magnitude * std::cbrt(magnitude);
    }
    float* expected = nullptr;
    if (gPow43Table.compare_exchange_strong(expected, fresh, std::memory_order_release,
                                            std::memory_order_acquire)) {
        return fresh;
    }
    // 输了竞争：另一线程先发布，丢掉自己这份
    std::free(fresh);
    return expected;
}

/** 采样率对应的比例因子带行号：MPEG-1 三档、MPEG-2 三档、MPEG-2.5 三档依次排 */
int32_t BandIndexOf(int32_t sampleRate) {
    switch (sampleRate) {
        case 44100: return 0;
        case 48000: return 1;
        case 32000: return 2;
        case 22050: return 3;
        case 24000: return 4;
        case 16000: return 5;
        case 11025: return 6;
        case 12000: return 7;
        case 8000: return 8;
        default: return -1;
    }
}

const int32_t kBitrateMpeg1[16] = {
    0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0,
};

const int32_t kBitrateLsf[16] = {
    0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0,
};

const int32_t kSampleRateMpeg1[3] = {44100, 48000, 32000};
const int32_t kSampleRateMpeg2[3] = {22050, 24000, 16000};
const int32_t kSampleRateMpeg25[3] = {11025, 12000, 8000};

/** 2^(exponent/4) 的四个小数档 */
const float kQuarterScale[4] = {1.0f, 1.1892071f, 1.4142136f, 1.6817929f};

/** 合成输出的定标：ISO 链条本身的增益，与反量化、IMDCT 的归一化合在一起 */
constexpr float kOutputScale = 1.0f;

/** 反量化里 1/sqrt(2) 的显式写法，用于 MS 蝶形 */
constexpr float kInvSqrt2 = 0.70710678f;

/** 最后一个长块带的序号；它的强度立体声位置沿用前一带的比例因子 */
constexpr int32_t kLastLongBand = 21;

/** 把 LSF 的 scalefac_compress 按 3/4/5/6 进制拆出一段 */
int32_t SplitOne(int32_t count, int32_t value, int32_t* remainder) {
    int32_t result = 0;
    if (count == 3) {
        const int32_t quotient = (value * 171) >> 9;
        result = value - 3 * quotient;
        value = quotient;
    } else if (count == 4) {
        result = value & 3;
        value >>= 2;
    } else if (count == 5) {
        const int32_t quotient = (value * 205) >> 10;
        result = value - 5 * quotient;
        value = quotient;
    } else if (count == 6) {
        const int32_t quotient = (value * 171) >> 10;
        result = value - 6 * quotient;
        value = quotient;
    }
    *remainder = value;
    return result;
}

void SplitScalefactors(int32_t* slen, int32_t value, int32_t n1, int32_t n2, int32_t n3) {
    slen[3] = SplitOne(n3, value, &value);
    slen[2] = SplitOne(n2, value, &value);
    slen[1] = SplitOne(n1, value, &value);
    slen[0] = value;
}

/** 2^(exponent/4)：指数可为负，按四分之一档拆成移位与常数 */
float ExponentScale(int32_t exponent) {
    return kQuarterScale[exponent & 3] * std::ldexp(1.0f, exponent >> 2);
}

/** 9 点 SDCT-II 的蝶形常数：-2cos(8π/9)、-2cos(4π/9)、… 与两根正弦项 */
constexpr float kSdct9Constants[7] = {
    -1.7320508075688772f,  // -sqrt(3)
    1.8793852415718166f,   // -2cos(8π/9)
    -0.3472963553338608f,  // -2cos(4π/9)
    -1.5320888862379560f,  // -2cos(2π/9)
    -0.6840402866513378f,  // -2sin(8π/9)
    -1.9696155060244160f,  // -2sin(4π/9)
    -1.2855752193730785f,  // -2sin(2π/9)
};

/**
 * 9 点 SDCT-II：输入 x[0..9]，输出落在 y 的偶数下标（y[0]..y[16]）。
 *
 * 这是 IMDCT 36 点分解到最内层的形式，按 Lee 的蝶形把 9 点变换写成 20 个加减与
 * 8 次乘常数，取代直接矩阵乘的 81 次乘加。
 */
void Sdct9(const float* x, float* y) {
    const float a01 = x[3] + x[5];
    const float a02 = x[3] - x[5];
    const float a03 = x[6] + x[2];
    const float a04 = x[6] - x[2];
    const float a05 = x[1] + x[7];
    const float a06 = x[1] - x[7];
    const float a07 = x[8] + x[0];
    const float a08 = x[8] - x[0];

    const float a09 = x[4] + a05;
    const float a10 = a01 + a03;
    const float a11 = a10 + a07;
    const float a12 = a03 - a07;
    const float a13 = a01 - a07;
    const float a14 = a01 - a03;
    const float a15 = a02 - a04;
    const float a16 = a15 + a08;
    const float a17 = a04 + a08;
    const float a18 = a02 - a08;
    const float a19 = a02 + a04;
    const float a20 = 2.0f * x[4] - a05;

    const float m1 = kSdct9Constants[0] * a06;
    const float m2 = kSdct9Constants[1] * a12;
    const float m3 = kSdct9Constants[2] * a13;
    const float m4 = kSdct9Constants[3] * a14;
    const float m5 = kSdct9Constants[0] * a16;
    const float m6 = kSdct9Constants[4] * a17;
    const float m7 = kSdct9Constants[5] * a18;
    const float m8 = kSdct9Constants[6] * a19;

    const float a21 = a20 + m2;
    const float a22 = a20 - m2;
    const float a23 = a20 + m3;
    const float a24 = m1 + m6;
    const float a25 = m1 - m6;
    const float a26 = m1 + m7;

    y[0] = a09 + a11;
    y[2] = m8 - a26;
    y[4] = m4 - a21;
    y[6] = m5;
    y[8] = a22 - m3;
    y[10] = a25 - m7;
    y[12] = a11 - 2.0f * a09;
    y[14] = a24 + m8;
    y[16] = a23 + m4;
}

/** 18 点 SDCT-II：拆成偶对称与奇对称两个 9 点变换，再用差分合并到 y[0..18] */
void Sdct18(const float* x, float* y) {
    // 奇样本的预乘：2cos(π(2m+1)/36)
    constexpr float kOddScale[9] = {
        1.9923893961834911f, 1.9318516525781366f, 1.8126155740732999f,
        1.6383040885779836f, 1.4142135623730951f, 1.1471528727020923f,
        0.8452365234813989f, 0.5176380902050419f, 0.1743114854953163f,
    };

    float even[9];
    float odd[9];
    for (int32_t i = 0; i < 9; ++i) {
        even[i] = x[i] + x[17 - i];
        odd[i] = kOddScale[i] * (x[i] - x[17 - i]);
    }

    Sdct9(even, y);
    Sdct9(odd, y + 1);
    for (int32_t i = 3; i < 18; i += 2) y[i] -= y[i - 2];
}

/** 18 点 DCT-IV：先换成 SDCT-II，再用差分把结果变回 DCT-IV */
void DctIv18(const float* x, float* y) {
    // 输入预乘：2cos(π(2m+1)/72)
    constexpr float kInputScale[18] = {
        1.9980964431637156f, 1.9828897227476208f, 1.9525920142398667f,
        1.9074339014964539f, 1.8477590650225735f, 1.7740216663564434f,
        1.6867828916257714f, 1.5867066805824706f, 1.4745546736202479f,
        1.3511804152313207f, 1.2175228580174413f, 1.0745992166936478f,
        0.9234972264700677f, 0.7653668647301797f, 0.6014115990085461f,
        0.4328792278762058f, 0.2610523844401030f, 0.0872387747306720f,
    };

    float samples[18];
    for (int32_t i = 0; i < 18; ++i) samples[i] = kInputScale[i] * x[i];
    Sdct18(samples, y);
    y[0] *= 0.5f;
    for (int32_t i = 1; i < 18; ++i) y[i] = y[i] * 0.5f - y[i - 1];
}

/**
 * 36 点 IMDCT 的前半与后半：前半直接输出，后半留给下一帧重叠。
 *
 * DCT-IV 的输出按 IMDCT 的对称性重排为四段（9/9/9/9），后两段是下一帧的重叠窗。
 */
void LongImdct(const float* spectrum, const float* window, float* firstHalf, float* secondHalf) {
    float dct[18];
    DctIv18(spectrum, dct);
    for (int32_t i = 0; i < 9; ++i) firstHalf[i] = dct[9 + i] * window[i];
    for (int32_t i = 9; i < 18; ++i) firstHalf[i] = -dct[26 - i] * window[i];
    for (int32_t i = 18; i < 27; ++i) secondHalf[i - 18] = -dct[26 - i] * window[i];
    for (int32_t i = 27; i < 36; ++i) secondHalf[i - 18] = -dct[i - 27] * window[i];
}

/**
 * 三段 12 点 IMDCT 加窗与重叠相加。
 *
 * 12 点 IMDCT 有一半输出可由另一半推出，因此只算 6 点（half 是对应 6 个余弦行），
 * 再按对称关系把左右两半铺到 36 点时间槽里。
 */
void ShortImdct(const float* spectrum, const float* window, const float (*half)[6],
                float* time) {
    std::memset(time, 0, sizeof(float) * 36);
    for (int32_t w = 0; w < 3; ++w) {
        for (int32_t i = 0; i < 3; ++i) {
            float left = 0.0f;
            float right = 0.0f;
            for (int32_t k = 0; k < 6; ++k) {
                const float sample = spectrum[3 * k + w];
                left += sample * half[i][k];
                right += sample * half[i + 3][k];
            }
            time[6 + 6 * w + 2 - i] += -left * window[2 - i];
            time[6 + 6 * w + 3 + i] += left * window[3 + i];
            time[6 + 6 * w + 6 + i] += right * window[6 + i];
            time[6 + 6 * w + 11 - i] += right * window[11 - i];
        }
    }
}

/** 4 点 DCT 分解：t[base..base+4] 原位更新，供 32 点 DCT 的递归层级复用 */
void Dct4Stage(float* t, int32_t base) {
    const float s0 = t[base] + t[base + 3];
    const float s1 = t[base + 1] + t[base + 2];
    const float s2 = (t[base] - t[base + 3]) * 0.5411961001461970f;    // 1/(2cos(π/8))
    const float s3 = (t[base + 1] - t[base + 2]) * 1.3065629648763764f;  // 1/(2cos(3π/8))
    const float t0 = s0 + s1;
    const float t1 = (s0 - s1) * 0.7071067811865475f;
    const float t2 = s2 + s3;
    const float t3 = (s2 - s3) * 0.7071067811865475f;
    t[base] = t0;
    t[base + 1] = t2 + t3;
    t[base + 2] = t1;
    t[base + 3] = t3;
}

/**
 * 32 点 DCT（Lee 快速算法）：蝶形递归展开成常量加减与 31 次乘常数。
 *
 * 多相合成的矩阵运算按 ISO 是 2048 次乘法，换成 32 点 DCT 后只剩几百次运算，
 * 再按 MDCT 的对称性把 32 点结果铺成 64 点。
 */
void Dct32(const float* x, float* y) {
    // 各层 1/(2cos(π(2i+1)/N))，N 为该层点数
    constexpr float kCos16[16] = {
        0.5006029982351963f, 0.5054709598975436f, 0.5154473099226246f,
        0.5310425910897841f, 0.5531038960344445f, 0.5829349682061339f,
        0.6225041230356648f, 0.6748083414550057f, 0.7445362710022986f,
        0.8393496454155268f, 0.9725682378619608f, 1.1694399334328847f,
        1.4841646163141662f, 2.0577810099534108f, 3.4076084184687190f,
        10.1900081235480329f,
    };
    constexpr float kCos8[8] = {
        0.5024192861881557f, 0.5224986149396889f, 0.5669440348163577f,
        0.6468217833599901f, 0.7881546234512502f, 1.0606776859903471f,
        1.7224470982383342f, 5.1011486186891553f,
    };
    constexpr float kCos4[4] = {
        0.5097955791041592f, 0.6013448869350453f,
        0.8999762231364156f, 2.5629154477415055f,
    };

    float t0[32];
    for (int32_t i = 0; i < 16; ++i) {
        t0[i] = x[i] + x[31 - i];
        t0[16 + i] = (x[i] - x[31 - i]) * kCos16[i];
    }

    // 两个 16 点半段走同一套递归，只是回填到 t0 的前半或后半
    for (int32_t offset = 0; offset < 32; offset += 16) {
        float t1[16];
        for (int32_t i = 0; i < 8; ++i) {
            t1[i] = t0[offset + i] + t0[offset + 15 - i];
            t1[8 + i] = (t0[offset + i] - t0[offset + 15 - i]) * kCos8[i];
        }
        for (int32_t base = 0; base < 16; base += 8) {
            float t2[8];
            for (int32_t i = 0; i < 4; ++i) {
                t2[i] = t1[base + i] + t1[base + 7 - i];
                t2[4 + i] = (t1[base + i] - t1[base + 7 - i]) * kCos4[i];
            }
            Dct4Stage(t2, 0);
            Dct4Stage(t2, 4);
            for (int32_t i = 0; i < 3; ++i) {
                t1[base + 2 * i] = t2[i];
                t1[base + 2 * i + 1] = t2[4 + i] + t2[5 + i];
            }
            t1[base + 6] = t2[3];
            t1[base + 7] = t2[7];
        }
        for (int32_t i = 0; i < 7; ++i) {
            t0[offset + 2 * i] = t1[i];
            t0[offset + 2 * i + 1] = t1[8 + i] + t1[9 + i];
        }
        t0[offset + 14] = t1[7];
        t0[offset + 15] = t1[15];
    }

    for (int32_t i = 0; i < 15; ++i) {
        y[2 * i] = t0[i];
        y[2 * i + 1] = t0[16 + i] + t0[17 + i];
    }
    y[30] = t0[15];
    y[31] = t0[31];
}

}  // namespace

Mp3DecoderCore::Mp3DecoderCore(const Mp3Config& config)
    : channelCount_(config.channelCount == 1 ? 1 : 2),
      sampleRate_(config.sampleRate),
      bandIndex_(BandIndexOf(config.sampleRate)),
      lsf_(config.sampleRate < 32000) {
    // 短块 IMDCT 的半个余弦表：12 点输出有对称性，只留中间 6 行，构造时算一次
    for (int32_t i = 0; i < 6; ++i) {
        for (int32_t k = 0; k < 6; ++k) {
            shortImdctHalf_[i][k] = static_cast<float>(
                std::cos(kPi / 24.0 * static_cast<double>((2 * i + 13) * (2 * k + 1))));
        }
    }
    for (int32_t i = 0; i < 36; ++i) {
        const double base = std::sin(kPi * (i + 0.5) / 36.0);
        longWindow_[0][i] = static_cast<float>(base);
        // 起始窗：18..23 为 1，24..29 落到短窗形状，30 起为 0
        if (i >= 30) {
            longWindow_[1][i] = 0.0f;
        } else if (i >= 24) {
            longWindow_[1][i] = static_cast<float>(std::sin(kPi * (i - 18 + 0.5) / 12.0));
        } else if (i >= 18) {
            longWindow_[1][i] = 1.0f;
        } else {
            longWindow_[1][i] = static_cast<float>(base);
        }
        // 终止窗：0..5 为 0，6..11 从短窗形状升到 1，18 起回到长窗形状
        if (i < 6) {
            longWindow_[3][i] = 0.0f;
        } else if (i < 12) {
            longWindow_[3][i] = static_cast<float>(std::sin(kPi * (i - 6 + 0.5) / 12.0));
        } else if (i < 18) {
            longWindow_[3][i] = 1.0f;
        } else {
            longWindow_[3][i] = static_cast<float>(base);
        }
        longWindow_[2][i] = 0.0f;
    }
    for (int32_t i = 0; i < 12; ++i) {
        shortWindow_[i] = static_cast<float>(std::sin(kPi * (i + 0.5) / 12.0));
    }
    // LSF 的强度立体声表由指数生成：一对声道里一个是 1，另一个按 2^(-n/4) 衰减
    for (int32_t j = 0; j < 2; ++j) {
        for (int32_t i = 0; i < 32; ++i) {
            const int32_t exponent = -(j + 1) * ((i + 1) >> 1);
            const float value = static_cast<float>(std::exp2(exponent / 4.0));
            const int32_t parity = i & 1;
            isTableLsf_[j][parity ^ 1][i] = value;
            isTableLsf_[j][parity][i] = 1.0f;
        }
    }
    for (int32_t channel = 0; channel < kMaxChannels; ++channel) {
        planePointers_[channel] = planes_[channel];
    }
    reset();
}

Mp3DecoderCore::~Mp3DecoderCore() = default;

void Mp3DecoderCore::reset() {
    reservoirBytes_ = 0;
    consumed_ = 0;
    frameSamples_ = 0;
    std::memset(reservoir_, 0, sizeof(reservoir_));
    std::memset(overlap_, 0, sizeof(overlap_));
    std::memset(synthesisVec_, 0, sizeof(synthesisVec_));
    std::memset(synthesisFront_, 0, sizeof(synthesisFront_));
    std::memset(subbandTime_, 0, sizeof(subbandTime_));
    std::memset(planes_, 0, sizeof(planes_));
    std::memset(scalefac_, 0, sizeof(scalefac_));
    std::memset(isIllegal_, 0, sizeof(isIllegal_));
}

int32_t Mp3DecoderCore::readHeader(const uint8_t* data, int32_t length) {
    if (data == nullptr || length < 4) return kEmptyFrame;
    if (data[0] != 0xFF || (data[1] & 0xE0) != 0xE0) return kUnsupportedElement;

    const int32_t versionBits = (data[1] >> 3) & 0x03;
    // 版本位 01 保留，不解
    if (versionBits == 1) return kUnsupportedElement;
    header_.version = versionBits == 3 ? 1 : (versionBits == 2 ? 2 : 25);

    // 只解 Layer III（Layer I/II 是别的解析路径，平台也没有对应解码器可回落）
    const int32_t layerBits = (data[1] >> 1) & 0x03;
    if (layerBits != 1) return kUnsupportedElement;
    header_.hasCrc = (data[1] & 0x01) == 0 ? 1 : 0;

    const int32_t bitrateIndex = (data[2] >> 4) & 0x0F;
    const int32_t rateIndex = (data[2] >> 2) & 0x03;
    if (bitrateIndex == 0 || bitrateIndex == 15) return kHeaderOutOfRange;
    if (rateIndex == 3) return kHeaderOutOfRange;
    const int32_t padding = (data[2] >> 1) & 0x01;

    header_.channelMode = (data[3] >> 6) & 0x03;
    header_.modeExtension = (data[3] >> 4) & 0x03;
    header_.bitrateKbps = header_.version == 1 ? kBitrateMpeg1[bitrateIndex]
                                               : kBitrateLsf[bitrateIndex];
    header_.sampleRate = header_.version == 1
                             ? kSampleRateMpeg1[rateIndex]
                             : (header_.version == 2 ? kSampleRateMpeg2[rateIndex]
                                                     : kSampleRateMpeg25[rateIndex]);
    header_.channelCount = header_.channelMode == 3 ? 1 : 2;
    header_.granuleCount = header_.version == 1 ? 2 : 1;
    header_.sideInfoBytes =
        header_.version == 1 ? (header_.channelCount == 1 ? 17 : 32)
                             : (header_.channelCount == 1 ? 9 : 17);

    const int32_t coefficient = header_.version == 1 ? 144 : 72;
    header_.frameBytes =
        coefficient * header_.bitrateKbps * 1000 / header_.sampleRate + padding;
    if (header_.frameBytes <= 0 || header_.frameBytes > kMaxFrameBytes) {
        return kHeaderOutOfRange;
    }
    if (length < header_.frameBytes) return kStreamTruncated;

    // 容器给的参数与帧头不一致说明流在变格式，本核按固定输出帧，不接
    if (header_.sampleRate != sampleRate_ || header_.channelCount != channelCount_) {
        return kStateMismatch;
    }
    return kOk;
}

void Mp3DecoderCore::readSideInfo(MsbBitReader& reader) {
    if (lsf_) {
        side_.mainDataBegin = static_cast<int32_t>(reader.read(8));
        reader.skip(channelCount_);  // 私有位，不用
    } else {
        side_.mainDataBegin = static_cast<int32_t>(reader.read(9));
        reader.skip(channelCount_ == 2 ? 3 : 5);
        for (int32_t channel = 0; channel < channelCount_; ++channel) {
            // 只有第二个粒度组才可能复用第一组，第一组恒为 0
            side_.scfsi[channel][0] = 0;
            side_.scfsi[channel][1] = 0;
            side_.scfsi[channel][2] = 0;
            side_.scfsi[channel][3] = 0;
            const int32_t flags = static_cast<int32_t>(reader.read(4));
            for (int32_t group = 0; group < 4; ++group) {
                side_.scfsi[channel][group] = (flags >> (3 - group)) & 1;
            }
        }
    }

    const bool msOnly =
        header_.channelMode == 1 && header_.modeExtension == 2;
    for (int32_t granule = 0; granule < header_.granuleCount; ++granule) {
        for (int32_t channel = 0; channel < channelCount_; ++channel) {
            GranuleChannel& info = side_.granule[granule][channel];
            info.part23Length = static_cast<int32_t>(reader.read(12));
            info.bigValues = static_cast<int32_t>(reader.read(9));
            if (info.bigValues > 288) info.bigValues = 288;
            info.globalGain = static_cast<int32_t>(reader.read(8));
            // 纯 MS 立体声时 1/sqrt(2) 折进全局增益，蝶形退化为主副声道和差
            if (msOnly) info.globalGain -= 2;
            info.scalefacCompress =
                static_cast<int32_t>(reader.read(lsf_ ? 9 : 4));

            const int32_t windowSwitching = static_cast<int32_t>(reader.read(1));
            if (windowSwitching != 0) {
                info.blockType = static_cast<int32_t>(reader.read(2));
                if (info.blockType == 0) info.blockType = 2;  // 0 非法，按短块兜底
                info.mixedBlock = static_cast<int32_t>(reader.read(1));
                info.tableSelect[0] = static_cast<int32_t>(reader.read(5));
                info.tableSelect[1] = static_cast<int32_t>(reader.read(5));
                info.tableSelect[2] = 0;
                for (int32_t window = 0; window < 3; ++window) {
                    info.subblockGain[window] = static_cast<int32_t>(reader.read(3));
                }
                // 窗切换块不传区间计数，边界由码率表定死：短块 18 对，起始/终止块按采样率分档
                const int32_t firstRegion =
                    info.blockType == 2
                        ? (bandIndex_ == 8 ? 36 : 18)
                        : (bandIndex_ == 8 ? 54 : (bandIndex_ > 2 ? 27 : 18));
                info.regionPairs[0] = firstRegion;
                info.regionPairs[1] = 288;
                info.regionPairs[2] = 288;
            } else {
                info.blockType = 0;
                info.mixedBlock = 0;
                for (int32_t region = 0; region < 3; ++region) {
                    info.tableSelect[region] = static_cast<int32_t>(reader.read(5));
                }
                const int32_t region0 = static_cast<int32_t>(reader.read(4));
                const int32_t region1 = static_cast<int32_t>(reader.read(3));
                const Mp3BandTable& bands = kMp3Bands[bandIndex_];
                info.regionPairs[0] = bands.longIndex[region0 + 1];
                const int32_t boundary = region0 + region1 + 2;
                info.regionPairs[1] = bands.longIndex[boundary > 22 ? 22 : boundary];
                info.regionPairs[2] = 288;
            }
            for (int32_t window = 0; window < 3; ++window) {
                if (windowSwitching == 0) info.subblockGain[window] = 0;
            }
            // 区间长度由累计边界相减得到，并截到 big_values：第三个区间只到 big_values 为止，
            // 越过它就不是 big-value 码字了（后面是 count1 的四元组）
            int32_t cursor = 0;
            for (int32_t region = 0; region < 3; ++region) {
                const int32_t boundary =
                    region == 2 ? info.bigValues
                                : (info.regionPairs[region] < info.bigValues
                                       ? info.regionPairs[region]
                                       : info.bigValues);
                info.regionPairs[region] = boundary > cursor ? boundary - cursor : 0;
                cursor = boundary;
            }

            info.preflag = 0;
            if (!lsf_) info.preflag = static_cast<int32_t>(reader.read(1));
            info.scalefacScale = static_cast<int32_t>(reader.read(1));
            info.count1Table = static_cast<int32_t>(reader.read(1));
        }
    }
}

int32_t Mp3DecoderCore::loadMainData(const uint8_t* data, int32_t mainDataStart,
                                     int32_t mainDataBytes, int32_t mainDataBegin,
                                     MsbBitReader& reader) {
    if (mainDataBytes < 0) return kStreamTruncated;
    const int32_t previous = reservoirBytes_;
    std::memcpy(reservoir_ + previous, data + mainDataStart,
                static_cast<size_t>(mainDataBytes));
    std::memset(reservoir_ + previous + mainDataBytes, 0, kReaderPadding);

    int32_t start = previous - mainDataBegin;
    if (start < 0) {
        // 跳转后回溯不足：从现有数据的开头解，本帧会有噪声，但不至于中断播放
        start = 0;
    }
    const int32_t available = previous + mainDataBytes - start;
    reader.reset(reservoir_ + start, available * 8);
    return kOk;
}

void Mp3DecoderCore::storeReservoir(int32_t mainDataBytes) {
    const int32_t total = reservoirBytes_ + mainDataBytes;
    const int32_t keep = total < kReservoirBytes ? total : kReservoirBytes;
    std::memmove(reservoir_, reservoir_ + total - keep, static_cast<size_t>(keep));
    reservoirBytes_ = keep;
}

void Mp3DecoderCore::bandLayout(const GranuleChannel& granule, int32_t* longEnd,
                                int32_t* shortStart) const {
    if (granule.blockType == 2) {
        if (granule.mixedBlock != 0) {
            // 混合块的低频部分按长块处理：44.1/48/32 kHz 为 8 个带，LSF 为 6 个
            *longEnd = bandIndex_ <= 2 ? 8 : 6;
            *shortStart = 3;
        } else {
            *longEnd = 0;
            *shortStart = 0;
        }
    } else {
        *longEnd = 22;
        *shortStart = 13;
    }
}

int32_t Mp3DecoderCore::readScalefactors(GranuleChannel& granule, int32_t channel,
                                         MsbBitReader& reader, bool firstGranule) {
    int32_t* factors = scalefac_[channel];
    isIllegal_[channel] = 0;

    if (!lsf_) {
        const int32_t slen1 = kMp3Slen1[granule.scalefacCompress & 0x0F];
        const int32_t slen2 = kMp3Slen2[granule.scalefacCompress & 0x0F];
        if (granule.blockType == 2) {
            const int32_t first = granule.mixedBlock != 0 ? 17 : 18;
            int32_t cursor = 0;
            for (int32_t i = 0; i < first; ++i) {
                factors[cursor++] = slen1 > 0 ? static_cast<int32_t>(reader.read(slen1)) : 0;
            }
            for (int32_t i = 0; i < 18; ++i) {
                factors[cursor++] = slen2 > 0 ? static_cast<int32_t>(reader.read(slen2)) : 0;
            }
            for (int32_t i = 0; i < 3; ++i) factors[cursor++] = 0;
        } else {
            // scfsi 只作用于同一帧的第二个粒度：置位的组不传，直接沿用第一个粒度
            const int32_t* first = scalefacFirst_[channel];
            int32_t cursor = 0;
            for (int32_t group = 0; group < 4; ++group) {
                const int32_t count = group == 0 ? 6 : 5;
                const int32_t slen = group < 2 ? slen1 : slen2;
                const bool reuse = !firstGranule && side_.scfsi[channel][group] != 0;
                for (int32_t i = 0; i < count; ++i) {
                    if (reuse) {
                        factors[cursor] = first[cursor];
                    } else {
                        factors[cursor] = slen > 0 ? static_cast<int32_t>(reader.read(slen)) : 0;
                    }
                    ++cursor;
                }
            }
            factors[cursor] = 0;
        }
        if (firstGranule) {
            std::memcpy(scalefacFirst_[channel], factors, sizeof(scalefacFirst_[channel]));
        }
        return kOk;
    }

    int32_t tindex = 0;
    if (granule.blockType == 2) tindex = granule.mixedBlock != 0 ? 2 : 1;
    int32_t compress = granule.scalefacCompress;
    int32_t tindex2 = 0;
    int32_t slen[4] = {0, 0, 0, 0};
    if (header_.channelMode == 1 && (header_.modeExtension & 1) != 0 && channel == 1) {
        compress >>= 1;
        if (compress < 180) {
            tindex2 = 3;
            SplitScalefactors(slen, compress, 6, 6, 0);
        } else if (compress < 244) {
            tindex2 = 4;
            SplitScalefactors(slen, compress - 180, 4, 4, 0);
        } else {
            tindex2 = 5;
            SplitScalefactors(slen, compress - 244, 3, 0, 0);
        }
    } else {
        if (compress < 400) {
            tindex2 = 0;
            SplitScalefactors(slen, compress, 5, 4, 4);
        } else if (compress < 500) {
            tindex2 = 1;
            SplitScalefactors(slen, compress - 400, 5, 4, 0);
        } else {
            tindex2 = 2;
            SplitScalefactors(slen, compress - 500, 3, 0, 0);
            granule.preflag = 1;
        }
    }

    int32_t cursor = 0;
    for (int32_t group = 0; group < 4; ++group) {
        const int32_t count = kMp3LsfNsf[tindex2][tindex][group];
        const int32_t bits = slen[group];
        for (int32_t i = 0; i < count; ++i) {
            if (bits > 0) {
                const int32_t value = static_cast<int32_t>(reader.read(bits));
                factors[cursor] = value;
                if (value == (1 << bits) - 1) isIllegal_[channel] |= uint64_t{1} << cursor;
            } else {
                factors[cursor] = 0;
            }
            ++cursor;
        }
    }
    for (; cursor < kMaxScalefactors; ++cursor) factors[cursor] = 0;
    return kOk;
}

void Mp3DecoderCore::computeExponents(const GranuleChannel& granule, int32_t channel) {
    const int32_t shift = granule.scalefacScale + 1;
    const int32_t gain = granule.globalGain - 210;
    const Mp3BandTable& bands = kMp3Bands[bandIndex_];
    const int32_t* factors = scalefac_[channel];

    int32_t longEnd = 0;
    int32_t shortStart = kShortBandCount;
    bandLayout(granule, &longEnd, &shortStart);

    int32_t cursor = 0;
    const uint8_t* pretab = (!lsf_ && granule.preflag != 0) ? kMp3Pretab : nullptr;
    for (int32_t band = 0; band < longEnd; ++band) {
        const int32_t bias = pretab != nullptr ? pretab[band] : 0;
        const int32_t value = gain - ((factors[band] + bias) << shift);
        for (int32_t i = 0; i < bands.longSizes[band]; ++i) scales_[cursor++] = ExponentScale(value);
    }
    if (shortStart < kShortBandCount) {
        int32_t factorIndex = longEnd;
        for (int32_t band = shortStart; band < kShortBandCount; ++band) {
            const int32_t length = bands.shortSizes[band];
            for (int32_t window = 0; window < 3; ++window) {
                const int32_t value =
                    gain - (granule.subblockGain[window] << 3) -
                    (factors[factorIndex++] << shift);
                for (int32_t i = 0; i < length; ++i) scales_[cursor++] = ExponentScale(value);
            }
        }
    }
    // 用不到的尾部按零增益，反量化不会走到那里，只是避免读到旧值
    for (; cursor < kGranuleLines; ++cursor) scales_[cursor] = 0.0f;
}

int32_t Mp3DecoderCore::readHuffman(const GranuleChannel& granule, int32_t channel,
                                    MsbBitReader& reader, int32_t dataEndBits) {
    float* out = lines_[channel];
    std::memset(out, 0, sizeof(float) * kGranuleLines);
    // 表指针只取一次：静态局部量的守卫判断不该落在逐样本路径上
    const float* pow43 = Pow43Table();

    int32_t index = 0;
    for (int32_t region = 0; region < 3; ++region) {
        const int32_t pairs = granule.regionPairs[region];
        if (pairs <= 0) continue;
        const Mp3HuffmanSelector& selector = kMp3HuffmanSelectors[granule.tableSelect[region]];
        if (selector.table == 0) {
            index += pairs * 2;
            continue;
        }
        const Mp3HuffmanTable& table = kMp3HuffmanTables[selector.table];
        for (int32_t i = 0; i < pairs; ++i) {
            if (reader.position() >= dataEndBits) break;
            // 码表按 19 位左对齐码值升序；二分找最后一个不大于当前比特的项即为命中项
            const int32_t available = dataEndBits - reader.position();
            const int32_t width = available < 19 ? available : 19;
            const int32_t bits = static_cast<int32_t>(reader.peek(width)) << (19 - width);
            int32_t lower = 0;
            int32_t upper = table.count;
            while (lower < upper) {
                const int32_t middle = (lower + upper) >> 1;
                if (static_cast<int32_t>(table.entries[middle] >> 13) <= bits) {
                    lower = middle + 1;
                } else {
                    upper = middle;
                }
            }
            if (lower == 0) return kHeaderOutOfRange;
            const uint32_t entry = table.entries[lower - 1];
            const int32_t length = static_cast<int32_t>((entry >> 8) & 0x1F);
            const int32_t prefix = static_cast<int32_t>(entry >> 13);
            if (length > available || (bits >> (19 - length)) != (prefix >> (19 - length))) {
                return kStreamTruncated;
            }
            reader.skip(length);
            const int32_t symbol = static_cast<int32_t>(entry & 0xFF);

            const int32_t high = symbol >> 4;
            const int32_t low = symbol & 0x0F;
            int32_t valueFirst = 0;
            int32_t valueSecond = 0;
            if (high != 0 && low != 0) {
                valueFirst = high;
                valueSecond = low;
            } else if (high != 0) {
                valueFirst = high;
            } else {
                valueSecond = low;
            }
            for (int32_t side = 0; side < 2; ++side) {
                int32_t value = side == 0 ? valueFirst : valueSecond;
                if (value == 0) continue;
                if (value == 15 && selector.lineBits > 0) {
                    value += static_cast<int32_t>(reader.read(selector.lineBits));
                }
                const int32_t line = index + side;
                // 表分配失败时退回逐样本计算，不让解码直接崩
                const float magnitude = (pow43 != nullptr
                        ? pow43[value]
                        : static_cast<float>(value) * std::cbrt(static_cast<float>(value))) * scales_[line];
                out[line] = reader.read(1) != 0 ? -magnitude : magnitude;
            }
            index += 2;
        }
    }

    const Mp3QuadTable& quad = kMp3QuadTables[granule.count1Table];
    while (index <= 572) {
        if (reader.position() >= dataEndBits) break;
        const int32_t peek = static_cast<int32_t>(reader.peek(quad.bitCount));
        const int32_t entry = quad.lookup[peek];
        if (entry == 0) return kStreamTruncated;
        reader.skip(entry & 7);
        const int32_t symbol = entry >> 3;
        // 符号位按四元组内的先后顺序出现：最高位对应第一个样本
        for (int32_t bit = 3; bit >= 0; --bit) {
            if (((symbol >> bit) & 1) == 0) continue;
            const int32_t line = index + 3 - bit;
            const float magnitude = scales_[line];
            out[line] = reader.read(1) != 0 ? -magnitude : magnitude;
        }
        index += 4;
    }
    reader.seek(dataEndBits);
    return kOk;
}

void Mp3DecoderCore::stereoProcess(const GranuleChannel& left, const GranuleChannel& right) {
    (void) left;
    const int32_t modeExtension = header_.modeExtension;
    const bool midSide = (modeExtension & 2) != 0;
    float* tab0 = lines_[0];
    float* tab1 = lines_[1];

    if ((modeExtension & 1) == 0) {
        if (!midSide) return;
        for (int32_t i = 0; i < kGranuleLines; ++i) {
            const float mainValue = tab0[i];
            const float sideValue = tab1[i];
            tab0[i] = mainValue + sideValue;
            tab1[i] = mainValue - sideValue;
        }
        return;
    }

    const float* isTab0 = nullptr;
    const float* isTab1 = nullptr;
    int32_t sfMax = 7;
    uint64_t illegal = 0;
    if (lsf_) {
        const int32_t selector = right.scalefacCompress & 1;
        isTab0 = isTableLsf_[selector][0];
        isTab1 = isTableLsf_[selector][1];
        illegal = isIllegal_[1];
        sfMax = 32;
    } else {
        isTab0 = kMp3IntensityTable[0];
        isTab1 = kMp3IntensityTable[1];
    }

    const Mp3BandTable& bands = kMp3Bands[bandIndex_];
    const int32_t* factors = scalefac_[1];
    int32_t longEnd = 0;
    int32_t shortStart = kShortBandCount;
    bandLayout(right, &longEnd, &shortStart);

    // 强度立体声的判据只看副声道：从最高带往下，副声道整带为零且比例因子合法
    // 才是强度编码，遇到第一个非零带之后，更低频的一律回到 MS
    int32_t foundShort[3] = {0, 0, 0};
    int32_t cursor = kGranuleLines;
    for (int32_t band = kShortBandCount - 1; band >= shortStart; --band) {
        const int32_t length = bands.shortSizes[band];
        // 最后一个带沿用前一个带的比例因子
        const int32_t factorBase = longEnd + ((band == kShortBandCount - 1 ? band - 1 : band) -
                                              shortStart) * 3;
        for (int32_t window = 2; window >= 0; --window) {
            cursor -= length;
            bool applyMidSide = true;
            if (foundShort[window] == 0) {
                bool nonzero = false;
                for (int32_t i = 0; i < length; ++i) {
                    if (tab1[cursor + i] != 0.0f) {
                        nonzero = true;
                        break;
                    }
                }
                const int32_t factorIndex = factorBase + window;
                const int32_t factor = factors[factorIndex];
                const bool illegalIndex =
                    factorIndex < static_cast<int32_t>(kMaxScalefactors) &&
                    ((illegal >> factorIndex) & 1) != 0;
                if (nonzero) {
                    foundShort[window] = 1;
                } else if (factor < sfMax && !illegalIndex) {
                    const float leftScale = isTab0[factor];
                    const float rightScale = isTab1[factor];
                    for (int32_t i = 0; i < length; ++i) {
                        const float value = tab0[cursor + i];
                        tab0[cursor + i] = value * leftScale;
                        tab1[cursor + i] = value * rightScale;
                    }
                    applyMidSide = false;
                }
            }
            if (applyMidSide && midSide) {
                for (int32_t i = 0; i < length; ++i) {
                    const float mainValue = tab0[cursor + i];
                    const float sideValue = tab1[cursor + i];
                    tab0[cursor + i] = (mainValue + sideValue) * kInvSqrt2;
                    tab1[cursor + i] = (mainValue - sideValue) * kInvSqrt2;
                }
            }
        }
    }

    int32_t foundLong = (foundShort[0] | foundShort[1] | foundShort[2]) != 0 ? 1 : 0;
    cursor = 0;
    for (int32_t band = 0; band < longEnd; ++band) cursor += bands.longSizes[band];
    for (int32_t band = longEnd - 1; band >= 0; --band) {
        const int32_t length = bands.longSizes[band];
        cursor -= length;
        bool applyMidSide = true;
        if (foundLong == 0) {
            bool nonzero = false;
            for (int32_t i = 0; i < length; ++i) {
                if (tab1[cursor + i] != 0.0f) {
                    nonzero = true;
                    break;
                }
            }
            // 最后一个长带的强度位置沿用前一带的比例因子
            const int32_t factorIndex = band == kLastLongBand ? band - 1 : band;
            const int32_t factor = factors[factorIndex];
            const bool illegalIndex = ((illegal >> factorIndex) & 1) != 0;
            if (nonzero) {
                foundLong = 1;
            } else if (factor < sfMax && !illegalIndex) {
                const float leftScale = isTab0[factor];
                const float rightScale = isTab1[factor];
                for (int32_t i = 0; i < length; ++i) {
                    const float value = tab0[cursor + i];
                    tab0[cursor + i] = value * leftScale;
                    tab1[cursor + i] = value * rightScale;
                }
                applyMidSide = false;
            }
        }
        if (applyMidSide && midSide) {
            for (int32_t i = 0; i < length; ++i) {
                const float mainValue = tab0[cursor + i];
                const float sideValue = tab1[cursor + i];
                tab0[cursor + i] = (mainValue + sideValue) * kInvSqrt2;
                tab1[cursor + i] = (mainValue - sideValue) * kInvSqrt2;
            }
        }
    }
}

void Mp3DecoderCore::reorderShort(const GranuleChannel& granule, int32_t channel) {
    if (granule.blockType != 2) return;
    int32_t longEnd = 0;
    int32_t shortStart = kShortBandCount;
    bandLayout(granule, &longEnd, &shortStart);
    const Mp3BandTable& bands = kMp3Bands[bandIndex_];

    int32_t cursor = 0;
    for (int32_t band = 0; band < longEnd; ++band) cursor += bands.longSizes[band];

    float* lines = lines_[channel];
    // 交错会与源数据重叠，先落临时区再整体回写
    float scratch[kGranuleLines];
    for (int32_t band = shortStart; band < kShortBandCount; ++band) {
        const int32_t length = bands.shortSizes[band];
        float* region = lines + cursor;
        // 位流里是窗优先（3 段连续），滤波器组要的是逐行的三窗交错
        for (int32_t i = 0; i < length; ++i) {
            scratch[3 * i] = region[i];
            scratch[3 * i + 1] = region[length + i];
            scratch[3 * i + 2] = region[2 * length + i];
        }
        std::memcpy(region, scratch, sizeof(float) * static_cast<size_t>(3 * length));
        cursor += 3 * length;
    }
}

void Mp3DecoderCore::aliasReduce(const GranuleChannel& granule, int32_t channel) {
    if (granule.blockType == 2 && granule.mixedBlock == 0) return;
    const int32_t boundaries = granule.blockType == 2 ? 1 : 31;
    float* lines = lines_[channel];
    for (int32_t boundary = 0; boundary < boundaries; ++boundary) {
        float* cursor = lines + (boundary + 1) * 18;
        for (int32_t tap = 0; tap < 8; ++tap) {
            const float lower = cursor[-1 - tap];
            const float upper = cursor[tap];
            cursor[-1 - tap] = lower * kMp3AliasCs[tap] - upper * kMp3AliasCa[tap];
            cursor[tap] = lower * kMp3AliasCa[tap] + upper * kMp3AliasCs[tap];
        }
    }
}

int32_t Mp3DecoderCore::subbandLimit(int32_t channel) const {
    const float* lines = lines_[channel];
    for (int32_t line = kGranuleLines - 1; line >= 0; --line) {
        if (lines[line] != 0.0f) return (line + kSlotsPerGranule) / kSlotsPerGranule;
    }
    return 0;
}

void Mp3DecoderCore::hybridFilterbank(const GranuleChannel& granule, int32_t channel,
                                      int32_t slotBase, int32_t subbandLimit) {
    // 混合块只有最前两条子带走长窗，其余按短块处理
    int32_t longSubbands = kBandCount;
    if (granule.blockType == 2) {
        longSubbands = granule.mixedBlock != 0 ? 2 : 0;
    }
    const int32_t windowIndex = granule.blockType == 2 ? 0 : granule.blockType;

    for (int32_t band = 0; band < kBandCount; ++band) {
        const float* spectrum = lines_[channel] + band * kSlotsPerGranule;
        float* overlap = overlap_[channel][band];
        float* destination = &subbandTime_[channel][slotBase][band];
        if (band >= subbandLimit) {
            // 全零子带：本帧的 IMDCT 结果必为零，只需搬出上帧重叠窗并把窗清零。
            // 重叠窗里存的是已做过奇数子带倒置的值，原样搬出即可
            for (int32_t i = 0; i < kSlotsPerGranule; ++i) {
                destination[i * kBandCount] = overlap[i];
                overlap[i] = 0.0f;
            }
            continue;
        }
        const bool odd = (band & 1) != 0;
        float block[36];

        if (band < longSubbands) {
            LongImdct(spectrum, longWindow_[windowIndex], block, block + kSlotsPerGranule);
        } else {
            ShortImdct(spectrum, shortWindow_, shortImdctHalf_, block);
        }

        // 奇数子带的频域倒置折进窗系数：重叠窗里存下的也必须同号
        if (odd) {
            for (int32_t i = 1; i < 36; i += 2) block[i] = -block[i];
        }

        for (int32_t i = 0; i < kSlotsPerGranule; ++i) {
            destination[i * kBandCount] = block[i] + overlap[i];
            overlap[i] = block[kSlotsPerGranule + i];
        }
    }
}

void Mp3DecoderCore::polyphaseSynthesis(int32_t channel, int32_t slotCount) {
    float* plane = planes_[channel];
    int32_t front = synthesisFront_[channel];
    for (int32_t slot = 0; slot < slotCount; ++slot) {
        // 本槽的 64 点写入 FIFO 最旧的那一格，覆盖后它就是最新的
        float* current = synthesisVec_[channel][front];
        float dct[kBandCount];
        Dct32(subbandTime_[channel][slot], dct);

        // MDCT 输出只有中间 32 点独立，四段映射里两段互为反号：先按子带中心翻开
        for (int32_t i = 1; i < 16; ++i) {
            current[48 - i] = -dct[i];
            current[48 + i] = -dct[i];
            current[32 - i] = -dct[16 + i];
            current[i] = dct[16 + i];
        }
        current[0] = dct[16];
        current[32] = -dct[16];
        current[48] = -dct[0];
        current[16] = 0.0f;

        // 窗化：偶数槽取前半、奇数槽取后半，逐样本累加后一次写出
        float sum[kBandCount] = {};
        for (int32_t i = 0; i < 8; ++i) {
            const float* even = synthesisVec_[channel][(front + 2 * i) & 15];
            const float* odd = synthesisVec_[channel][(front + 2 * i + 1) & 15];
            const float* window = kMp3SynthesisWindow + 64 * i;
            for (int32_t k = 0; k < kBandCount; ++k) {
                sum[k] += even[k] * window[k];
                sum[k] += odd[kBandCount + k] * window[kBandCount + k];
            }
        }
        float* output = plane + slot * kBandCount;
        for (int32_t i = 0; i < kBandCount; ++i) output[i] = sum[i] * kOutputScale;

        front = (front + 15) & 15;
    }
    synthesisFront_[channel] = front;
}

int32_t Mp3DecoderCore::decode(const uint8_t* data, int32_t length) {
    consumed_ = 0;
    frameSamples_ = 0;
    const int32_t headerStatus = readHeader(data, length);
    if (headerStatus < 0) return headerStatus;
    consumed_ = header_.frameBytes;

    const int32_t sideOffset = 4 + (header_.hasCrc != 0 ? 2 : 0);
    MsbBitReader sideReader(data + sideOffset, header_.sideInfoBytes * 8);
    readSideInfo(sideReader);

    const int32_t mainDataStart = sideOffset + header_.sideInfoBytes;
    const int32_t mainDataBytes = header_.frameBytes - mainDataStart;
    MsbBitReader reader;
    const int32_t loadStatus =
        loadMainData(data, mainDataStart, mainDataBytes, side_.mainDataBegin, reader);
    if (loadStatus < 0) return loadStatus;

    for (int32_t granule = 0; granule < header_.granuleCount; ++granule) {
        for (int32_t channel = 0; channel < channelCount_; ++channel) {
            GranuleChannel& info = side_.granule[granule][channel];
            const int32_t dataStartBits = reader.position();
            const int32_t scalefactorStatus =
                readScalefactors(info, channel, reader, granule == 0);
            if (scalefactorStatus < 0) return scalefactorStatus;
            computeExponents(info, channel);
            const int32_t huffmanStatus =
                readHuffman(info, channel, reader, dataStartBits + info.part23Length);
            if (huffmanStatus < 0) return huffmanStatus;
        }
        if (header_.channelMode == 1) {
            stereoProcess(side_.granule[granule][0], side_.granule[granule][1]);
        }
        for (int32_t channel = 0; channel < channelCount_; ++channel) {
            reorderShort(side_.granule[granule][channel], channel);
            aliasReduce(side_.granule[granule][channel], channel);
            // 子带界须在去混叠之后算：蝶形会把最后一个非零子带的能量写进下一个子带，
            // 那些线同样要参与 IMDCT
            const int32_t limit = subbandLimit(channel);
            hybridFilterbank(side_.granule[granule][channel], channel,
                             granule * kSlotsPerGranule, limit);
        }
    }

    storeReservoir(mainDataBytes);

    frameSamples_ = header_.granuleCount * kGranuleLines;
    const int32_t slotCount = header_.granuleCount * kSlotsPerGranule;
    for (int32_t channel = 0; channel < channelCount_; ++channel) {
        polyphaseSynthesis(channel, slotCount);
    }
    return frameSamples_;
}

}  // namespace echotide
