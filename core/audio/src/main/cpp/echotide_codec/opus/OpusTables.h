// RFC 6716 规定的常量表。数值由脚本从规范表生成，解码端必须逐位复现，勿手改。
// 生成脚本只留在开发机：这些表是标准的一部分，不属于任何实现逻辑。
#ifndef ECHOTIDE_CODEC_OPUS_TABLES_H_
#define ECHOTIDE_CODEC_OPUS_TABLES_H_

#include <cstdint>

namespace echotide::opus_tables {

constexpr int32_t kBandCount = 21;
constexpr int32_t kFrameSizes = 4;          // 2.5 / 5 / 10 / 20 ms
constexpr int32_t kQualitySteps = 11;       // 静态分配表的台阶数
constexpr int32_t kOverlap = 120;
constexpr float kPreEmphasis = 0.85000610f;  // 去加重系数
constexpr int32_t kShortMdctSize = 120;

extern const float kWindow[kOverlap];
extern const int16_t kEBands[kBandCount + 1];
extern const int16_t kLogN[kBandCount];
extern const uint8_t kAllocVectors[kQualitySteps * kBandCount];
extern const int16_t kCacheIndex[5 * kBandCount];
extern const uint8_t kCacheBits[392];
extern const uint8_t kCacheCaps[4 * 2 * kBandCount];
extern const uint8_t kEnergyProbModel[kFrameSizes][2][42];
extern const int8_t kTfSelectTable[kFrameSizes][8];
extern const uint8_t kTrimIcdf[11];
extern const uint8_t kSpreadIcdf[4];
extern const uint8_t kTapsetIcdf[3];
extern const uint8_t kLog2FracTable[24];
extern const float kEMeans[kBandCount];
/**
 * PVQ 组合数 U(m, k)（m = min(n, k) 为行，行内按 k 递增），
 * 下标 = kPvqUOffset[m] + k - m。只覆盖解码侧可达的带宽与脉冲数组合。
 */
extern const uint32_t kPvqU[919];
extern const int16_t kPvqUOffset[15];

}  // namespace echotide::opus_tables

#endif  // ECHOTIDE_CODEC_OPUS_TABLES_H_
