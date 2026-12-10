// RFC 6716 规定的 SILK 常量表，由开发机脚本从规范表生成，勿手改。
#ifndef ECHOTIDE_CODEC_SILK_TABLES_H_
#define ECHOTIDE_CODEC_SILK_TABLES_H_

#include <cstdint>

namespace echotide::silk_tables {

extern const int16_t kStereoPredQuantQ13[16];
extern const uint8_t kStereoPredJointIcdf[25];
extern const uint8_t kStereoOnlyCodeMidIcdf[2];
extern const uint8_t kLbrrFlags2Icdf[3];
extern const uint8_t kLbrrFlags3Icdf[7];
extern const uint8_t kLsbIcdf[2];
extern const uint8_t kLtpscaleIcdf[3];
extern const uint8_t kTypeOffsetVadIcdf[4];
extern const uint8_t kTypeOffsetNoVadIcdf[2];
extern const uint8_t kNlsfInterpolationFactorIcdf[5];
extern const int16_t kQuantizationOffsetsQ10[4];
extern const int16_t kLtpscalesTableQ14[3];
extern const uint8_t kUniform3Icdf[3];
extern const uint8_t kUniform4Icdf[4];
extern const uint8_t kUniform5Icdf[5];
extern const uint8_t kUniform6Icdf[6];
extern const uint8_t kUniform8Icdf[8];
extern const uint8_t kNlsfExtIcdf[7];
extern const uint8_t kGainIcdf[24];
extern const uint8_t kDeltaGainIcdf[41];
extern const uint8_t kPitchLagIcdf[32];
extern const uint8_t kPitchDeltaIcdf[21];
extern const uint8_t kPitchContourIcdf[34];
extern const uint8_t kPitchContourNbIcdf[11];
extern const uint8_t kPitchContour10MsIcdf[12];
extern const uint8_t kPitchContour10MsNbIcdf[3];
extern const uint8_t kLtpPerIndexIcdf[3];
extern const uint8_t kLtpGainIcdf0[8];
extern const uint8_t kLtpGainIcdf1[16];
extern const uint8_t kLtpGainIcdf2[32];
extern const int8_t kLtpGainVq0[40];
extern const int8_t kLtpGainVq1[80];
extern const int8_t kLtpGainVq2[160];
extern const int8_t kLtpVqSizes[3];
extern const uint8_t kMaxPulsesTable[4];
extern const uint8_t kPulsesPerBlockIcdf[180];
extern const uint8_t kRateLevelsIcdf[18];
extern const uint8_t kShellCodeTable0[152];
extern const uint8_t kShellCodeTable1[152];
extern const uint8_t kShellCodeTable2[152];
extern const uint8_t kShellCodeTable3[152];
extern const uint8_t kShellCodeTableOffsets[17];
extern const uint8_t kSignIcdf[42];
extern const int8_t kCbLagsStage2[44];
extern const int8_t kCbLagsStage210Ms[6];
extern const int8_t kCbLagsStage3[136];
extern const int8_t kCbLagsStage310Ms[24];
extern const int16_t kLsfcostabFixQ12[129];
extern const uint8_t kNlsfCb1NbMbQ8[320];
extern const int16_t kNlsfCb1WghtQ9[320];
extern const uint8_t kNlsfCb1IcdfNbMb[64];
extern const uint8_t kNlsfPredNbMbQ8[18];
extern const uint8_t kNlsfCb2SelectNbMb[160];
extern const uint8_t kNlsfCb2IcdfNbMb[72];
extern const int16_t kNlsfDeltaMinNbMbQ15[11];
extern const uint8_t kNlsfCb1WbQ8[512];
extern const int16_t kNlsfCb1WbWghtQ9[512];
extern const uint8_t kNlsfCb1IcdfWb[64];
extern const uint8_t kNlsfPredWbQ8[30];
extern const uint8_t kNlsfCb2SelectWb[256];
extern const uint8_t kNlsfCb2IcdfWb[72];
extern const int16_t kNlsfDeltaMinWbQ15[17];

}  // namespace echotide::silk_tables

#endif  // ECHOTIDE_CODEC_SILK_TABLES_H_
