package com.yichao.evilgodxu.screens.home.component.audioinfo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 播放面板顶部继续下拉收起的累计判定 */
class AudioInfoSheetTest {

    @Test
    fun `横屏播放面板占满全屏高度`() {
        assertEquals(1f, audioInfoSheetHeightFraction(isLandscape = true))
    }

    @Test
    fun `竖屏播放面板保持半屏高度`() {
        assertEquals(0.5f, audioInfoSheetHeightFraction(isLandscape = false))
    }

    @Test
    fun `到顶后继续下拉越过阈值触发收起`() {
        val dismiss = SheetPullDismiss(thresholdPx = 100f)
        assertFalse(dismiss.onDrag(60f, atTop = true))
        assertTrue(dismiss.onDrag(50f, atTop = true))
    }

    @Test
    fun `累计正好等于阈值不触发`() {
        val dismiss = SheetPullDismiss(thresholdPx = 100f)
        assertFalse(dismiss.onDrag(50f, atTop = true))
        assertFalse(dismiss.onDrag(50f, atTop = true))
        assertTrue(dismiss.onDrag(1f, atTop = true))
    }

    @Test
    fun `未到顶部不累计下拉`() {
        val dismiss = SheetPullDismiss(thresholdPx = 100f)
        assertFalse(dismiss.onDrag(80f, atTop = false))
        assertFalse(dismiss.onDrag(80f, atTop = true))
    }

    @Test
    fun `回拖向上清零已累计距离`() {
        val dismiss = SheetPullDismiss(thresholdPx = 100f)
        assertFalse(dismiss.onDrag(80f, atTop = true))
        assertFalse(dismiss.onDrag(-10f, atTop = true))
        assertFalse(dismiss.onDrag(50f, atTop = true))
        assertTrue(dismiss.onDrag(60f, atTop = true))
    }

    @Test
    fun `触发收起后同一手势不再重复触发`() {
        val dismiss = SheetPullDismiss(thresholdPx = 100f)
        assertTrue(dismiss.onDrag(120f, atTop = true))
        assertFalse(dismiss.onDrag(120f, atTop = true))
    }

    @Test
    fun `面板重新打开复位后可再次下拉收起`() {
        val dismiss = SheetPullDismiss(thresholdPx = 100f)
        assertTrue(dismiss.onDrag(120f, atTop = true))
        dismiss.reset()
        assertTrue(dismiss.onDrag(120f, atTop = true))
    }
}
