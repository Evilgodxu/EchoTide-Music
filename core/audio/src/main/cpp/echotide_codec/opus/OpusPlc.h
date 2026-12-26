// CELT 丢包隐藏（PLC）与舒适噪声（CNG）。
//
// 与 libopus 的 celt_decode_lost() 对应：收到丢包标记时，用解码历史外推一帧，
// 让时间轴继续推进而不是吐静音。两种模式：
//   - 周期外推：从最近一段激励里找基音周期，按周期复制并逐周期衰减；
//   - 噪声填充：基音不可信（首帧即丢、静音段、已连续丢包超过 40 ms）时，
//     用伪随机谱形重建能量包络衰落后的噪声。
// LPCNet 深度学习 PLC（libopus 1.6 的 DRED/LACE）不在此列——需要额外模型权重，
// 且它只是锦上添花；这里只做规范里的基础两种。
#ifndef ECHOTIDE_CODEC_OPUS_PLC_H_
#define ECHOTIDE_CODEC_OPUS_PLC_H_

#include <cstdint>

namespace echotide {

/** 周期外推用到的长度上限，与 libopus 的 MAX_PERIOD 一致 */
constexpr int32_t kPlcMaxPeriod = 1024;
/** CELT PLC 的 LPC 阶数 */
constexpr int32_t kPlcLpcOrder = 24;
/** 基音搜索范围（48 kHz 下的样本） */
constexpr int32_t kPlcPitchMin = 100;
constexpr int32_t kPlcPitchMax = 720;

/** 自相关：把 window[0,overlap) 作为左沿坡道加在 len 点序列上，累加成 order+1 个系数 */
void PlcAutocorr(const float* x, float* ac, const float* window, int32_t overlap, int32_t order,
                 int32_t len);

/** Levinson-Durbin：由自相关求 LPC 系数，失败（能量为零）返回 false */
bool PlcLpc(float* lpc, const float* ac, int32_t order);

/** FIR 滤波：y = fir(x)，前 order 个历史取 mem */
void PlcFir(const float* x, const float* lpc, float* y, int32_t len, int32_t order,
            const float* mem);

/** IIR 合成滤波：y[n] = x[n] - sum lpc[i] * y[n-1-i]，历史取 mem */
void PlcIir(const float* x, const float* lpc, float* y, int32_t len, int32_t order,
            const float* mem);

/** 在 low-passed 信号里找基音周期，返回 [kPlcPitchMin, kPlcPitchMax] 内的滞后长度 */
int32_t PlcPitchSearch(const float* const* signal, int32_t stride, int32_t channels,
                       int32_t length);

}  // namespace echotide

#endif  // ECHOTIDE_CODEC_OPUS_PLC_H_
