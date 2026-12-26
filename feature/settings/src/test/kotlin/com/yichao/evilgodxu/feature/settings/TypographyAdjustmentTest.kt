package com.yichao.evilgodxu.feature.settings

import com.yichao.evilgodxu.core.data.settings.LyricLayoutDefaults
import com.yichao.evilgodxu.feature.settings.level.typography.adjustLyricFontSize
import com.yichao.evilgodxu.feature.settings.level.typography.adjustLyricLineSpacing
import com.yichao.evilgodxu.feature.settings.level.typography.adjustLyricLines
import com.yichao.evilgodxu.feature.settings.level.typography.adjustLyricThreeD
import com.yichao.evilgodxu.feature.settings.level.typography.stepHalfLines
import org.junit.Assert.assertEquals
import org.junit.Test

/** 歌词排版步进与边界 */
class TypographyAdjustmentTest {

    @Test
    fun `字号按步长增减并夹在上下限内`() {
        assertEquals(19, adjustLyricFontSize(18, 1))
        assertEquals(
            LyricLayoutDefaults.FONT_SIZE_MAX_SP,
            adjustLyricFontSize(LyricLayoutDefaults.FONT_SIZE_MAX_SP, 3),
        )
        assertEquals(
            LyricLayoutDefaults.FONT_SIZE_MIN_SP,
            adjustLyricFontSize(LyricLayoutDefaults.FONT_SIZE_MIN_SP, -3),
        )
    }

    @Test
    fun `可见行数只在预设档位间移动`() {
        val presets = LyricLayoutDefaults.HOME_PORTRAIT_LINE_PRESETS

        assertEquals(9, adjustLyricLines(presets, 7, 1))
        assertEquals(5, adjustLyricLines(presets, 7, -1))
        assertEquals(11, adjustLyricLines(presets, 11, 1))
        assertEquals(3, adjustLyricLines(presets, 3, -1))
    }

    @Test
    fun `非预设行数保持不变`() {
        assertEquals(8, adjustLyricLines(LyricLayoutDefaults.HOME_PORTRAIT_LINE_PRESETS, 8, 1))
    }

    @Test
    fun `行距按步长增减并夹在上下限内`() {
        assertEquals(13, adjustLyricLineSpacing(10, 3))
        assertEquals(
            LyricLayoutDefaults.LINE_SPACING_MAX_DP,
            adjustLyricLineSpacing(LyricLayoutDefaults.LINE_SPACING_MAX_DP, 2),
        )
        assertEquals(
            LyricLayoutDefaults.LINE_SPACING_MIN_DP,
            adjustLyricLineSpacing(LyricLayoutDefaults.LINE_SPACING_MIN_DP, -2),
        )
    }

    @Test
    fun `3D 强度按档位步进并夹在上下限内`() {
        assertEquals(1.25f, adjustLyricThreeD(1f, 1), 0.0001f)
        assertEquals(LyricLayoutDefaults.THREE_D_MAX, adjustLyricThreeD(2f, 3), 0.0001f)
        assertEquals(LyricLayoutDefaults.THREE_D_MIN, adjustLyricThreeD(0f, -1), 0.0001f)
        assertEquals(1.5f, adjustLyricThreeD(1.4f, 0), 0.0001f)
    }

    @Test
    fun `渐隐行数按半行步进并夹在区间内`() {
        assertEquals(
            2.0f,
            stepHalfLines(
                1.5f, 1,
                LyricLayoutDefaults.FADE_LINES_MIN, LyricLayoutDefaults.FADE_LINES_MAX,
            ),
            0.0001f,
        )
        assertEquals(
            LyricLayoutDefaults.FADE_LINES_MAX,
            stepHalfLines(
                LyricLayoutDefaults.FADE_LINES_MAX, 2,
                LyricLayoutDefaults.FADE_LINES_MIN, LyricLayoutDefaults.FADE_LINES_MAX,
            ),
            0.0001f,
        )
        assertEquals(
            LyricLayoutDefaults.FADE_LINES_MIN,
            stepHalfLines(
                LyricLayoutDefaults.FADE_LINES_MIN, -2,
                LyricLayoutDefaults.FADE_LINES_MIN, LyricLayoutDefaults.FADE_LINES_MAX,
            ),
            0.0001f,
        )
    }
}