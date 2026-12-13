package com.yichao.evilgodxu.data.music.analysis

import kotlin.math.log10
import kotlin.math.roundToInt

// 强度归一化：功率比 → 分贝 → 0..255
// 逐点调 log10 在整曲上是千万次库调用，改按浮点指数与尾数拆解查表插值
// 误差远小于一档强度（120dB / 255 ≈ 0.47dB），不改变取色结果
internal object DecibelTable {

    // 尾数查表 2048 档
    private const val MANTISSA_BITS = 11
    private const val MANTISSA_SIZE = 1 shl MANTISSA_BITS

    // 尾数低位用于相邻档线性插值
    private const val FRACTION_BITS = 23 - MANTISSA_BITS
    private const val FRACTION_SCALE = 1 shl FRACTION_BITS
    private const val FRACTION_MASK = FRACTION_SCALE - 1

    // 功率比下限，与原逐点实现一致：0 与次正规数都按 -90dB 记
    private const val MIN_RATIO = 1e-9f

    private const val LOG10_OF_2 = 0.3010299956639812f

    // 尾数 1..2 的 log10，末项供插值取右邻
    private val mantissaLog = FloatArray(MANTISSA_SIZE + 1) { index ->
        log10(1.0 + index.toDouble() / MANTISSA_SIZE).toFloat()
    }

    /** 功率比（相对整曲峰值）换成 0..255 强度档 */
    fun level(ratio: Float): Int {
        val safe = if (ratio < MIN_RATIO) MIN_RATIO else ratio
        val decibel = 10f * fastLog10(safe)
        val scaled = (decibel + SPECTROGRAM_DYNAMIC_RANGE_DB) / SPECTROGRAM_DYNAMIC_RANGE_DB
        return (scaled * 255f).roundToInt().coerceIn(0, 255)
    }

    /** log10 的查表近似：正规数按指数 2 的幂与尾数 1..2 拆开 */
    fun fastLog10(value: Float): Float {
        val bits = value.toRawBits()
        val exponent = ((bits shr 23) and 0xFF) - 127
        val mantissa = bits and 0x7FFFFF
        val index = mantissa shr FRACTION_BITS
        val fraction = (mantissa and FRACTION_MASK).toFloat() / FRACTION_SCALE
        val base = mantissaLog[index]
        return exponent * LOG10_OF_2 + base + (mantissaLog[index + 1] - base) * fraction
    }

    /** 库函数口径，供基准与单测核对近似误差 */
    fun exactLog10(value: Float): Float = log10(value.toDouble()).toFloat()
}
