// MP3（Layer III）解码所需的音乐常量表，由 tools/mp3_fixture/gen_tables.py 生成，勿手改。
//
// 数值是 ISO/IEC 11172-3 与 13818-3 规定的码表与窗函数，与实现无关。
#ifndef ECHOTIDE_CODEC_MP3_TABLES_H_
#define ECHOTIDE_CODEC_MP3_TABLES_H_

#include <cstdint>

namespace echotide {

/** 一张 Huffman 表：按 19 位左对齐码值升序排列的查表项，
    每项 = (码值 << 13) | (码长 << 8) | 符号，big-value 表的符号为 (x << 4) | y */
struct Mp3HuffmanTable {
    const uint32_t* entries;
    int32_t count;
};

/** big_values 的选择器：table_select 取值 0..31 映射到具体码表与线性位数 */
struct Mp3HuffmanSelector {
    uint8_t table;    // 0 表示该区间全零，否则取 kMp3HuffmanTables 的下标
    uint8_t lineBits; // 值等于 15 时追加的位数
};

/** 一组采样率的比例因子带：尺寸用于按带遍历，边界用于按样本定位 */
struct Mp3BandTable {
    const uint8_t* longSizes;   // 22 项，每个长块的带行数
    const uint8_t* shortSizes;  // 13 项，每个短块带的带行数（单窗）
    const uint16_t* longIndex;  // 23 项，长块各带起点，按对（两行）计
};

extern const Mp3HuffmanTable kMp3HuffmanTables[16];
extern const Mp3HuffmanSelector kMp3HuffmanSelectors[32];

/** count1 的直接查表：下标为码长上限内的比特，值为 (符号 << 3) | 码长，0 为非法 */
struct Mp3QuadTable {
    int32_t bitCount;              // 查表需要的位数
    const uint8_t* lookup;         // 2^bitCount 项
};
extern const Mp3QuadTable kMp3QuadTables[2];

extern const Mp3BandTable kMp3Bands[9];

/** MPEG-1 的比例因子位数 */
extern const uint8_t kMp3Slen1[16];
extern const uint8_t kMp3Slen2[16];

/** LSF 的比例因子分组 [tindex2][tindex][4] */
extern const uint8_t kMp3LsfNsf[6][3][4];

/** 预加重用的 pretab，MPEG-1 长块 */
extern const uint8_t kMp3Pretab[22];

/** 多相合成的 512 抽头窗 */
extern const float kMp3SynthesisWindow[512];

/** 反混叠蝶形的两列系数 */
extern const float kMp3AliasCs[8];
extern const float kMp3AliasCa[8];

/** 强度立体声的两列比例：第一列给主声道，第二列给副声道 */
extern const float kMp3IntensityTable[2][7];

}  // namespace echotide

#endif  // ECHOTIDE_CODEC_MP3_TABLES_H_
