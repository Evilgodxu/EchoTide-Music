package com.yichao.evilgodxu.core.data

import com.yichao.evilgodxu.core.data.settings.LyricLayoutDefaults
import com.yichao.evilgodxu.core.data.settings.nearestOddPreset
import com.yichao.evilgodxu.core.data.settings.snapHalfLines
import com.yichao.evilgodxu.core.data.settings.snapLineSpacing
import org.junit.Assert.assertEquals
import org.junit.Test

/** 歌词布局落盘前的取整夹区间，读写共用同一口径 */
class LyricLayoutPrefsTest {

    @Test
    fun `可见行数取最接近的预设档`() {
        val presets = LyricLayoutDefaults.HOME_PORTRAIT_LINE_PRESETS

        assertEquals(5, nearestOddPreset(6, presets))
        assertEquals(9, nearestOddPreset(10, presets))
        assertEquals(3, nearestOddPreset(1, presets))
        assertEquals(11, nearestOddPreset(20, presets))
    }

    @Test
    fun `渐隐行数按半行取整并夹区间`() {
        assertEquals(1.0f, snapHalfLines(0.76f, 0.5f, 3f), 0.0001f)
        assertEquals(0.5f, snapHalfLines(0.3f, 0.5f, 3f), 0.0001f)
        assertEquals(3f, snapHalfLines(9f, 0.5f, 3f), 0.0001f)
        assertEquals(0f, snapHalfLines(-1f, 0f, 2f), 0.0001f)
        assertEquals(2f, snapHalfLines(5f, 0f, 2f), 0.0001f)
    }

    @Test
    fun `行距夹区间且保持整数步长`() {
        assertEquals(7, snapLineSpacing(7))
        assertEquals(LyricLayoutDefaults.LINE_SPACING_MAX_DP, snapLineSpacing(99))
        assertEquals(LyricLayoutDefaults.LINE_SPACING_MIN_DP, snapLineSpacing(-5))
    }
}