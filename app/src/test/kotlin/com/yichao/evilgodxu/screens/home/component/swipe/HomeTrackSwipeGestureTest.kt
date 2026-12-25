package com.yichao.evilgodxu.screens.home.component.swipe

import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 纵向切歌手势：相邻曲目判定与起播转发 */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeTrackSwipeGestureTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun gesture(
        playback: FakeTrackSwipePlayback,
        scope: CoroutineScope,
        swipeEnabled: Boolean = true,
        sheetVisible: Boolean = false,
    ) = HomeTrackSwipeGesture(
        playback = playback,
        scope = scope,
        swipeToChangeTrack = mutableStateOf(swipeEnabled),
        sheetVisible = mutableStateOf(sheetVisible),
        nextPreviewText = mutableStateOf("下一首"),
        previousPreviewText = mutableStateOf("上一首"),
        cancelPreviewText = mutableStateOf("取消"),
        cancelDistancePx = 100f,
        previewMinDistancePx = 8f,
    )

    @Test
    fun `滑向下一首时起播下一索引`() = runTest(dispatcher) {
        val playback = FakeTrackSwipePlayback(next = 3, previous = 1)

        gesture(playback, this).switchTrack(next = true)
        advanceUntilIdle()

        assertEquals(listOf(3 to true), playback.played)
    }

    @Test
    fun `滑向上一首时起播上一索引`() = runTest(dispatcher) {
        val playback = FakeTrackSwipePlayback(next = 3, previous = 1)

        gesture(playback, this).switchTrack(next = false)
        advanceUntilIdle()

        assertEquals(listOf(1 to false), playback.played)
    }

    @Test
    fun `没有相邻曲目时不起播`() = runTest(dispatcher) {
        val playback = FakeTrackSwipePlayback(next = -1, previous = -1)

        gesture(playback, this).switchTrack(next = true)
        gesture(playback, this).switchTrack(next = false)
        advanceUntilIdle()

        assertTrue(playback.played.isEmpty())
    }

    @Test
    fun `滑动切歌偏好关闭时不切歌`() = runTest(dispatcher) {
        val playback = FakeTrackSwipePlayback(next = 3, previous = 1)

        gesture(playback, this, swipeEnabled = false).switchTrack(next = true)
        advanceUntilIdle()

        assertTrue(playback.played.isEmpty())
    }

    @Test
    fun `底部面板可见时不切歌`() = runTest(dispatcher) {
        val playback = FakeTrackSwipePlayback(next = 3, previous = 1)

        gesture(playback, this, sheetVisible = true).switchTrack(next = true)
        advanceUntilIdle()

        assertTrue(playback.played.isEmpty())
    }
}

private class FakeTrackSwipePlayback(
    private val next: Int,
    private val previous: Int,
) : TrackSwipePlayback {
    val played = mutableListOf<Pair<Int, Boolean>>()

    override fun nextIndex(): Int = next

    override fun previousIndex(): Int = previous

    override suspend fun play(index: Int, next: Boolean) {
        played += index to next
    }
}