package com.yichao.evilgodxu

import com.yichao.evilgodxu.core.ui.theme.SystemBarHideMode
import com.yichao.evilgodxu.core.ui.theme.SystemBarTarget
import com.yichao.evilgodxu.core.ui.theme.requestedSystemBarHideMode
import com.yichao.evilgodxu.core.ui.theme.systemBarTargetFor
import org.junit.Assert.assertEquals
import org.junit.Test

class SystemBarPolicyTest {

    @Test
    fun `横屏时无论页面声明如何都隐藏全部系统栏`() {
        SystemBarHideMode.entries.forEach { mode ->
            assertEquals(SystemBarTarget.HIDE_ALL, systemBarTargetFor(isLandscape = true, hideMode = mode))
        }
    }

    @Test
    fun `首页竖屏隐藏全部系统栏`() {
        val mode = requestedSystemBarHideMode(isHomeOnTop = true, isPortrait = true)
        assertEquals(SystemBarHideMode.ALL, mode)
        assertEquals(SystemBarTarget.HIDE_ALL, systemBarTargetFor(isLandscape = false, hideMode = mode))
    }

    @Test
    fun `覆盖页竖屏只隐藏状态栏且保留底部导航栏`() {
        val mode = requestedSystemBarHideMode(isHomeOnTop = false, isPortrait = true)
        assertEquals(SystemBarHideMode.STATUS_BAR, mode)
        assertEquals(SystemBarTarget.HIDE_STATUS_BAR, systemBarTargetFor(isLandscape = false, hideMode = mode))
    }

    @Test
    fun `无页面隐藏声明且非横屏时系统栏保持可见`() {
        assertEquals(SystemBarTarget.VISIBLE, systemBarTargetFor(isLandscape = false, hideMode = SystemBarHideMode.NONE))
        assertEquals(SystemBarHideMode.NONE, requestedSystemBarHideMode(isHomeOnTop = false, isPortrait = false))
    }
}