package com.yichao.evilgodxu.data.music.analysis

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 原生核与纯 Kotlin 参考实现的等价性 */
@RunWith(AndroidJUnit4::class)
class NativeSpectrumTest {

    @Test
    fun `原生分带功率与参考实现一致`() {
        val window = Fft.hannWindow(FFT_SIZE)
        val worker = SpectrogramDecoder.AnalysisWorker()
        try {
            listOf("滑音", "脉冲", "噪声").forEachIndexed { index, name ->
                val samples = samplesOf(index)
                val native = worker.analyse(samples)
                val reference = referenceRows(window, samples)
                val peak = reference.max().coerceAtLeast(1e-20f)
                val worst = native.indices.maxOf { abs(native[it] - reference[it]) / peak }
                // 浮点求和次序不同，允许每点相对满量程千分之一
                assertTrue("$name 最大相对偏差 $worst", worst < 1e-3f)
            }
        } finally {
            worker.close()
        }
    }

    private fun samplesOf(kind: Int): FloatArray = FloatArray(FFT_SIZE) { i ->
        val t = i.toFloat() / SAMPLE_RATE
        when (kind) {
            0 -> 0.4f * sin(2.0 * PI * (200 + 120 * sin(2.0 * PI * 3 * t)) * t).toFloat()
            1 -> if (i < 8) 0.9f - i * 0.1f else 0f
            else -> 0.2f * (((i * 2654435761L) ushr 24 and 0xFF) / 255f - 0.5f) * 2f
        }
    }

    /** 与改造前同一套算式：加窗、基 2 复数 FFT、行内平均功率 */
    private fun referenceRows(window: FloatArray, samples: FloatArray): FloatArray {
        val re = FloatArray(FFT_SIZE) { samples[it] * window[it] }
        val im = FloatArray(FFT_SIZE)
        Fft.transform(re, im)
        val rows = FloatArray(OUT_ROWS)
        var bin = 0
        for (row in 0 until OUT_ROWS) {
            val end = ((row + 1) * HALF_SPECTRUM + OUT_ROWS - 1) / OUT_ROWS
            var acc = 0f
            var count = 0
            while (bin < end && bin < HALF_SPECTRUM) {
                acc += re[bin] * re[bin] + im[bin] * im[bin]
                bin++
                count++
            }
            rows[row] = if (count > 0) acc / count else 0f
        }
        return rows
    }

    private companion object {
        const val FFT_SIZE = 2048
        const val HALF_SPECTRUM = FFT_SIZE / 2 + 1
        const val OUT_ROWS = 512
        const val SAMPLE_RATE = 44_100
    }
}
