package com.yichao.evilgodxu.feature.home

import com.yichao.evilgodxu.feature.home.component.queue.playlistSheetHeightFraction
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaylistSheetHeightTest {

    @Test
    fun `竖屏未搜索时保持半屏高度`() {
        assertEquals(0.5f, playlistSheetHeightFraction(isLandscape = false, searchExpanded = false))
    }

    @Test
    fun `竖屏搜索输入时扩展全屏`() {
        assertEquals(1f, playlistSheetHeightFraction(isLandscape = false, searchExpanded = true))
    }

    @Test
    fun `横屏无论是否搜索都保持全高`() {
        assertEquals(1f, playlistSheetHeightFraction(isLandscape = true, searchExpanded = false))
        assertEquals(1f, playlistSheetHeightFraction(isLandscape = true, searchExpanded = true))
    }
}