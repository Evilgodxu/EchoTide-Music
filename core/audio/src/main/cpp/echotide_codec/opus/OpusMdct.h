// CELT 的反向 MDCT（低重叠窗），供 20 ms 以内的各帧长共用。
//
// 结构取自 RFC 6716 4.3.7：先把频域系数预旋转成 N/4 个复数点，做一次不做缩放的
// 复数 FFT，再后旋转、镜像加窗。FFT 用的是混合基（3/5/2），因为 N/4 一定是 15·2^k。
// 旋转因子在构造时按帧长一次算好，逐蝶形查表；这一层的输出与参考实现的浮点版
// 数值等价，误差只来自 FFT 的运算顺序。
#ifndef ECHOTIDE_CODEC_OPUS_MDCT_H_
#define ECHOTIDE_CODEC_OPUS_MDCT_H_

#include <cstdint>

namespace echotide {

class OpusMdct {
public:
    /** 最长帧 20 ms：1920 点输出、960 点输入 */
    static constexpr int32_t kMaxBins = 960;
    static constexpr int32_t kMaxFft = 480;
    static constexpr int32_t kOverlap = 120;
    /** 各 shift 的 FFT 根表长度之和：quarters/2 = 240 + 120 + 60 + 30 */
    static constexpr int32_t kMaxFftTwiddle = 450;
    static constexpr int32_t kMaxRadix = 5;

    OpusMdct();

    /** 混合基 FFT 的复数点，公开是为了让实现文件里的乘法辅助函数能引用它 */
    struct Complex {
        float re;
        float im;
    };

    /**
     * 反向变换：bins 个系数in[0..bins*stride) → 2*bins 点的时域样本，
     * 按 stride 交错写进 out。bins 由 shift 决定：120<<(3-shift)。
     * 调用方保证 out 至少有 kOverlap/2 + bins*? 的可写区间。
     */
    void backward(const float* in, float* out, int32_t shift, int32_t stride) const;

private:
    /**
     * 混合基 FFT。rootSize 是这一级变换的根长度，用来把任意一级的 k 折算成
     * 根表的索引：W_size^k == W_rootSize^(k*rootSize/size)。
     */
    void transformRecursive(const Complex* input, int32_t inputStride, Complex* output,
                            int32_t size, int32_t rootSize, const Complex* rootTwiddle,
                            Complex* arena) const;

    /** radix 2 与 radix 3 的合并步骤：固定表达式，省掉通用 radix 循环的幂递推 */
    void mergeRadix2(const Complex* sub, Complex* output, int32_t half,
                     const Complex* rootTwiddle, int32_t stride) const;
    void mergeRadix3(const Complex* sub, Complex* output, int32_t half,
                     const Complex* rootTwiddle, int32_t stride) const;

    /** 每种 shift 的旋转因子起点：按 960/480/240/120 依次累加，共 1800 项 */
    float twiddle_[1800];
    int32_t twiddleOffset_[4];
    /** 每种 shift 的 FFT 根旋转因子：长度 quarters/2，按 480/240/120/60 依次累加 */
    Complex fftTwiddle_[kMaxFftTwiddle];
    int32_t fftTwiddleOffset_[4];
    /** radix 点的 DFT 旋转因子，下标是 radix */
    Complex radixTwiddle_[kMaxRadix + 1][kMaxRadix];
};

}  // namespace echotide

#endif  // ECHOTIDE_CODEC_OPUS_MDCT_H_
