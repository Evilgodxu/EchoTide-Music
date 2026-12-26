// BS.1770-5 响度计量核：K 加权、400ms 滑窗、两级门限与 4 倍过采样真峰值。
//
// 与 Kotlin 侧 LoudnessMeter 同一套算式，逐样本循环从托管代码搬到 native；
// 输入直接读解码器交出的直接缓冲，不再经 FloatArray 中转。
// 只用 C++ 标准头与 NEON 外的可移植写法，不引入异常、RTTI 与 std 容器。
#ifndef ECHOTIDE_SPECTRUM_LOUDNESS_CORE_H_
#define ECHOTIDE_SPECTRUM_LOUDNESS_CORE_H_

#include <cstdint>

namespace echotide {

/** 与 Kotlin 侧 PcmFormat 的编码常量一一对应 */
enum class LoudnessPcmEncoding : int32_t {
    kInt16 = 2,
    kUInt8 = 3,
    kFloat = 4,
    kInt24Packed = 21,
    kInt32 = 22,
};

class LoudnessCore {
public:
    /**
     * 建计量现场；channels 须不小于 1，weights 与 weightCount 为各声道权重，
     * 声道号超出 weightCount 时按 1.0 计。失败返回 nullptr。
     */
    static LoudnessCore* create(int32_t sampleRate, int32_t channels, const double* weights,
                                int32_t weightCount);

    ~LoudnessCore();
    LoudnessCore(const LoudnessCore&) = delete;
    LoudnessCore& operator=(const LoudnessCore&) = delete;

    /**
     * 消费一块交错 PCM；data 为本机小端字节序，frames 为帧数（不含声道）。
     * encoding 取 LoudnessPcmEncoding；未知编码直接忽略本块。
     */
    void acceptPcm(const uint8_t* data, int32_t frames, int32_t encoding);

    /**
     * 输出 [响度 LUFS, 增益 dB, 真峰值]，无有效门限块时返回 false。
     */
    bool result(double* out) const;

private:
    struct Impl;
    Impl* impl_;

    explicit LoudnessCore(Impl* impl) : impl_(impl) {}
};

}  // namespace echotide

#endif  // ECHOTIDE_SPECTRUM_LOUDNESS_CORE_H_