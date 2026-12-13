package com.yichao.evilgodxu.data.music.analysis

import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 查表对数与原逐点 log10 的等价性 */
class DecibelTableTest {

    @Test
    fun `查表对数在可用区间内贴近库函数`() {
        var ratio = 1e-9f
        var worst = 0f
        while (ratio < 1f) {
            val difference = abs(DecibelTable.fastLog10(ratio) - DecibelTable.exactLog10(ratio))
            if (difference > worst) worst = difference
            ratio *= 1.01f
        }
        // 插值误差远小于一档强度（0.47dB）
        assertTrue("最大偏差 $worst", worst < 1e-4f)
    }

    @Test
    fun `强度档与直接按分贝换算一致`() {
        listOf(0f, 1e-12f, 1e-9f, 1e-6f, 1e-3f, 0.1f, 0.5f, 0.999f, 1f).forEach { ratio ->
            val safe = ratio.coerceAtLeast(1e-9f)
            val exact = (
                (10f * DecibelTable.exactLog10(safe) + SPECTROGRAM_DYNAMIC_RANGE_DB) /
                    SPECTROGRAM_DYNAMIC_RANGE_DB * 255f
                ).roundToInt().coerceIn(0, 255)
            // 恰落在半档边界时近似值会偏一档，肉眼即一个色阶
            assertEquals("ratio=$ratio", exact.toFloat(), DecibelTable.level(ratio).toFloat(), 1f)
        }
        // 两端档位固定：满刻度与 -90dB 下限
        assertEquals(255, DecibelTable.level(1f))
        assertEquals(DecibelTable.level(1e-9f), DecibelTable.level(0f))
    }
}
