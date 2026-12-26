package com.yichao.evilgodxu.feature.home

import com.yichao.evilgodxu.feature.home.component.audioinfo.VOLUME_BUBBLE_LINGER_MS
import com.yichao.evilgodxu.feature.home.component.audioinfo.VolumeBubbleState
import com.yichao.evilgodxu.feature.home.component.player.DecibelScale
import com.yichao.evilgodxu.feature.home.component.player.LevelScale
import com.yichao.evilgodxu.feature.home.component.player.formatVolumeDb
import com.yichao.evilgodxu.feature.home.component.player.volumeStepAt
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 音量滑条刻度换算、分贝文本与数值气泡停留 */
@OptIn(ExperimentalCoroutinesApi::class)
class AudioInfoVolumeTest {

    @Test
    fun `分贝刻度取整并省略整数小数位`() {
        assertEquals("0 dB", formatVolumeDb(0))
        assertEquals("-30 dB", formatVolumeDb(-30 * 256))
        assertEquals("-30.5 dB", formatVolumeDb(-30 * 256 - 128))
        assertEquals("-80 dB", formatVolumeDb(-80 * 256))
        assertEquals("-0.4 dB", formatVolumeDb(-102))
    }

    @Test
    fun `比例换算为最近档位并钳制在区间内`() {
        assertEquals(0, volumeStepAt(0f, 0, 15))
        assertEquals(15, volumeStepAt(1f, 0, 15))
        assertEquals(8, volumeStepAt(0.5f, 0, 15))
        assertEquals(0, volumeStepAt(-0.5f, 0, 15))
        assertEquals(15, volumeStepAt(1.5f, 0, 15))
        assertEquals(4, volumeStepAt(0.5f, 4, 4))
    }

    @Test
    fun `媒体刻度按整数档位展示当前值与上下限`() {
        val scale = LevelScale(level = 10, min = 0, max = 15)
        assertEquals("10", scale.label(scale.level))
        assertEquals("0", scale.label(scale.min))
        assertEquals("15", scale.label(scale.max))
        assertEquals(10f / 15f, scale.fraction, 0.0001f)
        val lowered = scale.withLevel(3)
        assertEquals(3, lowered.level)
        assertEquals("3", lowered.label(3))
    }

    @Test
    fun `独占刻度按基准分贝换算上下限与当前值`() {
        val scale = DecibelScale(
            level = 100,
            min = 0,
            max = 160,
            minUnits = -80 * 256,
            stepUnits = 128,
        )
        assertEquals("-80 dB", scale.label(scale.min))
        assertEquals("-30 dB", scale.label(scale.level))
        assertEquals("0 dB", scale.label(scale.max))
    }

    @Test
    fun `气泡显示后五百毫秒自动隐藏`() = runTest {
        val state = VolumeBubbleState(this)
        state.beginInteraction()
        assertTrue(state.visible)
        state.hideAfterLinger()
        advanceTimeBy(VOLUME_BUBBLE_LINGER_MS - 1)
        runCurrent()
        assertTrue("未到停留时间仍应显示", state.visible)
        advanceTimeBy(1)
        runCurrent()
        assertFalse("到时应自动隐藏", state.visible)
    }

    @Test
    fun `再次交互取消待隐藏计时`() = runTest {
        val state = VolumeBubbleState(this)
        state.beginInteraction()
        state.hideAfterLinger()
        advanceTimeBy(300)
        runCurrent()
        state.beginInteraction()
        advanceTimeBy(1_000)
        runCurrent()
        assertTrue("拖动中不应被旧计时隐藏", state.visible)
    }

    @Test
    fun `重复安排隐藏以最后一次为准`() = runTest {
        val state = VolumeBubbleState(this)
        state.beginInteraction()
        state.hideAfterLinger()
        advanceTimeBy(300)
        runCurrent()
        state.hideAfterLinger()
        advanceTimeBy(300)
        runCurrent()
        assertTrue("后一次计时未到仍应显示", state.visible)
        advanceTimeBy(200)
        runCurrent()
        assertFalse(state.visible)
    }
}