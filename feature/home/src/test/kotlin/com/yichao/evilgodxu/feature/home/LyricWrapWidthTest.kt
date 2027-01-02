package com.yichao.evilgodxu.feature.home

import com.yichao.evilgodxu.feature.home.component.player.LYRIC_ROW_SCALE_MAX
import com.yichao.evilgodxu.feature.home.component.player.lyricWrapWidthPx
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 歌词折行宽度：扣除右侧安全边距后按当前行放大上限预留，保证放大后右侧仍有余量 */
class LyricWrapWidthTest {

    @Test
    fun `未测量宽度时不限制折行`() {
        assertEquals(0, lyricWrapWidthPx(0, 16))
        assertEquals(0, lyricWrapWidthPx(-12, 16))
    }

    @Test
    fun `折行宽度扣除右侧安全边距后按放大上限预留`() {
        val contentWidth = 1008
        val rightSafety = 48
        val wrapWidth = lyricWrapWidthPx(contentWidth, rightSafety)
        assertTrue(wrapWidth * LYRIC_ROW_SCALE_MAX <= contentWidth - rightSafety)
        assertTrue((wrapWidth + 1) * LYRIC_ROW_SCALE_MAX > contentWidth - rightSafety)
        assertTrue(wrapWidth < contentWidth / LYRIC_ROW_SCALE_MAX)
    }

    @Test
    fun `安全边距不小于内容宽度时折行宽度收敛为最小值`() {
        assertEquals(1, lyricWrapWidthPx(40, 40))
        assertEquals(1, lyricWrapWidthPx(20, 48))
    }

    @Test
    fun `放大上限取基准与幅度之和`() {
        assertEquals(1.14f, LYRIC_ROW_SCALE_MAX, 0.0001f)
    }
}
