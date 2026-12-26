package com.yichao.evilgodxu.core.audio.analysis


// 动态范围 120dB，0..1 映射 -120..0dB
const val SPECTROGRAM_DYNAMIC_RANGE_DB = 120f

// 时频强度矩阵，值按 frame * rows + row 存
// 第 row 行对应 row/rows 奈奎斯特
// 强度按 0..255 存一字节：取色查找表本就是 256 档，浮点只是白占四倍内存
// 不带 equals，规模大且只读
class Spectrogram(
    val values: ByteArray,
    val columns: Int,
    val rows: Int,
    // 解码采样率，频率轴上限为其奈奎斯特
    val sampleRate: Int,
) {

    // 单点强度，0f..1f
    fun intensityAt(column: Int, row: Int): Float =
        (values[column * rows + row].toInt() and 0xFF) / INTENSITY_MAX

    companion object {
        // 与 SpectrumPalette 的查找表档数一致
        const val INTENSITY_MAX = 255f
    }
}
