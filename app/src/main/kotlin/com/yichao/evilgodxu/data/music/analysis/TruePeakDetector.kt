package com.yichao.evilgodxu.data.music.analysis

import kotlin.math.abs

/**
 * ITU-R BS.1770-5 Annex 2 真峰值：48 阶 4 相 FIR 插值做 4 倍过采样，
 * 在原始样本与插值样本中取绝对值最大。
 */
internal class TruePeakDetector {

    // 环形历史，保存最近 12 个原始样本供 4 个相位共用
    private val history = DoubleArray(TAPS)

    // 指向最近写入的样本
    private var cursor = TAPS - 1
    private var samplePeak = 0.0
    private var oversampledPeak = 0.0

    fun accept(sample: Float) {
        val raw = sample.toDouble()
        val magnitude = abs(raw)
        if (magnitude > samplePeak) samplePeak = magnitude

        cursor++
        if (cursor == TAPS) cursor = 0
        history[cursor] = raw
        val peak = interpolatedPeak(history, cursor)
        if (peak > oversampledPeak) oversampledPeak = peak
    }

    /**
     * 收尾：FIR 为因果滤波，末尾样本的插值峰值可能落在输入结束之后，
     * 用一段零尾把滤波器状态走完，但不改动实时状态。
     */
    fun finishedPeak(): Double {
        var peak = maxOf(samplePeak, oversampledPeak)
        val tail = history.copyOf()
        var tailCursor = cursor
        repeat(TAPS - 1) {
            tailCursor++
            if (tailCursor == TAPS) tailCursor = 0
            tail[tailCursor] = 0.0
            val interpolated = interpolatedPeak(tail, tailCursor)
            if (interpolated > peak) peak = interpolated
        }
        return peak
    }

    // 当前窗口四个相位的插值结果取最大绝对值
    private fun interpolatedPeak(history: DoubleArray, cursor: Int): Double {
        var phase0 = 0.0
        var phase1 = 0.0
        var phase2 = 0.0
        var phase3 = 0.0
        var index = cursor
        for (tap in 0 until TAPS) {
            val value = history[index]
            phase0 += PHASE_0[tap] * value
            phase1 += PHASE_1[tap] * value
            phase2 += PHASE_2[tap] * value
            phase3 += PHASE_3[tap] * value
            index--
            if (index < 0) index = TAPS - 1
        }
        return maxOf(abs(phase0), abs(phase1), abs(phase2), abs(phase3))
    }

    private companion object {

        const val TAPS = 12

        // BS.1770-5 Annex 2 表：48 阶 4 相 FIR 插值滤波器，每相 12 抽头
        val PHASE_0 = doubleArrayOf(
            0.0017089843750, 0.0109863281250, -0.0196533203125, 0.0332031250000,
            -0.0594482421875, 0.1373291015625, 0.9721679687500, -0.1022949218750,
            0.0476074218750, -0.0266113281250, 0.0148925781250, -0.0083007812500,
        )
        val PHASE_1 = doubleArrayOf(
            -0.0291748046875, 0.0292968750000, -0.0517578125000, 0.0891113281250,
            -0.1665039062500, 0.4650878906250, 0.7797851562500, -0.2003173828125,
            0.1015625000000, -0.0582275390625, 0.0330810546875, -0.0189208984375,
        )
        val PHASE_2 = doubleArrayOf(
            -0.0189208984375, 0.0330810546875, -0.0582275390625, 0.1015625000000,
            -0.2003173828125, 0.7797851562500, 0.4650878906250, -0.1665039062500,
            0.0891113281250, -0.0517578125000, 0.0292968750000, -0.0291748046875,
        )
        val PHASE_3 = doubleArrayOf(
            -0.0083007812500, 0.0148925781250, -0.0266113281250, 0.0476074218750,
            -0.1022949218750, 0.9721679687500, 0.1373291015625, -0.0594482421875,
            0.0332031250000, -0.0196533203125, 0.0109863281250, 0.0017089843750,
        )
    }
}
