package com.yichao.evilgodxu.core.data.playback.state

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 无损升级换源分支：未切歌换当前项按实时进度续播；切歌及途中切歌只替换非当前预加载项 */
class SwapUpgradedTrackSourceTest {

    @Test
    fun `当前仍是目标曲时按实时进度换当前项且不调用预加载替换`() = runTest {
        var positionReads = 0
        var swapArgs: Pair<Int, Long>? = null
        var queuedCalls = 0

        val result = swapUpgradedTrackSource(
            playlistIndex = 3,
            trackId = 10L,
            currentTrackId = 10L,
            currentPositionMs = {
                positionReads++
                42_500L
            },
            swapCurrent = { index, positionMs ->
                swapArgs = index to positionMs
                true
            },
            replaceQueued = {
                queuedCalls++
                true
            },
        )

        assertTrue(result)
        assertEquals(1, positionReads)
        assertEquals(3 to 42_500L, swapArgs)
        assertEquals(0, queuedCalls)
    }

    @Test
    fun `已切到其他曲目时不读当前进度也不换当前项只替换预加载队列`() = runTest {
        var positionRead = false
        var swapCalled = false
        var queuedCalls = 0

        val result = swapUpgradedTrackSource(
            playlistIndex = 3,
            trackId = 10L,
            currentTrackId = 20L,
            currentPositionMs = {
                positionRead = true
                99_000L
            },
            swapCurrent = { _, _ ->
                swapCalled = true
                true
            },
            replaceQueued = {
                queuedCalls++
                true
            },
        )

        assertTrue(result)
        assertFalse(positionRead)
        assertFalse(swapCalled)
        assertEquals(1, queuedCalls)
    }

    @Test
    fun `判定当前曲后换源途中切歌返回失败时降级替换非当前预加载项`() = runTest {
        var queuedCalls = 0
        var positionReads = 0

        val result = swapUpgradedTrackSource(
            playlistIndex = 3,
            trackId = 10L,
            currentTrackId = 10L,
            currentPositionMs = {
                positionReads++
                30_000L
            },
            // swapCurrentSourceToUri 内部守卫发现已切走返回 false
            swapCurrent = { _, _ -> false },
            replaceQueued = {
                queuedCalls++
                true
            },
        )

        assertTrue(result)
        assertEquals(1, positionReads)
        assertEquals(1, queuedCalls)
    }

    @Test
    fun `目标曲已不在列表或引擎无当前项时走预加载队列替换并透传其结果`() = runTest {
        for (currentTrackId in listOf(null, 20L)) {
            var swapCalled = false
            var queuedCalls = 0
            val result = swapUpgradedTrackSource(
                playlistIndex = -1,
                trackId = 10L,
                currentTrackId = currentTrackId,
                currentPositionMs = { 0L },
                swapCurrent = { _, _ ->
                    swapCalled = true
                    true
                },
                replaceQueued = {
                    queuedCalls++
                    false
                },
            )
            assertFalse(result)
            assertFalse(swapCalled)
            assertEquals(1, queuedCalls)
        }
    }
}
