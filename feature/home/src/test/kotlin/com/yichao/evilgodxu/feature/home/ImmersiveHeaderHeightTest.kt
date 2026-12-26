package com.yichao.evilgodxu.feature.home

import androidx.compose.ui.unit.dp
import com.yichao.evilgodxu.feature.home.component.playlist.immersiveHeaderHeight
import org.junit.Assert.assertEquals
import org.junit.Test

class ImmersiveHeaderHeightTest {

    @Test
    fun `常规竖屏头图与播放页一致取全宽正方形`() {
        assertEquals(393.dp, immersiveHeaderHeight(maxWidth = 393.dp, maxHeight = 873.dp))
        assertEquals(360.dp, immersiveHeaderHeight(maxWidth = 360.dp, maxHeight = 780.dp))
        assertEquals(412.dp, immersiveHeaderHeight(maxWidth = 412.dp, maxHeight = 915.dp))
    }

    @Test
    fun `高度占比恰好一半时仍取全宽正方形`() {
        assertEquals(400.dp, immersiveHeaderHeight(maxWidth = 400.dp, maxHeight = 800.dp))
    }

    @Test
    fun `矮屏或宽窗头高收窄为半屏避免挤压列表`() {
        assertEquals(300.dp, immersiveHeaderHeight(maxWidth = 600.dp, maxHeight = 600.dp))
        assertEquals(180.dp, immersiveHeaderHeight(maxWidth = 800.dp, maxHeight = 360.dp))
    }
}