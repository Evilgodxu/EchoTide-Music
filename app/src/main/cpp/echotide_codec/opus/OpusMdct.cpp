#include "OpusMdct.h"

#include <cmath>

#include "OpusTables.h"

namespace echotide {
namespace {

constexpr float kPi = 3.14159265358979323846f;

using Complex = OpusMdct::Complex;

Complex Multiply(const Complex& a, const Complex& b) {
    return {a.re * b.re - a.im * b.im, a.re * b.im + a.im * b.re};
}

}  // namespace

OpusMdct::OpusMdct() {
    // 与参考实现相同的旋转因子：cos(2π(i+0.125)/N)，N 随 shift 减半
    int32_t offset = 0;
    int32_t size = 1920;
    for (int32_t shift = 0; shift < 4; ++shift) {
        const int32_t bins = size / 2;
        twiddleOffset_[shift] = offset;
        for (int32_t i = 0; i < bins; ++i) {
            twiddle_[offset + i] = std::cos(2.0f * kPi * (static_cast<float>(i) + 0.125f) /
                                            static_cast<float>(size));
        }
        offset += bins;
        size >>= 1;
    }

    // FFT 根表：每种帧长一张，长度是根长度的一半；各级变换按 stride 折回这张表
    offset = 0;
    size = kMaxFft;
    for (int32_t shift = 0; shift < 4; ++shift) {
        const int32_t half = size / 2;
        fftTwiddleOffset_[shift] = offset;
        for (int32_t i = 0; i < half; ++i) {
            const float angle = -2.0f * kPi * static_cast<float>(i) / static_cast<float>(size);
            fftTwiddle_[offset + i] = {std::cos(angle), std::sin(angle)};
        }
        offset += half;
        size >>= 1;
    }

    for (int32_t radix = 2; radix <= kMaxRadix; ++radix) {
        for (int32_t q = 0; q < radix; ++q) {
            const float angle = -2.0f * kPi * static_cast<float>(q) / static_cast<float>(radix);
            radixTwiddle_[radix][q] = {std::cos(angle), std::sin(angle)};
        }
    }
}

void OpusMdct::mergeRadix2(const Complex* sub, Complex* output, int32_t half,
                           const Complex* rootTwiddle, int32_t stride) const {
    // 通用 radix-2 的 q 循环里乘的是 ±1，直接写成加减与逐位等价
    for (int32_t k = 0; k < half; ++k) {
        const Complex a = sub[k];
        const Complex b = Multiply(sub[half + k], rootTwiddle[k * stride]);
        output[k] = {a.re + b.re, a.im + b.im};
        output[half + k] = {a.re - b.re, a.im - b.im};
    }
}

void OpusMdct::mergeRadix3(const Complex* sub, Complex* output, int32_t half,
                           const Complex* rootTwiddle, int32_t stride) const {
    // W3 = -1/2 ± i·k：用和差形式把每点的 4 次复数乘降到 2 次
    const float k = -radixTwiddle_[3][1].im;
    for (int32_t k_ = 0; k_ < half; ++k_) {
        const Complex step = rootTwiddle[k_ * stride];
        const Complex a = sub[k_];
        const Complex b = Multiply(sub[half + k_], step);
        const Complex c = Multiply(sub[2 * half + k_], Multiply(step, step));

        const float sumRe = b.re + c.re;
        const float sumIm = b.im + c.im;
        const float diffRe = b.re - c.re;
        const float diffIm = b.im - c.im;
        output[k_] = {a.re + sumRe, a.im + sumIm};
        // X1 = a - sum/2 - i·k·diff，X2 = a - sum/2 + i·k·diff
        const float baseRe = a.re - 0.5f * sumRe;
        const float baseIm = a.im - 0.5f * sumIm;
        output[half + k_] = {baseRe + k * diffIm, baseIm - k * diffRe};
        output[2 * half + k_] = {baseRe - k * diffIm, baseIm + k * diffRe};
    }
}

void OpusMdct::transformRecursive(const Complex* input, int32_t inputStride, Complex* output,
                                  int32_t size, int32_t rootSize, const Complex* rootTwiddle,
                                  Complex* arena) const {
    if (size == 1) {
        output[0] = input[0];
        return;
    }
    const int32_t radix = (size & 1) == 0 ? 2 : (size % 3 == 0 ? 3 : 5);
    const int32_t half = size / radix;
    // 先把 radix 个长度为 half 的子变换算进临时区
    Complex* sub = arena;
    for (int32_t j = 0; j < radix; ++j) {
        transformRecursive(input + j * inputStride, inputStride * radix, sub + j * half, half,
                           rootSize, rootTwiddle, arena + size);
    }
    if (radix == 2) {
        mergeRadix2(sub, output, half, rootTwiddle, rootSize / size);
        return;
    }
    if (radix == 3) {
        mergeRadix3(sub, output, half, rootTwiddle, rootSize / size);
        return;
    }
    // radix 5 只在 480 点分解的最后一层出现，保留通用循环
    const int32_t stride = rootSize / size;
    for (int32_t k = 0; k < half; ++k) {
        const Complex step = rootTwiddle[k * stride];
        Complex power = {1.0f, 0.0f};
        Complex twiddled[kMaxRadix];
        for (int32_t j = 0; j < radix; ++j) {
            twiddled[j] = Multiply(sub[j * half + k], power);
            power = Multiply(power, step);
        }
        const Complex* qTwiddle = radixTwiddle_[radix];
        for (int32_t q = 0; q < radix; ++q) {
            const Complex qStep = qTwiddle[q];
            Complex qPower = {1.0f, 0.0f};
            Complex sum = {0.0f, 0.0f};
            for (int32_t j = 0; j < radix; ++j) {
                sum.re += twiddled[j].re * qPower.re - twiddled[j].im * qPower.im;
                sum.im += twiddled[j].re * qPower.im + twiddled[j].im * qPower.re;
                qPower = Multiply(qPower, qStep);
            }
            output[k + half * q] = sum;
        }
    }
}

void OpusMdct::backward(const float* in, float* out, int32_t shift, int32_t stride) const {
    const int32_t size = 1920 >> shift;
    const int32_t bins = size / 2;
    const int32_t quarters = size / 4;
    const float* twiddle = twiddle_ + twiddleOffset_[shift];

    // 预旋转：每对系数组成一个复数点，按自然顺序摆好（参考实现用位反序，FFT 内部等价）
    Complex spectrum[kMaxFft];
    const float* xp1 = in;
    const float* xp2 = in + stride * (bins - 1);
    for (int32_t i = 0; i < quarters; ++i) {
        const float yr = xp2[0] * twiddle[i] + xp1[0] * twiddle[quarters + i];
        const float yi = xp1[0] * twiddle[i] - xp2[0] * twiddle[quarters + i];
        spectrum[i].re = yi;
        spectrum[i].im = yr;
        xp1 += 2 * stride;
        xp2 -= 2 * stride;
    }
    Complex transformed[kMaxFft];
    Complex arena[2 * kMaxFft];
    transformRecursive(spectrum, 1, transformed, quarters, quarters,
                       fftTwiddle_ + fftTwiddleOffset_[shift], arena);

    // 后旋转：从两端同时写，虚部按镜像位置交叉放置（参考实现就是这样 de-shuffle 的）
    const int32_t halfOverlap = OpusMdct::kOverlap / 2;
    for (int32_t i = 0; i < quarters / 2; ++i) {
        const int32_t a = i;
        const int32_t b = quarters - 1 - i;
        const Complex left = transformed[a];
        const float leftRe = left.im;  // 预旋转时实部存的是 yi
        const float leftIm = left.re;
        const float yrA = leftRe * twiddle[a] + leftIm * twiddle[quarters + a];
        const float yiA = leftRe * twiddle[quarters + a] - leftIm * twiddle[a];

        const Complex right = transformed[b];
        const float rightRe = right.im;
        const float rightIm = right.re;
        const float yrB = rightRe * twiddle[b] + rightIm * twiddle[quarters + b];
        const float yiB = rightRe * twiddle[quarters + b] - rightIm * twiddle[b];

        out[halfOverlap + 2 * a] = yrA;
        out[halfOverlap + 2 * a + 1] = yiB;
        out[halfOverlap + 2 * b] = yrB;
        out[halfOverlap + 2 * b + 1] = yiA;
    }

    // 镜像与窗：头部一半把上一块的尾巴叠进来，尾部一半为下一块留重叠
    float* head = out;
    float* tail = out + OpusMdct::kOverlap - 1;
    const float* windowA = opus_tables::kWindow;
    const float* windowB = opus_tables::kWindow + OpusMdct::kOverlap - 1;
    for (int32_t i = 0; i < halfOverlap; ++i) {
        const float x1 = *tail;
        const float x2 = *head;
        *head++ = windowB[0] * x2 - windowA[0] * x1;
        *tail-- = windowA[0] * x2 + windowB[0] * x1;
        ++windowA;
        --windowB;
    }
}

}  // namespace echotide
