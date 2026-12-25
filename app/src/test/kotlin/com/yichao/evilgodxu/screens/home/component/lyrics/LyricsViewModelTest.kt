package com.yichao.evilgodxu.screens.home.component.lyrics

import com.yichao.evilgodxu.data.music.model.LyricLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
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

/** 歌词区状态持有者：快照桥接、进度取样与动作转发 */
@OptIn(ExperimentalCoroutinesApi::class)
class LyricsViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `初始状态取源当前快照`() = runTest(dispatcher) {
        val source = FakeLyricsSource()
        val viewModel = LyricsViewModel(source)
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals(TRACK_ID, state.displayTrackId)
        assertTrue(state.hasDisplayTrack)
        assertEquals(2, state.lines.size)
        assertEquals("/cache/lyric.lrc", state.lyricCachePath)
        assertTrue(state.isPlaying)
        assertEquals(TRACK_ID, state.currentTrackId)
        assertTrue(state.canTuneLyrics)
        assertFalse(state.isScanning)
        assertFalse(state.lyricFailed)
    }

    @Test
    fun `源状态变化后界面快照同步更新`() = runTest(dispatcher) {
        val source = FakeLyricsSource()
        val viewModel = LyricsViewModel(source)
        runCurrent()

        source.replace(
            source.state.value.copy(
                displayTrackId = 2L,
                hasDisplayTrack = true,
                lines = emptyList(),
                isPlaying = false,
                lyricFailed = true,
                isScanning = true,
                canTuneLyrics = false,
            )
        )
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals(2L, state.displayTrackId)
        assertTrue(state.lines.isEmpty())
        assertFalse(state.isPlaying)
        assertTrue(state.lyricFailed)
        assertTrue(state.isScanning)
        assertFalse(state.canTuneLyrics)
    }

    @Test
    fun `无展示曲目时快照标出空态`() = runTest(dispatcher) {
        val source = FakeLyricsSource().apply {
            replace(
                LyricsUiState(
                    currentTrackId = null,
                    isScanning = true,
                    canTuneLyrics = false,
                )
            )
        }
        val viewModel = LyricsViewModel(source)
        runCurrent()

        val state = viewModel.uiState.value
        assertFalse(state.hasDisplayTrack)
        assertTrue(state.lines.isEmpty())
        assertTrue(state.isScanning)
    }

    @Test
    fun `起步位置按曲目标识取源记录`() = runTest(dispatcher) {
        val source = FakeLyricsSource()
        val viewModel = LyricsViewModel(source)

        assertEquals(4200L, viewModel.seedLyricPosition(TRACK_ID))
        assertEquals(listOf<Long?>(TRACK_ID), source.seedRequests)
    }

    @Test
    fun `逐帧位置取样直接读源实时值而不触发快照更新`() = runTest(dispatcher) {
        val source = FakeLyricsSource()
        val viewModel = LyricsViewModel(source)
        runCurrent()

        source.livePosition = 9300L
        assertEquals(9300L, viewModel.displayLyricPositionMs())
        assertEquals(1, source.livePositionReads)
        // 逐帧读数不是状态流，界面快照本身不变
        assertTrue(source.state.value === viewModel.uiState.value)
    }

    @Test
    fun `长按取源当前歌词绝对位置`() = runTest(dispatcher) {
        val source = FakeLyricsSource().apply { absolutePosition = 1200L }
        val viewModel = LyricsViewModel(source)

        assertEquals(1200L, viewModel.lyricPositionMs())
    }

    @Test
    fun `每轮取样把当前曲目与位置回写源`() = runTest(dispatcher) {
        val source = FakeLyricsSource()
        val viewModel = LyricsViewModel(source)

        viewModel.onLyricPositionSampled(TRACK_ID, 5100L)

        assertEquals(TRACK_ID to 5100L, source.records.single())
    }

    @Test
    fun `请求补全元数据转发到源`() = runTest(dispatcher) {
        val source = FakeLyricsSource()
        val viewModel = LyricsViewModel(source)

        viewModel.onRequestMetadata()

        assertEquals(1, source.metadataRequests)
    }

    @Test
    fun `点选歌词行按绝对时间跳转`() = runTest(dispatcher) {
        val source = FakeLyricsSource()
        val viewModel = LyricsViewModel(source)

        viewModel.onSeekToLyricTime(15000L)

        assertEquals(listOf(15000L), source.seeks)
    }

    @Test
    fun `微调偏移转发到源`() = runTest(dispatcher) {
        val source = FakeLyricsSource()
        val viewModel = LyricsViewModel(source)

        viewModel.onAdjustLyricsOffset(100L)
        viewModel.onAdjustLyricsOffset(-100L)

        assertEquals(listOf(100L, -100L), source.offsetSteps)
    }

    private companion object {
        const val TRACK_ID = 1L
    }
}

private class FakeLyricsSource : LyricsSource {
    val state = MutableStateFlow(
        LyricsUiState(
            displayTrackId = 1L,
            hasDisplayTrack = true,
            lines = listOf(
                LyricLine(timeMs = 0L, text = "第一行"),
                LyricLine(timeMs = 1000L, text = "第二行"),
            ),
            lyricCachePath = "/cache/lyric.lrc",
            isPlaying = true,
            currentTrackId = 1L,
            canTuneLyrics = true,
        )
    )
    var livePosition = 0L
    var livePositionReads = 0
    var absolutePosition = 0L
    val seedRequests = mutableListOf<Long?>()
    val records = mutableListOf<Pair<Long?, Long>>()
    val seeks = mutableListOf<Long>()
    val offsetSteps = mutableListOf<Long>()
    var metadataRequests = 0

    fun replace(value: LyricsUiState) {
        state.value = value
    }

    override fun snapshot(): LyricsUiState = state.value

    override fun observe(): Flow<LyricsUiState> = state

    override fun seedLyricPosition(trackId: Long?): Long {
        seedRequests += trackId
        return 4200L
    }

    override fun displayLyricPositionMs(): Long {
        livePositionReads++
        return livePosition
    }

    override fun lyricPositionMs(): Long = absolutePosition

    override fun recordLyricPosition(trackId: Long?, positionMs: Long) {
        records += trackId to positionMs
    }

    override fun requestMetadata() {
        metadataRequests++
    }

    override fun seekToLyricTime(absoluteMs: Long) {
        seeks += absoluteMs
    }

    override fun adjustLyricsOffset(stepMs: Long) {
        offsetSteps += stepMs
    }
}