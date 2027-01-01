package com.yichao.evilgodxu.feature.home.expanded.player

import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.core.model.TrackSwitchKind
import com.yichao.evilgodxu.feature.home.component.player.landscape.LandscapePlayerSource
import com.yichao.evilgodxu.feature.home.component.player.landscape.LandscapePlayerUiState
import com.yichao.evilgodxu.feature.home.component.player.landscape.LandscapePlayerViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** 横屏播放页状态持有者：快照桥接与轮播选曲转发 */
@OptIn(ExperimentalCoroutinesApi::class)
class LandscapePlayerViewModelTest {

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
        val source = FakeLandscapePlayerSource()
        val viewModel = LandscapePlayerViewModel(source)
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals(TrackSwitchKind.Next, state.displayTrackSwitchKind)
        assertEquals(9L, state.displayTrack?.id)
        assertEquals(3, state.playlist.size)
        assertEquals(1, state.currentIndex)
    }

    @Test
    fun `源快照变化后界面状态同步更新`() = runTest(dispatcher) {
        val source = FakeLandscapePlayerSource()
        val viewModel = LandscapePlayerViewModel(source)
        runCurrent()

        source.replace(
            source.state.value.copy(
                displayTrack = null,
                displayTrackSwitchKind = TrackSwitchKind.Previous,
                playlist = emptyList(),
                currentIndex = 0,
            )
        )
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals(null, state.displayTrack)
        assertEquals(TrackSwitchKind.Previous, state.displayTrackSwitchKind)
        assertEquals(0, state.playlist.size)
        assertEquals(0, state.currentIndex)
    }

    @Test
    fun `轮播选中曲目在视图作用域起播`() = runTest(dispatcher) {
        val source = FakeLandscapePlayerSource()
        val viewModel = LandscapePlayerViewModel(source)

        viewModel.onCarouselTrackSelected(2)
        // 挂起动作在视图作用域的协程里执行，等待调度器跑完
        advanceUntilIdle()

        assertEquals(listOf(2), source.playedIndexes)
    }
}

private class FakeLandscapePlayerSource : LandscapePlayerSource {
    private val tracks = listOf(
        MusicTrack(
            id = 7L,
            path = "/music/7.flac",
            audioUri = "file:///music/7.flac",
            title = "曲目7",
            artist = "歌手",
            duration = 1_000L,
            albumId = 1L,
        ),
        MusicTrack(
            id = 8L,
            path = "/music/8.flac",
            audioUri = "file:///music/8.flac",
            title = "曲目8",
            artist = "歌手",
            duration = 1_000L,
            albumId = 1L,
        ),
        MusicTrack(
            id = 9L,
            path = "/music/9.flac",
            audioUri = "file:///music/9.flac",
            title = "曲目9",
            artist = "歌手",
            duration = 1_000L,
            albumId = 1L,
        ),
    )
    val state = MutableStateFlow(
        LandscapePlayerUiState(
            displayTrack = tracks[2],
            displayTrackSwitchKind = TrackSwitchKind.Next,
            playlist = tracks,
            currentIndex = 1,
        )
    )
    val playedIndexes = mutableListOf<Int>()

    fun replace(value: LandscapePlayerUiState) {
        state.value = value
    }

    override fun snapshot(): LandscapePlayerUiState = state.value

    override fun observe(): Flow<LandscapePlayerUiState> = state

    override suspend fun playTrack(index: Int) {
        playedIndexes += index
    }
}
