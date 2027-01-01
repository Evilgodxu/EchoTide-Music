package com.yichao.evilgodxu.feature.home.component.player

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerBottomClearanceTest {

    @Test
    fun `可见导航栏按实际底部高度避让`() {
        assertEquals(48.dp, playerBottomClearance(48.dp))
        assertEquals(56.dp, playerBottomClearance(56.dp))
        assertEquals(47.dp, playerBottomClearance(47.dp))
    }

    @Test
    fun `导航栏隐藏或手势细条时保留最小留白`() {
        assertEquals(24.dp, playerBottomClearance(0.dp))
        assertEquals(24.dp, playerBottomClearance(16.dp))
        assertEquals(30.dp, playerBottomClearance(30.dp))
    }

    @Test
    fun `横屏按可见导航栏底部高度预留`() {
        assertEquals(48.dp, playerLandscapeBottomClearance(48.dp))
        assertEquals(16.dp, playerLandscapeBottomClearance(16.dp))
        assertEquals(0.dp, playerLandscapeBottomClearance(0.dp))
    }
}
