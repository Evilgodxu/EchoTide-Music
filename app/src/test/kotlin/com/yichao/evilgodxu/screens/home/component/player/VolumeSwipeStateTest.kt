package com.yichao.evilgodxu.screens.home.component.player

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 左侧音量浮层：数字态、端点隐藏与两段收起时序 */
@OptIn(ExperimentalCoroutinesApi::class)
class VolumeSwipeStateTest {

    private class FakeScaleIo(initial: VolumeScale) : VolumeScaleIo {
        private var scale = initial
        val writes = mutableListOf<Int>()

        override fun read(): VolumeScale = scale

        override fun write(step: Int) {
            writes += step
            scale = scale.withLevel(step)
        }
    }

    @Test
    fun `开始调节进入数字态并带上下限文本`() = runTest {
        val state = VolumeSwipeState(FakeScaleIo(LevelScale(10, 0, 15)), this, 150f)
        assertTrue(state.hud is VolumeHudState.Hidden)

        state.begin()

        val overlay = (state.hud as VolumeHudState.Adjusting).overlay
        assertEquals(10, overlay.level)
        assertEquals("10", overlay.label)
        assertEquals("0", overlay.minLabel)
        assertEquals("15", overlay.maxLabel)
        assertFalse(overlay.atEdge)
    }

    @Test
    fun `拖动写回档位且保持数字态`() = runTest {
        val io = FakeScaleIo(LevelScale(10, 0, 15))
        val state = VolumeSwipeState(io, this, 150f)
        state.begin()

        state.drag(-50f)

        assertEquals(listOf(5), io.writes)
        val overlay = (state.hud as VolumeHudState.Adjusting).overlay
        assertEquals(5, overlay.level)
        assertEquals("5", overlay.label)
    }

    @Test
    fun `到达最高与最低可调档位时标记为端点`() = runTest {
        val state = VolumeSwipeState(FakeScaleIo(LevelScale(10, 0, 15)), this, 150f)
        state.begin()
        val start = (state.hud as VolumeHudState.Adjusting).overlay
        assertFalse(start.atEdge)

        state.drag(10_000f)
        assertTrue((state.hud as VolumeHudState.Adjusting).overlay.atEdge)

        state.begin()
        state.drag(-10_000f)
        val bottom = (state.hud as VolumeHudState.Adjusting).overlay
        assertEquals(1, bottom.level)
        assertTrue(bottom.atEdge)
    }

    @Test
    fun `松手先回到图标再整卡退场`() = runTest {
        val state = VolumeSwipeState(FakeScaleIo(LevelScale(10, 0, 15)), this, 150f)
        state.begin()

        state.end()
        assertTrue(state.hud is VolumeHudState.Returning)

        advanceTimeBy(VOLUME_HUD_MORPH_MS - 1)
        runCurrent()
        assertTrue(state.hud is VolumeHudState.Returning)

        advanceTimeBy(1)
        runCurrent()
        assertTrue(state.hud is VolumeHudState.Exiting)

        advanceTimeBy(VOLUME_HUD_EXIT_MS - 1)
        runCurrent()
        assertTrue(state.hud is VolumeHudState.Exiting)

        advanceTimeBy(1)
        runCurrent()
        assertTrue(state.hud is VolumeHudState.Hidden)
    }

    @Test
    fun `退场途中重新调节取消收起`() = runTest {
        val state = VolumeSwipeState(FakeScaleIo(LevelScale(10, 0, 15)), this, 150f)
        state.begin()
        state.end()
        advanceTimeBy(VOLUME_HUD_MORPH_MS)
        runCurrent()
        assertTrue(state.hud is VolumeHudState.Exiting)

        state.begin()
        assertTrue(state.hud is VolumeHudState.Adjusting)

        advanceTimeBy(VOLUME_HUD_EXIT_MS + 100)
        runCurrent()
        assertTrue(state.hud is VolumeHudState.Adjusting)
    }

    @Test
    fun `未开始调节时松手不启动收起`() = runTest {
        val state = VolumeSwipeState(FakeScaleIo(LevelScale(10, 0, 15)), this, 150f)
        state.end()
        assertTrue(state.hud is VolumeHudState.Hidden)
        advanceTimeBy(VOLUME_HUD_MORPH_MS + VOLUME_HUD_EXIT_MS)
        runCurrent()
        assertTrue(state.hud is VolumeHudState.Hidden)
    }
}
