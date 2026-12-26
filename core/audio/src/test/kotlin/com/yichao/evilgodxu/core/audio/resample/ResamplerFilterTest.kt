package com.yichao.evilgodxu.core.audio.resample

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 滤波器设计：抽头数、归一化与频率响应，卷积核由真机测试覆盖 */
class ResamplerFilterTest {

    @Test
    fun `抽头数按过渡带宽度定`() {
        // 过渡带越窄抽头越多：96k→48k 比 44.1k→48k 更窄，192k→48k 再窄一倍
        assertEquals(230, ResamplerFilter.tapCount(96_000, 48_000))
        assertEquals(206, ResamplerFilter.tapCount(44_100, 48_000))
        assertEquals(458, ResamplerFilter.tapCount(192_000, 48_000))
        assertEquals(410, ResamplerFilter.tapCount(88_200, 44_100))
    }

    @Test
    fun `升采样抽头数与过渡带匹配输入采样率`() {
        // 升采样时下限奈奎斯特取输入率的一半，过渡带只由输入率决定，与输出档位无关
        assertEquals(206, ResamplerFilter.tapCount(44_100, 96_000))
        assertEquals(206, ResamplerFilter.tapCount(44_100, 192_000))
        assertEquals(114, ResamplerFilter.tapCount(48_000, 96_000))
    }

    // 多相插值合成 44.1k→96k：单音原样通过，镜像由各相位合成分量抵消
    @Test
    fun `升采样多相插值通带不衰减且镜像压到负一百 d b`() {
        val output = resampleTone(inputRate = 44_100, outputRate = 96_000, toneHz = 5_000.0, outputFrames = 9_600)

        val tone = amplitude(output, 500)
        val image = amplitude(output, 3_910)
        assertEquals(0.9, tone, 1e-3)
        assertTrue("镜像应压到 -100 dB 以下，实际比值 ${image / tone}", image / tone < 1e-5)
    }

    // 44.1k→48k 的 20.5 kHz 单音镜像落在输出带内 23.6 kHz；
    // 窗若错按抽头序号取值，这里只剩 -71 dB，按输出点距离取窗后应低于 -150 dB
    @Test
    fun `升采样近奈奎斯特镜像压到负一百 d b 以下`() {
        val output = resampleTone(inputRate = 44_100, outputRate = 48_000, toneHz = 20_500.0, outputFrames = 4_800)

        val image = amplitude(output, 2_360)
        assertTrue("23.6 kHz 镜像幅度应低于 1e-5，实际 $image", image < 1e-5)
    }

    /** 用滤波器设计的多相表合成 0.9 幅度单音，返回 [outputFrames] 帧 */
    private fun resampleTone(inputRate: Int, outputRate: Int, toneHz: Double, outputFrames: Int): DoubleArray {
        val divisor = gcd(inputRate, outputRate)
        val phases = outputRate / divisor
        val sourceStep = inputRate / divisor
        val taps = ResamplerFilter.tapCount(inputRate, outputRate)
        val table = ResamplerFilter.coefficients(phases, taps, ResamplerFilter.cutoff(inputRate, outputRate))
        val half = taps / 2

        val pad = 2 * half + 400
        val sourceFrames = (outputFrames.toLong() * inputRate / outputRate).toInt()
        // 单音铺满整段输入：窗口两侧都要覆盖滤波器支撑，否则起止瞬态会盖过镜像读数
        val input = DoubleArray(pad + sourceFrames + 2 * half + 400) { index ->
            0.9 * sin(2.0 * PI * toneHz * (index - pad) / inputRate)
        }
        val output = DoubleArray(outputFrames)
        for (frame in 0 until outputFrames) {
            val accumulator = pad.toLong() * phases + frame.toLong() * sourceStep
            val index = (accumulator / phases).toInt()
            val phase = (accumulator % phases).toInt()
            var sum = 0.0
            for (tap in 0 until taps) sum += table[phase * taps + tap] * input[index - half + 1 + tap]
            output[frame] = sum
        }
        return output
    }

    /** 整数周期单音的 DFT 幅值（矩形窗无泄漏） */
    private fun amplitude(samples: DoubleArray, cycles: Int): Double {
        var real = 0.0
        var imaginary = 0.0
        for (index in samples.indices) {
            val angle = 2.0 * PI * cycles * index / samples.size
            real += samples[index] * cos(angle)
            imaginary -= samples[index] * sin(angle)
        }
        return 2.0 * sqrt(real * real + imaginary * imaginary) / samples.size
    }

    private fun gcd(a: Int, b: Int): Int {
        var x = a
        var y = b
        while (y != 0) {
            val remainder = x % y
            x = y
            y = remainder
        }
        return x
    }

    // 极端取样比按上限截断，过渡带略宽是唯一让步
    @Test
    fun `极端取样比的抽头数被上限截断`() {
        assertEquals(768, ResamplerFilter.tapCount(352_800, 44_100))
    }

    @Test
    fun `每个相位归一化到直流增益一`() {
        val taps = ResamplerFilter.tapCount(44_100, 48_000)
        val table = ResamplerFilter.coefficients(160, taps, ResamplerFilter.cutoff(44_100, 48_000))

        for (phase in 0 until 160) {
            var sum = 0.0
            for (tap in 0 until taps) sum += table[phase * taps + tap]
            assertEquals("相位 $phase", 1.0, sum, 1e-12)
        }
    }

    // 通带内单音应原样通过，下限奈奎斯特以上应压到阻带；幅频响应按系数行直接求
    @Test
    fun `幅频响应通带为一阻带低于百四十 d b`() {
        val inputRate = 96_000
        val taps = ResamplerFilter.tapCount(inputRate, 48_000)
        val table = ResamplerFilter.coefficients(
            1,
            taps,
            ResamplerFilter.cutoff(inputRate, 48_000),
        )

        assertEquals(1.0, magnitude(table, taps, 1_000.0 / inputRate), 1e-5)
        assertTrue(magnitude(table, taps, 30_000.0 / inputRate) < 1e-5)
    }

    /** 用一行系数求某个频率上的幅频响应：|Σ h[k]·e^(j2πfk)| */
    private fun magnitude(table: DoubleArray, taps: Int, frequency: Double): Double {
        var real = 0.0
        var imaginary = 0.0
        for (tap in 0 until taps) {
            val angle = 2.0 * PI * frequency * tap
            real += table[tap] * cos(angle)
            imaginary += table[tap] * sin(angle)
        }
        return abs(real * real + imaginary * imaginary).let { kotlin.math.sqrt(it) }
    }
}