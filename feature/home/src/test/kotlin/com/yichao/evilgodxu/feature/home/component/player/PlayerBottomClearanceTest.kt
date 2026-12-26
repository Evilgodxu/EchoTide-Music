package com.yichao.evilgodxu.feature.home.component.player

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerBottomClearanceTest {

    @Test
    fun `三键导航模式识别为虚拟按键开启`() {
        assertTrue(isVirtualNavigationBarEnabled(0, 47.27.dp))
        assertTrue(isVirtualNavigationBarEnabled(0, 0.dp))
    }

    @Test
    fun `全面屏手势模式识别为未开启虚拟按键`() {
        assertFalse(isVirtualNavigationBarEnabled(2, 20.dp))
        assertFalse(isVirtualNavigationBarEnabled(2, 48.dp))
    }

    @Test
    fun `读不到导航模式设置时按忽略可见性的高度兜底区分`() {
        assertTrue(isVirtualNavigationBarEnabled(null, 48.dp))
        assertFalse(isVirtualNavigationBarEnabled(null, 20.dp))
    }

    @Test
    fun `虚拟按键开启时竖屏固定预留48dp`() {
        assertEquals(48.dp, playerBottomClearance(true, 0.dp))
        assertEquals(48.dp, playerBottomClearance(true, 47.dp))
    }

    @Test
    fun `全面屏手势时竖屏保持原有留白逻辑`() {
        assertEquals(24.dp, playerBottomClearance(false, 0.dp))
        assertEquals(24.dp, playerBottomClearance(false, 16.dp))
        assertEquals(30.dp, playerBottomClearance(false, 30.dp))
    }

    @Test
    fun `横屏只在虚拟按键开启时预留底部空间`() {
        assertEquals(48.dp, playerLandscapeBottomClearance(true))
        assertEquals(0.dp, playerLandscapeBottomClearance(false))
    }
}
