#!/usr/bin/env python3
# Copyright (C) 2026 Evilgodxu. Licensed under AGPL-3.0 (see repository LICENSE).
"""MP3（Layer III）标准常量表的生成器。

这些表是 ISO/IEC 11172-3 与 13818-3 规定的常量（Huffman 码、比例因子带、合成窗等），
本身没有实现逻辑；为避免手抄出错，统一从 FFmpeg 的对应表里抽取后按本项目的形状重排。

用法：python tools/mp3_fixture/gen_tables.py <ffmpeg 源码根目录> [输出目录]
输出 Mp3Tables.h 与 Mp3Tables.cpp，覆盖写。
"""

import os
import re
import sys


def read_source(ffmpeg_root, relative):
    with open(os.path.join(ffmpeg_root, "libavcodec", relative), "r", encoding="utf-8") as handle:
        return handle.read()


def array_body(text, name):
    """取出 C 数组初始化列表的正文（去掉注释与反斜杠续行）"""
    match = re.search(r"\b" + name + r"\s*\[[^=]*?=\s*\{", text)
    if match is None:
        raise SystemExit(f"找不到数组 {name}")
    start = match.end()
    depth = 1
    index = start
    while depth > 0:
        char = text[index]
        if char == "{":
            depth += 1
        elif char == "}":
            depth -= 1
        index += 1
    body = text[start:index - 1]
    body = re.sub(r"/\*.*?\*/", " ", body, flags=re.S)
    body = re.sub(r"//[^\n]*", " ", body)
    return body


NUMBER = re.compile(
    r"-?(?:0[xX][0-9a-fA-F]+|\d+\.\d*(?:[eE][-+]?\d+)?|\d+(?:[eE][-+]?\d+)?)"
)


def parse_numbers(text):
    values = []
    for value in NUMBER.findall(text):
        if value.lower().startswith("0x") or value.lower().startswith("-0x"):
            values.append(int(value, 0))
        elif "." in value or "e" in value or "E" in value:
            values.append(float(value))
        else:
            values.append(int(value, 0))
    return values


def array_values(text, name):
    """按出现顺序取出所有整数"""
    return parse_numbers(array_body(text, name))


def nested_values(text, name):
    """按花括号层级解析成嵌套列表（正文只含数字、花括号与逗号）"""
    body = array_body(text, name).replace("{", "[").replace("}", "]")
    return eval("[" + body + "]")  # noqa: S307 - 只喂 C 数组正文

def huffman_entries(lengths, symbols):
    """把 (码长, 符号) 序列压成按码值升序的查表项，高位是 19 位左对齐码值。

    码值按表内出现顺序依次分配（每项占 2^(32-码长)），因此码值单调递增，不必再排序。
    同一码长上的码值并不连续（短码与长码的子树交错），解码端只能按左对齐码值二分，
    不能像规范码那样用「本码长起始值 + 偏移」的区间判断。
    每项 = (码值 << 13) | (码长 << 8) | 符号，码值 19 位、码长 5 位、符号 8 位。
    码值取 32 位累加器的高 19 位（即左对齐到 19 位），这样不同码长的码值仍按前缀可比。
    """
    entries = []
    code = 0
    for length, symbol in zip(lengths, symbols):
        entries.append(((code >> 13) << 13) | (length << 8) | symbol)
        code += 1 << (32 - length)
    return entries


def quad_lookup(codes, bits):
    """quad 表的直接查表：下标为定长比特，值为 (符号 << 3) | 码长（0 表示非法）"""
    width = max(bits)
    table = [0] * (1 << width)
    for symbol, (code, length) in enumerate(zip(codes, bits)):
        shift = width - length
        for low in range(1 << shift):
            table[(code << shift) | low] = (symbol << 3) | length
    return width, table


def synthesis_window(enwindow):
    """按 ISO 的对称与交替取反规则展开成 512 抽头浮点窗

    FFmpeg 的定点表按 2^16 量化，除掉即得标准窗值。
    """
    window = [0.0] * 512
    for i in range(257):
        value = enwindow[i] / 65536.0
        window[i] = value
        if i != 0:
            window[512 - i] = -value if (i & 63) != 0 else value
    return window


def format_floats(values, per_line, indent):
    lines = []
    for start in range(0, len(values), per_line):
        chunk = values[start:start + per_line]
        lines.append(indent + "    " + ", ".join(f"{v:.10e}f" for v in chunk) + ",")
    return "\n".join(lines)


def format_ints(values, per_line, indent):
    lines = []
    for start in range(0, len(values), per_line):
        chunk = values[start:start + per_line]
        lines.append(indent + "    " + ", ".join(str(v) for v in chunk) + ",")
    return "\n".join(lines)


def main():
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    ffmpeg_root = sys.argv[1]
    out_dir = sys.argv[2] if len(sys.argv) > 2 else os.path.join(
        "app", "src", "main", "cpp", "echotide_codec", "mp3"
    )

    common = read_source(ffmpeg_root, "mpegaudiodec_common.c")
    float_source = read_source(ffmpeg_root, "mpegaudiodec_float.c")
    dsp_data = read_source(ffmpeg_root, "mpegaudiodsp_data.c")

    lengths = array_values(common, "mpa_hufflens")
    symbols = array_values(common, "mpa_huffsymbols")
    sizes = array_values(common, "mpa_huff_sizes_minus_one")
    selectors = nested_values(common, "ff_mpa_huff_data")
    quad_codes = nested_values(common, "mpa_quad_codes")
    quad_bits = nested_values(common, "mpa_quad_bits")
    band_long = nested_values(common, "ff_band_size_long")
    band_short = nested_values(common, "ff_band_size_short")
    pretab = array_values(common, "ff_mpa_pretab")[-22:]
    slen = nested_values(common, "ff_slen_table")
    lsf_nsf = nested_values(common, "ff_lsf_nsf_table")
    enwindow = array_values(dsp_data, "ff_mpa_enwindow")
    csa = nested_values(float_source, "csa_table")
    intensity = [row[:7] for row in nested_values(float_source, "is_table")]

    if len(lengths) != len(symbols):
        raise SystemExit("Huffman 码长与符号数量不一致")

    # 15 张 big-value 表，索引 1..15
    tables = [None] * 16
    offset = 0
    for index, size in enumerate(sizes):
        count = size + 1
        chunk_lengths = lengths[offset:offset + count]
        chunk_symbols = symbols[offset:offset + count]
        offset += count
        tables[index + 1] = huffman_entries(chunk_lengths, chunk_symbols)
    if offset != len(lengths):
        raise SystemExit("Huffman 表切分后仍有剩余")

    # 合成窗与失真：cs / ca 两列即反混叠系数
    window = synthesis_window(enwindow)
    alias_cs = [row[0] for row in csa]
    alias_ca = [row[1] for row in csa]

    # 比例因子带边界：长块 23 个边界（按对计）
    long_index = []
    for row in band_long:
        acc = [0]
        for size in row:
            acc.append(acc[-1] + (size >> 1))
        long_index.append(acc)

    quad = [quad_lookup(quad_codes[i], quad_bits[i]) for i in range(2)]

    header = []
    header.append("// MP3（Layer III）解码所需的音乐常量表，由 tools/mp3_fixture/gen_tables.py 生成，勿手改。")
    header.append("//")
    header.append("// 数值是 ISO/IEC 11172-3 与 13818-3 规定的码表与窗函数，与实现无关。")
    header.append("#ifndef ECHOTIDE_CODEC_MP3_TABLES_H_")
    header.append("#define ECHOTIDE_CODEC_MP3_TABLES_H_")
    header.append("")
    header.append("#include <cstdint>")
    header.append("")
    header.append("namespace echotide {")
    header.append("")
    header.append("/** 一张 Huffman 表：按 19 位左对齐码值升序排列的查表项，")
    header.append("    每项 = (码值 << 13) | (码长 << 8) | 符号，big-value 表的符号为 (x << 4) | y */")
    header.append("struct Mp3HuffmanTable {")
    header.append("    const uint32_t* entries;")
    header.append("    int32_t count;")
    header.append("};")
    header.append("")
    header.append("/** big_values 的选择器：table_select 取值 0..31 映射到具体码表与线性位数 */")
    header.append("struct Mp3HuffmanSelector {")
    header.append("    uint8_t table;    // 0 表示该区间全零，否则取 kMp3HuffmanTables 的下标")
    header.append("    uint8_t lineBits; // 值等于 15 时追加的位数")
    header.append("};")
    header.append("")
    header.append("/** 一组采样率的比例因子带：尺寸用于按带遍历，边界用于按样本定位 */")
    header.append("struct Mp3BandTable {")
    header.append("    const uint8_t* longSizes;   // 22 项，每个长块的带行数")
    header.append("    const uint8_t* shortSizes;  // 13 项，每个短块带的带行数（单窗）")
    header.append("    const uint16_t* longIndex;  // 23 项，长块各带起点，按对（两行）计")
    header.append("};")
    header.append("")
    header.append("extern const Mp3HuffmanTable kMp3HuffmanTables[16];")
    header.append("extern const Mp3HuffmanSelector kMp3HuffmanSelectors[32];")
    header.append("")
    header.append("/** count1 的直接查表：下标为码长上限内的比特，值为 (符号 << 3) | 码长，0 为非法 */")
    header.append("struct Mp3QuadTable {")
    header.append("    int32_t bitCount;              // 查表需要的位数")
    header.append("    const uint8_t* lookup;         // 2^bitCount 项")
    header.append("};")
    header.append("extern const Mp3QuadTable kMp3QuadTables[2];")
    header.append("")
    header.append("extern const Mp3BandTable kMp3Bands[9];")
    header.append("")
    header.append("/** MPEG-1 的比例因子位数 */")
    header.append("extern const uint8_t kMp3Slen1[16];")
    header.append("extern const uint8_t kMp3Slen2[16];")
    header.append("")
    header.append("/** LSF 的比例因子分组 [tindex2][tindex][4] */")
    header.append("extern const uint8_t kMp3LsfNsf[6][3][4];")
    header.append("")
    header.append("/** 预加重用的 pretab，MPEG-1 长块 */")
    header.append("extern const uint8_t kMp3Pretab[22];")
    header.append("")
    header.append("/** 多相合成的 512 抽头窗 */")
    header.append("extern const float kMp3SynthesisWindow[512];")
    header.append("")
    header.append("/** 反混叠蝶形的两列系数 */")
    header.append("extern const float kMp3AliasCs[8];")
    header.append("extern const float kMp3AliasCa[8];")
    header.append("")
    header.append("/** 强度立体声的两列比例：第一列给主声道，第二列给副声道 */")
    header.append("extern const float kMp3IntensityTable[2][7];")
    header.append("")
    header.append("}  // namespace echotide")
    header.append("")
    header.append("#endif  // ECHOTIDE_CODEC_MP3_TABLES_H_")
    header.append("")

    source = []
    source.append('#include "Mp3Tables.h"')
    source.append("")
    source.append("namespace echotide {")
    source.append("")
    source.append("namespace {")
    source.append("")
    for index in range(1, 16):
        entries = tables[index]
        source.append(f"const uint32_t kHuffmanEntries{index}[{len(entries)}] = {{")
        source.append(format_ints(entries, 8, ""))
        source.append("};")
        source.append("")
    for index, row in enumerate(band_long):
        source.append(f"const uint8_t kLongSizes{index}[22] = {{")
        source.append(format_ints(row, 22, ""))
        source.append("};")
        source.append(f"const uint8_t kShortSizes{index}[13] = {{")
        source.append(format_ints(band_short[index], 13, ""))
        source.append("};")
        source.append(f"const uint16_t kLongIndex{index}[23] = {{")
        source.append(format_ints(long_index[index], 23, ""))
        source.append("};")
        source.append("")
    for index in range(2):
        width, lookup = quad[index]
        source.append(f"const uint8_t kQuadLookup{index}[{len(lookup)}] = {{")
        source.append(format_ints(lookup, 16, ""))
        source.append("};")
        source.append(f"// 查表位宽 {width}")
        source.append("")

    source.append("}  // namespace")
    source.append("")
    source.append("const Mp3HuffmanTable kMp3HuffmanTables[16] = {")
    source.append("    { nullptr, 0 },")
    for index in range(1, 16):
        source.append(f"    {{ kHuffmanEntries{index}, {len(tables[index])} }},")
    source.append("};")
    source.append("")
    source.append("const Mp3HuffmanSelector kMp3HuffmanSelectors[32] = {")
    for table, line_bits in ((row[0], row[1]) for row in selectors):
        source.append(f"    {{ {table}, {line_bits} }},")
    source.append("};")
    source.append("")
    source.append("const Mp3QuadTable kMp3QuadTables[2] = {")
    for index in range(2):
        source.append(f"    {{ {quad[index][0]}, kQuadLookup{index} }},")
    source.append("};")
    source.append("")
    source.append("const Mp3BandTable kMp3Bands[9] = {")
    for index in range(9):
        source.append(f"    {{ kLongSizes{index}, kShortSizes{index}, kLongIndex{index} }},")
    source.append("};")
    source.append("")
    source.append("const uint8_t kMp3Slen1[16] = {")
    source.append(format_ints(slen[0], 16, ""))
    source.append("};")
    source.append("")
    source.append("const uint8_t kMp3Slen2[16] = {")
    source.append(format_ints(slen[1], 16, ""))
    source.append("};")
    source.append("")
    source.append("const uint8_t kMp3LsfNsf[6][3][4] = {")
    for row in lsf_nsf:
        source.append("    { " + ", ".join("{" + ", ".join(str(v) for v in group) + "}" for group in row) + " },")
    source.append("};")
    source.append("")
    source.append("const uint8_t kMp3Pretab[22] = {")
    source.append(format_ints(pretab, 22, ""))
    source.append("};")
    source.append("")
    source.append("const float kMp3SynthesisWindow[512] = {")
    source.append(format_floats(window, 4, ""))
    source.append("};")
    source.append("")
    source.append("const float kMp3AliasCs[8] = {")
    source.append(format_floats(alias_cs, 4, ""))
    source.append("};")
    source.append("")
    source.append("const float kMp3AliasCa[8] = {")
    source.append(format_floats(alias_ca, 4, ""))
    source.append("};")
    source.append("")
    source.append("const float kMp3IntensityTable[2][7] = {")
    for row in intensity:
        source.append("    { " + ", ".join(f"{value:.10e}f" for value in row) + " },")
    source.append("};")
    source.append("")
    source.append("}  // namespace echotide")
    source.append("")

    os.makedirs(out_dir, exist_ok=True)
    with open(os.path.join(out_dir, "Mp3Tables.h"), "w", encoding="utf-8", newline="\n") as handle:
        handle.write("\n".join(header))
    with open(os.path.join(out_dir, "Mp3Tables.cpp"), "w", encoding="utf-8", newline="\n") as handle:
        handle.write("\n".join(source))
    print(f"Huffman 符号 {len(symbols)} 个，表 {len(tables) - 1} 张，输出到 {out_dir}")


if __name__ == "__main__":
    main()
