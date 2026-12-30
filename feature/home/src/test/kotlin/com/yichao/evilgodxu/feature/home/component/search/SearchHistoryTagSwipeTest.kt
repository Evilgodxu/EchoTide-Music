package com.yichao.evilgodxu.feature.home.component.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 搜索历史标签上滑清理：抬起量、待清理阈值与下滑取消 */
class SearchHistoryTagSwipeTest {

    private fun swipe() = SearchHistoryTagSwipe(clearDistancePx = 20f, maxLiftPx = 28f)

    @Test
    fun `上拖不足阈值松手不清理并回到原位`() {
        val state = swipe()
        state.dragBy(-10f)

        assertEquals(10f, state.liftedPx, 0f)
        assertFalse(state.armed)
        assertFalse(state.release())
    }

    @Test
    fun `上拖达到阈值进入待清理且松手清理`() {
        val state = swipe()
        state.dragBy(-20f)

        assertEquals(20f, state.liftedPx, 0f)
        assertTrue(state.armed)
        assertEquals(1f, state.progress, 0f)
        assertTrue(state.release())
        assertFalse(state.armed)
    }

    @Test
    fun `越过阈值后未松手下滑回到阈值以下取消清理`() {
        val state = swipe()
        state.dragBy(-26f)
        assertTrue(state.armed)

        state.dragBy(12f)

        assertEquals(14f, state.liftedPx, 0f)
        assertFalse(state.armed)
        assertFalse(state.release())
    }

    @Test
    fun `上拖不超过最大抬起量`() {
        val state = swipe()
        state.dragBy(-100f)

        assertEquals(28f, state.liftedPx, 0f)
        assertEquals(1f, state.progress, 0f)
        assertTrue(state.armed)
    }

    @Test
    fun `向下拖动不产生抬起`() {
        val state = swipe()
        state.dragBy(10f)

        assertEquals(0f, state.liftedPx, 0f)
        assertEquals(0f, state.progress, 0f)
        assertFalse(state.armed)
        assertFalse(state.release())
    }

    @Test
    fun `回落过程低过阈值时清除待清理态`() {
        val state = swipe()
        state.dragBy(-25f)
        state.cancel()

        assertFalse(state.armed)
        state.settleTo(10f)
        assertEquals(10f, state.liftedPx, 0f)
        assertFalse(state.release())
    }
}
