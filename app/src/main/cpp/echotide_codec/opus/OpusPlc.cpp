#include "OpusPlc.h"

#include <cmath>
#include <cstring>

namespace echotide {

namespace {

float InnerProduct(const float* a, const float* b, int32_t len) {
    float sum = 0.0f;
    for (int32_t i = 0; i < len; ++i) sum += a[i] * b[i];
    return sum;
}

/** 单点归一化相关：celt_pitch_xcorr 的浮点版 */
void PitchXcorr(const float* x, const float* y, float* xcorr, int32_t len, int32_t maxPitch) {
    for (int32_t i = 0; i < maxPitch; ++i) xcorr[i] = InnerProduct(x, y + i, len);
}

/** find_best_pitch：取相关值最大的两个滞后 */
void FindBestPitch(const float* xcorr, const float* y, int32_t len, int32_t maxPitch,
                   int32_t* bestPitch) {
    float bestNum1 = -1.0f;
    float bestNum2 = -1.0f;
    int32_t best1 = 0;
    int32_t best2 = 0;
    for (int32_t i = 0; i < maxPitch; ++i) {
        const float num = xcorr[i];
        if (num < 0.0f) continue;
        const float den = std::sqrt(InnerProduct(y + i, y + i, len));
        const float value = num * (den > 1e-9f ? 1.0f / den : 0.0f);
        if (value > bestNum1) {
            bestNum2 = bestNum1;
            best2 = best1;
            bestNum1 = value;
            best1 = i;
        } else if (value > bestNum2) {
            bestNum2 = value;
            best2 = i;
        }
    }
    bestPitch[0] = best1;
    bestPitch[1] = best2;
}

}  // namespace

void PlcAutocorr(const float* x, float* ac, const float* window, int32_t overlap, int32_t order,
                 int32_t len) {
    // 窗口内的样本乘左沿坡道，窗口外的直接算——libopus 的 _celt_autocorr 同一写法
    float filtered[480];
    if (len > 480) len = 480;
    const int32_t ramp = overlap < len ? overlap : len;
    for (int32_t i = 0; i < len; ++i) {
        filtered[i] = i < ramp ? x[i] * window[i] : x[i];
    }
    for (int32_t i = 0; i <= order; ++i) {
        ac[i] = 0.0f;
        for (int32_t j = 0; j < len - i; ++j) ac[i] += filtered[j] * filtered[j + i];
    }
}

bool PlcLpc(float* lpc, const float* ac, int32_t order) {
    for (int32_t i = 0; i < order; ++i) lpc[i] = 0.0f;
    if (!(ac[0] > 1e-10f)) return false;
    float error = ac[0];
    for (int32_t i = 0; i < order; ++i) {
        float r = 0.0f;
        for (int32_t j = 0; j < i; ++j) r += lpc[j] * ac[i - j];
        r += ac[i + 1];
        r = -r / error;
        lpc[i] = r;
        for (int32_t j = 0; j < (i + 1) >> 1; ++j) {
            const float tmp1 = lpc[j];
            const float tmp2 = lpc[i - 1 - j];
            lpc[j] = tmp1 + r * tmp2;
            lpc[i - 1 - j] = tmp2 + r * tmp1;
        }
        error -= r * r * error;
        if (error <= 0.001f * ac[0]) break;
    }
    return true;
}

void PlcFir(const float* x, const float* lpc, float* y, int32_t len, int32_t order,
            const float* mem) {
    for (int32_t i = 0; i < len; ++i) {
        float sum = x[i];
        for (int32_t j = 0; j < order; ++j) {
            const int32_t index = i - 1 - j;
            const float previous = index >= 0 ? x[index] : mem[order - 1 + index];
            sum += lpc[j] * previous;
        }
        y[i] = sum;
    }
}

void PlcIir(const float* x, const float* lpc, float* y, int32_t len, int32_t order,
            const float* mem) {
    for (int32_t i = 0; i < len; ++i) {
        float sum = x[i];
        for (int32_t j = 0; j < order; ++j) {
            const int32_t index = i - 1 - j;
            const float previous = index >= 0 ? y[index] : mem[order - 1 + index];
            sum -= lpc[j] * previous;
        }
        y[i] = sum;
    }
}

int32_t PlcPitchSearch(const float* const* signal, int32_t stride, int32_t channels,
                       int32_t length) {
    // 先 2 倍抽取做粗搜，再在候选附近做细搜，最后伪插值到 1/2 样本精度。
    // 缓冲区按 length 的上限（解码历史 2048 + 重叠 120）静态开，不随调用变化。
    constexpr int32_t kMaxHistory = 2048 + 120;
    constexpr int32_t kMaxLowPass = kMaxHistory >> 1;
    constexpr int32_t kMaxQuarter = kMaxLowPass >> 2;
    if (length > kMaxHistory) length = kMaxHistory;
    const int32_t halfLength = length >> 1;
    if (halfLength <= (kPlcPitchMax >> 1)) return kPlcPitchMin;
    float lowPass[kMaxLowPass];
    const int32_t offset = 1;
    for (int32_t i = 0; i < halfLength; ++i) {
        lowPass[i] = 0.0f;
        for (int32_t c = 0; c < channels; ++c) {
            const float* x = signal[c];
            float value = 0.5f * x[2 * i];
            if (2 * i - offset >= 0) value += 0.25f * x[2 * i - offset];
            if (2 * i + offset < length) value += 0.25f * x[2 * i + offset];
            lowPass[i] += value;
        }
    }
    (void) stride;

    const int32_t searchLen = halfLength - (kPlcPitchMax >> 1);
    const int32_t maxPitch = (kPlcPitchMax - kPlcPitchMin) >> 1;
    if (searchLen <= 0 || maxPitch <= 0) return kPlcPitchMin;

    const int32_t quarterLen = searchLen >> 2;
    if (quarterLen <= 0) return kPlcPitchMin;
    float x4[kMaxQuarter];
    float y4[kMaxQuarter];
    const int32_t y4Count = (searchLen + maxPitch) >> 2;
    for (int32_t i = 0; i < quarterLen && i < kMaxQuarter; ++i) {
        x4[i] = lowPass[(kPlcPitchMax >> 1) + 2 * i];
    }
    for (int32_t i = 0; i < y4Count && i < kMaxQuarter; ++i) y4[i] = lowPass[2 * i];

    float xcorr[320];
    const int32_t coarseMax = maxPitch >> 1;
    if (coarseMax > 320) return kPlcPitchMin;
    PitchXcorr(x4, y4, xcorr, quarterLen, coarseMax);
    int32_t best[2] = {0, 0};
    FindBestPitch(xcorr, y4, quarterLen, coarseMax, best);

    const int32_t fineMax = maxPitch;
    for (int32_t i = 0; i < fineMax; ++i) {
        xcorr[i] = 0.0f;
        if (std::abs(i - 2 * best[0]) > 2 && std::abs(i - 2 * best[1]) > 2) continue;
        const float sum = InnerProduct(lowPass + (kPlcPitchMax >> 1), lowPass + i, searchLen >> 1);
        xcorr[i] = sum > -1.0f ? sum : -1.0f;
    }
    FindBestPitch(xcorr, lowPass, searchLen >> 1, fineMax, best);

    int32_t refine = 0;
    if (best[0] > 0 && best[0] < fineMax - 1) {
        const float a = xcorr[best[0] - 1];
        const float b = xcorr[best[0]];
        const float c = xcorr[best[0] + 1];
        if (c - a > 0.7f * (b - a)) {
            refine = 1;
        } else if (a - c > 0.7f * (b - c)) {
            refine = -1;
        }
    }
    int32_t pitch = 2 * best[0] - refine;
    if (pitch < kPlcPitchMin) pitch = kPlcPitchMin;
    if (pitch > kPlcPitchMax) pitch = kPlcPitchMax;
    return pitch;
}

}  // namespace echotide
