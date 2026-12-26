package com.yichao.evilgodxu.feature.home

import com.yichao.evilgodxu.feature.home.component.player.LYRIC_ROW_SCALE_MAX
import com.yichao.evilgodxu.feature.home.component.player.lyricWrapWidthPx
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 歌词折行宽度：按当前行放大上限预留，保证放大后不越出内容区 */
class LyricWrapWidthTest {

    @Test
    fun `未测量宽度时不限制折行`() {
        assertEquals(0, lyricWrapWidthPx(0))
        assertEquals(0, lyricWrapWidthPx(-12))
    }

    @Test
    fun `折行宽度按当前行放大上限预留`() {
        val contentWidth = 1008
        val wrapWidth = lyricWrapWidthPx(contentWidth)
        assertTrue(wrapWidth * LYRIC_ROW_SCALE_MAX <= contentWidth)
        assertTrue((wrapWidth + 1) * LYRIC_ROW_SCALE_MAX > contentWidth)
    }

    @Test
    fun `放大上限取基准与幅度之和`() {
        assertEquals(1.14f, LYRIC_ROW_SCALE_MAX, 0.0001f)
    }
}