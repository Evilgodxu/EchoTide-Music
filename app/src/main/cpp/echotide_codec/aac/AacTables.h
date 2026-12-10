// AAC-LC 解码所需的码表，由 tools/aac_fixture/gen_tables.py 生成，勿手改。
//
// 数值取自 ISO/IEC 14496-3 规定的 Huffman 码表、比例因子带边界与 TNS 分界。
#ifndef ECHOTIDE_CODEC_AAC_TABLES_H_
#define ECHOTIDE_CODEC_AAC_TABLES_H_

#include <cstdint>

namespace echotide {

/** 一条 Huffman 码：码值右对齐，symbol 为码表内的原始下标 */
struct AacHuffmanCode {
    uint32_t code;
    uint16_t symbol;
    uint8_t bits;
};

/** 一张频谱码表：码字 + 解码后指向 codebook_vector_idx 的打包下标 */
struct AacSpectralTable {
    const AacHuffmanCode* codes;
    const uint16_t* vectors;
    int32_t count;
    int32_t maxBits;
    /** 每码字的系数个数：4 或 2 */
    int32_t tupleSize;
    /** 该表是否跟随符号位 */
    int32_t hasSignBits;
};

extern const AacSpectralTable kAacSpectralTables[11];
extern const int32_t kAacSpectralSizes[11];

extern const AacHuffmanCode kAacScalefactorCodes[121];

/** 13 个采样率索引的长窗/短窗比例因子带边界（含末项 1024/128） */
extern const uint16_t kAacSwbOffsetLong[13][52];
extern const uint16_t kAacSwbOffsetShort[13][16];
extern const uint8_t kAacSwbCountLong[13];
extern const uint8_t kAacSwbCountShort[13];
extern const uint8_t kAacTnsMaxBandsLong[13];
extern const uint8_t kAacTnsMaxBandsShort[13];

/** TNS 反射系数表，按 (coef_compress, coef_res) 选择 */
extern const float* const kAacTnsMaps[4];
extern const int32_t kAacTnsMapSizes[4];

/** pow43 查表：0..15 的四分之三次方，更大的值用 cbrt 现算 */
extern const float kAacPow43[16];

}  // namespace echotide

#endif  // ECHOTIDE_CODEC_AAC_TABLES_H_
