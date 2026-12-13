// 频谱变换核的实现。
//
// 三处相对逐点朴素实现的关键取舍：
//   1. 实数信号按奇偶拆成复数的实部与虚部，做 1024 点复 FFT 再还原 2048 点半谱——
//      比直接对 2048 点做复数变换少一半蝶形，也省掉虚部恒为 0 的乘法；
//   2. 旋转因子按级预先生成、级内连续存放，蝶形里的取数全部是连续读，
//      这才轮到 128 位浮点向量一次算 4 个复数；
//   3. 位反转表与旋转因子只建一次，进程内共享。
#include "SpectrumFft.h"

#include <arm_neon.h>

#include <cmath>
#include <cstdlib>
#include <cstring>

namespace echotide {
namespace {

constexpr int32_t kComplex = SpectrumBudget::kComplexCount;
constexpr int32_t kBins = SpectrumBudget::kBinCount;
constexpr int32_t kStageCount = 10;  // 2^10 = 1024

// 逐级旋转因子与位反转表：一次构建，全进程共享。
// 函数内静态量按标准保证线程安全初始化，不需要加锁也不引入构造函数依赖。
struct Tables {
    alignas(16) float stageRe[kComplex];
    alignas(16) float stageIm[kComplex];
    int32_t offset[kStageCount];
    // 还原半谱用的 e^{-2πik/2048}
    alignas(16) float kernelRe[kComplex];
    alignas(16) float kernelIm[kComplex];
    uint16_t reversed[kComplex];
};

Tables buildTables() {
    Tables tables{};
    constexpr double kTwoPi = 6.283185307179586476925286766559;
    int32_t offset = 0;
    int32_t stage = 0;
    for (int32_t half = 1; half < kComplex; half <<= 1) {
        tables.offset[stage] = offset;
        const double base = -kTwoPi / (2.0 * half);
        for (int32_t k = 0; k < half; ++k) {
            tables.stageRe[offset + k] = static_cast<float>(std::cos(base * k));
            tables.stageIm[offset + k] = static_cast<float>(std::sin(base * k));
        }
        offset += half;
        ++stage;
    }
    for (int32_t k = 0; k < kComplex; ++k) {
        const double angle = -kTwoPi * k / (2.0 * kComplex);
        tables.kernelRe[k] = static_cast<float>(std::cos(angle));
        tables.kernelIm[k] = static_cast<float>(std::sin(angle));
        int32_t reversed = 0;
        for (int32_t bit = 0; bit < kStageCount; ++bit) {
            if (k & (1 << bit)) reversed |= 1 << (kStageCount - 1 - bit);
        }
        tables.reversed[k] = static_cast<uint16_t>(reversed);
    }
    return tables;
}

const Tables& tables() {
    static const Tables tables = buildTables();
    return tables;
}

// 复数就地基 2 FFT，实部虚部分开存，蝶形取数连续
void transform(float* re, float* im) {
    const Tables& t = tables();
    int32_t stage = 0;
    for (int32_t len = 2; len <= kComplex; len <<= 1, ++stage) {
        const int32_t half = len >> 1;
        const float* wr = t.stageRe + t.offset[stage];
        const float* wi = t.stageIm + t.offset[stage];
        for (int32_t start = 0; start < kComplex; start += len) {
            float* ar = re + start;
            float* ai = im + start;
            float* br = re + start + half;
            float* bi = im + start + half;
            int32_t k = 0;
            // half 不小于 4 时整段走向量；更短的级数由标量收尾，占比不到一成
            for (; k + 4 <= half; k += 4) {
                const float32x4_t wrv = vld1q_f32(wr + k);
                const float32x4_t wiv = vld1q_f32(wi + k);
                const float32x4_t tr = vld1q_f32(br + k);
                const float32x4_t ti = vld1q_f32(bi + k);
                const float32x4_t ur = vld1q_f32(ar + k);
                const float32x4_t ui = vld1q_f32(ai + k);
                const float32x4_t pr =
                    vsubq_f32(vmulq_f32(tr, wrv), vmulq_f32(ti, wiv));
                const float32x4_t pi =
                    vaddq_f32(vmulq_f32(tr, wiv), vmulq_f32(ti, wrv));
                vst1q_f32(ar + k, vaddq_f32(ur, pr));
                vst1q_f32(ai + k, vaddq_f32(ui, pi));
                vst1q_f32(br + k, vsubq_f32(ur, pr));
                vst1q_f32(bi + k, vsubq_f32(ui, pi));
            }
            for (; k < half; ++k) {
                const float tr = br[k] * wr[k] - bi[k] * wi[k];
                const float ti = br[k] * wi[k] + bi[k] * wr[k];
                const float ur = ar[k];
                const float ui = ai[k];
                ar[k] = ur + tr;
                ai[k] = ui + ti;
                br[k] = ur - tr;
                bi[k] = ui - ti;
            }
        }
    }
}

// 加窗并按奇偶打包成复数，顺带完成位反转重排
void pack(const SpectrumScratch& scratch, const float* samples, float* re, float* im) {
    const Tables& t = tables();
    const float* window = scratch.window;
    for (int32_t k = 0; k < kComplex; ++k) {
        const int32_t target = t.reversed[k];
        re[target] = samples[2 * k] * window[2 * k];
        im[target] = samples[2 * k + 1] * window[2 * k + 1];
    }
}

// 由 1024 点复谱还原 2048 点实信号的半谱功率
void powerSpectrum(const float* re, const float* im, float* power) {
    const Tables& t = tables();
    for (int32_t k = 0; k < kComplex; ++k) {
        const int32_t mirror = (kComplex - k) & (kComplex - 1);
        const float ar = re[k];
        const float ai = im[k];
        const float br = re[mirror];
        const float bi = -im[mirror];
        // 偶序列与奇序列的谱
        const float evenRe = 0.5f * (ar + br);
        const float evenIm = 0.5f * (ai + bi);
        const float diffRe = ar - br;
        const float diffIm = ai - bi;
        const float oddRe = 0.5f * diffIm;
        const float oddIm = -0.5f * diffRe;
        const float kr = t.kernelRe[k];
        const float ki = t.kernelIm[k];
        const float xr = evenRe + (oddRe * kr - oddIm * ki);
        const float xi = evenIm + (oddRe * ki + oddIm * kr);
        power[k] = xr * xr + xi * xi;
        if (k == 0) {
            // 奈奎斯特桶只在 k=0 这一支上还原
            const float nr = evenRe - oddRe;
            const float ni = evenIm - oddIm;
            power[kComplex] = nr * nr + ni * ni;
        }
    }
}

// 行内取平均功率，行末桶号向上取整，与 Kotlin 侧逐位同序
void foldBands(const float* power, float* out, int32_t rows) {
    int32_t bin = 0;
    for (int32_t row = 0; row < rows; ++row) {
        const int32_t end = ((row + 1) * kBins + rows - 1) / rows;
        float acc = 0.0f;
        int32_t count = 0;
        while (bin < end && bin < kBins) {
            acc += power[bin];
            ++bin;
            ++count;
        }
        out[row] = count > 0 ? acc / count : 0.0f;
    }
}

}  // namespace

SpectrumScratch* createScratch(const float* window, int32_t sampleCount) {
    if (window == nullptr || sampleCount != SpectrumBudget::kSampleCount) return nullptr;
    auto* scratch = static_cast<SpectrumScratch*>(std::malloc(sizeof(SpectrumScratch)));
    if (scratch == nullptr) return nullptr;
    std::memcpy(scratch->window, window, sizeof(scratch->window));
    return scratch;
}

void destroyScratch(SpectrumScratch* scratch) {
    std::free(scratch);
}

void analyseWindow(SpectrumScratch* scratch, const float* samples, float* out, int32_t rows) {
    if (scratch == nullptr || samples == nullptr || out == nullptr || rows <= 0) return;
    pack(*scratch, samples, scratch->re, scratch->im);
    transform(scratch->re, scratch->im);
    powerSpectrum(scratch->re, scratch->im, scratch->power);
    foldBands(scratch->power, out, rows);
}

}  // namespace echotide
