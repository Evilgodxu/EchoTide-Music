package com.yichao.evilgodxu.data.music.playback.state
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// 定时关闭：分钟钳制、倒计时收尾、布防与撤防
@OptIn(ExperimentalCoroutinesApi::class)
class SleepTimerControllerTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class Harness(playing: Boolean = true) {
        var playing = playing
        var disableLoopCalls = 0
        var restorePlaybackModeCalls = 0
        val finished = mutableListOf<Boolean>()

        val controller = SleepTimerController(
            isPlaying = { playing },
            disableLoopForStop = { disableLoopCalls++ },
            restorePlaybackMode = { restorePlaybackModeCalls++ },
            onCountdownFinished = { finished += it },
        )
    }

    @Test
    fun `默认预设为三十分钟且初始未启动倒计时`() = runTest(dispatcher) {
        val harness = Harness()

        assertEquals(30, harness.controller.timerMinutes)
        assertEquals(0, harness.controller.timerRemaining)
    }

    @Test
    fun `启动时把分钟数钳制到允许区间`() = runTest(dispatcher) {
        val harness = Harness()

        harness.controller.start(1)
        assertEquals(MusicPlaybackState.TIMER_MIN_MINUTES, harness.controller.timerMinutes)
        assertEquals(MusicPlaybackState.TIMER_MIN_MINUTES, harness.controller.timerRemaining)

        harness.controller.start(5_000)
        assertEquals(MusicPlaybackState.TIMER_MAX_MINUTES, harness.controller.timerMinutes)
        assertEquals(MusicPlaybackState.TIMER_MAX_MINUTES, harness.controller.timerRemaining)
        harness.controller.stop()
    }

    @Test
    fun `倒计时结束且正在播放时布防并关闭循环`() = runTest(dispatcher) {
        val harness = Harness(playing = true)

        harness.controller.start(5)
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(4, harness.controller.timerRemaining)

        advanceTimeBy(4 * 60_000L)
        runCurrent()

        assertEquals(0, harness.controller.timerRemaining)
        assertTrue(harness.controller.stopAfterCurrentTrack)
        assertEquals(1, harness.disableLoopCalls)
        assertTrue(harness.finished.isEmpty())

        harness.controller.stop()
        assertFalse(harness.controller.stopAfterCurrentTrack)
        assertEquals(1, harness.restorePlaybackModeCalls)
    }

    @Test
    fun `倒计时结束且未播放时直接收尾并报告歌曲未播完`() = runTest(dispatcher) {
        val harness = Harness(playing = false)

        harness.controller.start(5)
        advanceTimeBy(5 * 60_000L)
        runCurrent()

        assertFalse(harness.controller.stopAfterCurrentTrack)
        assertEquals(0, harness.disableLoopCalls)
        assertEquals(listOf(false), harness.finished)
    }

    @Test
    fun `播完当前曲消费布防并通知宿主`() = runTest(dispatcher) {
        val harness = Harness(playing = true)

        harness.controller.start(5)
        advanceTimeBy(5 * 60_000L)
        runCurrent()
        assertTrue(harness.controller.stopAfterCurrentTrack)

        harness.controller.complete(songFinished = true)

        assertFalse(harness.controller.stopAfterCurrentTrack)
        assertEquals(listOf(true), harness.finished)
    }

    @Test
    fun `重复启动会取消上一轮倒计时`() = runTest(dispatcher) {
        val harness = Harness()

        harness.controller.start(5)
        advanceTimeBy(2 * 60_000L)
        runCurrent()
        assertEquals(3, harness.controller.timerRemaining)

        harness.controller.start(10)
        assertEquals(10, harness.controller.timerRemaining)
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(9, harness.controller.timerRemaining)
        harness.controller.stop()
    }

    @Test
    fun `修改预设分钟数不改变运行中的剩余时间`() = runTest(dispatcher) {
        val harness = Harness()

        harness.controller.setMinutes(1)
        assertEquals(MusicPlaybackState.TIMER_MIN_MINUTES, harness.controller.timerMinutes)

        harness.controller.start(10)
        advanceTimeBy(60_000L)
        runCurrent()
        harness.controller.setMinutes(5_000)

        assertEquals(MusicPlaybackState.TIMER_MAX_MINUTES, harness.controller.timerMinutes)
        assertEquals(9, harness.controller.timerRemaining)
        harness.controller.stop()
    }
}
