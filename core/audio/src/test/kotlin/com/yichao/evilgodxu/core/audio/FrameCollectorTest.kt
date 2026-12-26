package com.yichao.evilgodxu.core.audio

import com.yichao.evilgodxu.core.audio.analysis.SPECTROGRAM_DYNAMIC_RANGE_DB
import com.yichao.evilgodxu.core.audio.analysis.SpectrogramDecoder
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FrameCollector 的时间轴：列数触顶归并后，列与时间必须保持等距。
 *
 * 用「前半高能量、后半低能量」的阶跃信号：等距时强度跃变落在 50% 列处，
 * 若仍按旧办法在触顶时把全图两两合并，跃变会被挤到前 25% 附近。
 */
class FrameCollectorTest {

    @Test
    fun `列数未达上限时每窗一列`() = runBlocking {
        val collector = collector()
        val windows = 1000
        repeat(windows) { collector.store(frame(HIGH)) }
        val matrix = collector.build(SAMPLE_RATE, 2)!!
        assertEquals("未触顶时列数应等于窗数", windows, matrix.columns)
    }

    @Test
    fun `列数触顶后时间轴仍等距`() = runBlocking {
        val collector = collector()
        val windows = 4096
        repeat(windows) { index ->
            collector.store(frame(if (index < windows / 2) HIGH else LOW))
        }
        val matrix = collector.build(SAMPLE_RATE, 2)!!
        // 4096 窗：前半程 1 窗/列攒到 2048 列后归并为 2 窗/列，
        // 后半程再攒到 2048 列又归并一次，最终 4 窗/列共 1024 列
        assertEquals(1024, matrix.columns)

        // 归一化后 HIGH 是满量程、LOW 低约 3 dB；跃变前的最后一列应落在中段
        var lastHigh = -1
        for (column in 0 until matrix.columns) {
            if (matrix.intensityAt(column, 0) > HIGH_THRESHOLD) lastHigh = column
        }
        val ratio = (lastHigh + 1).toDouble() / matrix.columns
        assertTrue(
            "能量跃变落在 ${"%.1f".format(ratio * 100)}% 处，时间轴不再等距（lastHigh=$lastHigh）",
            ratio > 0.45 && ratio < 0.55,
        )
    }

    private fun frame(level: Float) = FloatArray(ROWS) { level }

    // JVM 单测没有 so，用与 native 等价的纯 Kotlin 累积与归一化
    private fun collector() = SpectrogramDecoder.FrameCollector(
        normalise = { power, powerOffset, columns, peak, out, outOffset ->
            var src = powerOffset
            var dst = outOffset
            repeat(columns * ROWS) {
                val ratio = (power[src++] / peak).coerceAtLeast(MIN_RATIO)
                val decibel = 10f * log10(ratio)
                val scaled = (decibel + SPECTROGRAM_DYNAMIC_RANGE_DB) / SPECTROGRAM_DYNAMIC_RANGE_DB
                out[dst++] = (scaled * 255f).roundToInt().coerceIn(0, 255).toByte()
            }
        },
        accumulate = { pending, frame, scale ->
            for (row in pending.indices) {
                pending[row] += (frame[row] - pending[row]) * scale
            }
        },
    )

    private companion object {
        const val SAMPLE_RATE = 48_000
        // 与 SpectrogramDecoder.FREQ_ROWS 一致
        const val ROWS = 512
        const val HIGH = 0.5f
        const val LOW = 0.25f
        // 满量程强度 1.0，低 3 dB 约 0.976
        const val HIGH_THRESHOLD = 0.99f
        const val MIN_RATIO = 1e-9f
    }
}