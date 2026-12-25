package com.yichao.evilgodxu.screens.home.component.bar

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

/** 首页标题栏状态持有者：曲目信息同步与收藏动作转发 */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeTopBarViewModelTest {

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
        val source = FakeHomeTopBarSource()
        val viewModel = HomeTopBarViewModel(source)
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals("晴天", state.title)
        assertEquals("周杰伦", state.artist)
        assertTrue(state.isLiked)
        assertTrue(state.favoriteEnabled)
    }

    @Test
    fun `源快照变化后界面状态同步`() = runTest(dispatcher) {
        val source = FakeHomeTopBarSource()
        val viewModel = HomeTopBarViewModel(source)
        runCurrent()

        source.replace(HomeTopBarUiState(title = null, artist = "", isLiked = false, favoriteEnabled = false))
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals(null, state.title)
        assertEquals("", state.artist)
        assertFalse(state.isLiked)
        assertFalse(state.favoriteEnabled)
    }

    @Test
    fun `点击收藏转发到源`() = runTest(dispatcher) {
        val source = FakeHomeTopBarSource()
        val viewModel = HomeTopBarViewModel(source)
        runCurrent()

        viewModel.onToggleFavorite()
        runCurrent()

        assertEquals(1, source.toggleCalls)
        assertFalse(viewModel.uiState.value.isLiked)
    }
}

private class FakeHomeTopBarSource : HomeTopBarSource {
    val state = MutableStateFlow(
        HomeTopBarUiState(title = "晴天", artist = "周杰伦", isLiked = true, favoriteEnabled = true)
    )
    var toggleCalls = 0

    fun replace(value: HomeTopBarUiState) {
        state.value = value
    }

    override fun snapshot(): HomeTopBarUiState = state.value

    override fun observe(): Flow<HomeTopBarUiState> = state

    override fun toggleFavorite() {
        toggleCalls++
        state.value = state.value.copy(isLiked = !state.value.isLiked)
    }
}