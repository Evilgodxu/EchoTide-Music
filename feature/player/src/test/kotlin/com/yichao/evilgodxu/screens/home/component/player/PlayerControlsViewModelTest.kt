package com.yichao.evilgodxu.screens.home.component.player

import com.yichao.evilgodxu.data.music.model.PlayMode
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 底部控制栏状态持有者：快照桥接与按钮动作转发 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerControlsViewModelTest {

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
        val source = FakePlayerControlsSource()
        val viewModel = PlayerControlsViewModel(source)
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals(PlayMode.Shuffle, state.playMode)
        assertTrue(state.isPlaying)
        assertTrue(state.hasPlaylist)
    }

    @Test
    fun `源快照变化后界面状态同步更新`() = runTest(dispatcher) {
        val source = FakePlayerControlsSource()
        val viewModel = PlayerControlsViewModel(source)
        runCurrent()

        source.replace(
            source.state.value.copy(playMode = PlayMode.RepeatOne, isPlaying = false, hasPlaylist = false)
        )
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals(PlayMode.RepeatOne, state.playMode)
        assertFalse(state.isPlaying)
        assertFalse(state.hasPlaylist)
    }

    @Test
    fun `点击播放键转发切换播放暂停`() = runTest(dispatcher) {
        val source = FakePlayerControlsSource()
        val viewModel = PlayerControlsViewModel(source)

        viewModel.onPlayPauseClick()

        assertEquals(1, source.toggleCount)
    }

    @Test
    fun `选择播放模式转发到源`() = runTest(dispatcher) {
        val source = FakePlayerControlsSource()
        val viewModel = PlayerControlsViewModel(source)

        viewModel.onPlayModeSelect(PlayMode.RepeatAll)

        assertEquals(listOf(PlayMode.RepeatAll), source.selectedModes)
    }

    @Test
    fun `点击上一曲在视图作用域启动切歌`() = runTest(dispatcher) {
        val source = FakePlayerControlsSource()
        val viewModel = PlayerControlsViewModel(source)

        viewModel.onPreviousClick()
        // 挂起动作在视图作用域的协程里执行，等待调度器跑完
        advanceUntilIdle()

        assertEquals(1, source.previousCalls)
    }

    @Test
    fun `点击下一曲在视图作用域启动切歌`() = runTest(dispatcher) {
        val source = FakePlayerControlsSource()
        val viewModel = PlayerControlsViewModel(source)

        viewModel.onNextClick()
        advanceUntilIdle()

        assertEquals(1, source.nextCalls)
    }
}

private class FakePlayerControlsSource : PlayerControlsSource {
    val state = MutableStateFlow(
        PlayerControlsUiState(
            playMode = PlayMode.Shuffle,
            isPlaying = true,
            hasPlaylist = true,
        )
    )
    var toggleCount = 0
    val selectedModes = mutableListOf<PlayMode>()
    var previousCalls = 0
    var nextCalls = 0

    fun replace(value: PlayerControlsUiState) {
        state.value = value
    }

    override fun snapshot(): PlayerControlsUiState = state.value

    override fun observe(): Flow<PlayerControlsUiState> = state

    override fun togglePlayPause() {
        toggleCount++
    }

    override fun selectPlayMode(mode: PlayMode) {
        selectedModes += mode
    }

    override suspend fun playPrevious() {
        previousCalls++
    }

    override suspend fun playNext() {
        nextCalls++
    }
}