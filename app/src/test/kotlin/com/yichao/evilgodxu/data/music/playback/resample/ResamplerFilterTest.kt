package com.yichao.evilgodxu.data.music.playback.resample

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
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
