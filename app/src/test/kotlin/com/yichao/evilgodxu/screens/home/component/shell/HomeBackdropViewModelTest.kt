package com.yichao.evilgodxu.screens.home.component.shell

import com.yichao.evilgodxu.data.music.metadata.CoverBackgroundColors
import com.yichao.evilgodxu.data.music.model.ArgbColor
import com.yichao.evilgodxu.data.music.model.MusicTrack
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
import org.junit.Before
import org.junit.Test

/** 首页沉浸背景状态持有者：展示曲目同步与背景取色回写 */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeBackdropViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun track(id: Long) = MusicTrack(
        id = id,
        path = "/music/$id.flac",
        audioUri = "file:///music/$id.flac",
        title = "曲目$id",
        artist = "歌手",
        duration = 1_000L,
        albumId = 1L,
    )

    @Test
    fun `初始状态取源当前快照`() = runTest(dispatcher) {
        val source = FakeHomeBackdropSource().apply { replace(HomeBackdropUiState(displayTrack = track(1L))) }
        val viewModel = HomeBackdropViewModel(source)
        runCurrent()

        assertEquals(1L, viewModel.uiState.value.displayTrack?.id)
    }

    @Test
    fun `源切歌后展示曲目同步`() = runTest(dispatcher) {
        val source = FakeHomeBackdropSource().apply { replace(HomeBackdropUiState(displayTrack = track(1L))) }
        val viewModel = HomeBackdropViewModel(source)
        runCurrent()

        source.replace(HomeBackdropUiState(displayTrack = track(2L)))
        runCurrent()

        assertEquals(2L, viewModel.uiState.value.displayTrack?.id)
    }

    @Test
    fun `进入首页转发一次背景帧预计算`() = runTest(dispatcher) {
        val source = FakeHomeBackdropSource()
        val viewModel = HomeBackdropViewModel(source)
        runCurrent()

        viewModel.onStart()

        assertEquals(1, source.startCalls)
    }

    @Test
    fun `回传取色转发到源`() = runTest(dispatcher) {
        val source = FakeHomeBackdropSource()
        val viewModel = HomeBackdropViewModel(source)
        runCurrent()

        viewModel.onExtractedColors("file:///music/1.flac", COLORS)
        runCurrent()

        assertEquals(listOf("file:///music/1.flac" to COLORS), source.savedColors)
    }

    private companion object {
        // 三段颜色只用来核对转发对象
        val COLORS = CoverBackgroundColors(
            top = ArgbColor(0xFF112233.toInt()),
            middle = ArgbColor(0xFF445566.toInt()),
            bottom = ArgbColor(0xFF778899.toInt()),
        )
    }
}

private class FakeHomeBackdropSource : HomeBackdropSource {
    val state = MutableStateFlow(HomeBackdropUiState())
    var startCalls = 0
    val savedColors = mutableListOf<Pair<String, CoverBackgroundColors>>()

    fun replace(value: HomeBackdropUiState) {
        state.value = value
    }

    override fun snapshot(): HomeBackdropUiState = state.value

    override fun observe(): Flow<HomeBackdropUiState> = state

    override fun startFramePrecompute() {
        startCalls++
    }

    override fun saveExtractedColors(audioUri: String, colors: CoverBackgroundColors) {
        savedColors += audioUri to colors
    }
}