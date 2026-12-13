#pragma once

#include <cstdint>

namespace echotide {

/**
 * 有理比重采样核：多相窗函数 sinc 卷积。
 *
 * 系数表由 Kotlin 侧按 Kaiser 窗设计并整表传入，本核只做三件事：
 * 维护源帧历史、按整数相位推演输出位置、逐抽头做双精度乘加。
 * 全程双精度、无浮点相位累加，长曲不漂移；系数按相位归一化，直流增益精确为 1。
 *
 * 不用异常、RTTI 与 std 容器，内存走 malloc/realloc/free，与解码库同一套精简约定。
 */
class ResamplerCore {
public:
    /** media3 C.ENCODING_PCM_* 的取值，与 AudioFormat 一致 */
    enum PcmEncoding : int32_t {
        kEncoding8Bit = 3,
        kEncoding16Bit = 2,
        kEncoding24Bit = 21,
        kEncoding32Bit = 22,
        kEncodingFloat = 4,
    };

    static constexpr int32_t kStatusInvalidHandle = -20;
    static constexpr int32_t kStatusOutOfMemory = -21;
    static constexpr int32_t kStatusEncodingUnsupported = -22;
    static constexpr int32_t kStatusInvalidBuffer = -23;

    /**
     * 接管系数表的一份拷贝与历史缓冲。
     * [phases] 与 [sourceStep] 构成最简整数比，[taps] 是每相位抽头数。
     */
    ResamplerCore(const double* coefficients, int32_t phases, int32_t taps, int32_t sourceStep,
                  int32_t channels);
    ~ResamplerCore();

    ResamplerCore(const ResamplerCore&) = delete;
    ResamplerCore& operator=(const ResamplerCore&) = delete;

    /**
     * 重采样一块交错 PCM，写出到 [output]（双精度交错）。
     * 返回写出的帧数，负值为状态码；[maxFrames] 不足时只写到容量为止。
     */
    int32_t process(const uint8_t* input, int32_t inputOffset, int32_t frames, int32_t encoding,
                    double* output, int32_t maxFrames);

    /** 曲末补零吐尽滤波器尾部；只奏效一次，之后返回 0 */
    int32_t drain(double* output, int32_t maxFrames);

    /** 声道数，供 Kotlin 侧核对输出缓冲容量 */
    int32_t channelCount() const { return channels_; }

    /** 丢掉历史与相位，回到刚建立时的状态 */
    void reset();

private:
    int32_t appendInput(const uint8_t* input, int32_t frames, int32_t encoding);
    bool appendSilence(int32_t frames);
    bool ensureHistory(int32_t extraFrames);
    int32_t render(double* output, int32_t maxFrames);
    void discardConsumed();

    double* coefficients_;
    double* history_;
    const int32_t phases_;
    const int32_t taps_;
    const int32_t halfTaps_;
    const int32_t sourceStep_;
    const int32_t channels_;
    int32_t historyCapacityFrames_;
    int32_t historyFrames_;
    int64_t phaseAccumulator_;
    bool tailFlushed_;
};

}  // namespace echotide
