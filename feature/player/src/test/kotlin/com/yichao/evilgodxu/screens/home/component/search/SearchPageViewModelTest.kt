package com.yichao.evilgodxu.screens.home.component.search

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

/** 首页搜索页状态持有者：返回键分流、离开清理与回播放器请求 */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchPageViewModelTest {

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
        val source = FakeSearchPageSource()
        val viewModel = SearchPageViewModel(source)
        runCurrent()

        val state = viewModel.uiState.value
        assertTrue(state.hasSearchContent)
        assertFalse(state.returnToPlayerRequested)
    }

    @Test
    fun `源状态变化后界面状态同步`() = runTest(dispatcher) {
        val source = FakeSearchPageSource()
        val viewModel = SearchPageViewModel(source)
        runCurrent()

        source.replace(SearchPageUiState(hasSearchContent = false, returnToPlayerRequested = true))
        runCurrent()

        val state = viewModel.uiState.value
        assertFalse(state.hasSearchContent)
        assertTrue(state.returnToPlayerRequested)
    }

    @Test
    fun `有搜索内容时返回清空结果与错误并留在搜索页`() = runTest(dispatcher) {
        val source = FakeSearchPageSource()
        val viewModel = SearchPageViewModel(source)
        runCurrent()

        val handled = viewModel.onBack()

        assertTrue(handled)
        assertEquals(1, source.clearResultsCalls)
        assertEquals(1, source.clearErrorCalls)
        assertEquals(0, source.hideResultsCalls)
    }

    @Test
    fun `没有搜索内容时返回隐藏结果清错误并交由调用方离开`() = runTest(dispatcher) {
        val source = FakeSearchPageSource().apply {
            replace(SearchPageUiState(hasSearchContent = false))
        }
        val viewModel = SearchPageViewModel(source)
        runCurrent()

        val handled = viewModel.onBack()

        assertFalse(handled)
        assertEquals(1, source.hideResultsCalls)
        assertEquals(1, source.clearErrorCalls)
        assertEquals(0, source.clearResultsCalls)
    }

    @Test
    fun `离开搜索页隐藏结果并清错误`() = runTest(dispatcher) {
        val source = FakeSearchPageSource()
        val viewModel = SearchPageViewModel(source)
        runCurrent()

        viewModel.onPageLeft()

        assertEquals(1, source.hideResultsCalls)
        assertEquals(1, source.clearErrorCalls)
        assertEquals(0, source.clearResultsCalls)
    }

    @Test
    fun `回播放器请求消费一次即复位`() = runTest(dispatcher) {
        val source = FakeSearchPageSource().apply {
            replace(SearchPageUiState(returnToPlayerRequested = true))
        }
        val viewModel = SearchPageViewModel(source)
        runCurrent()

        viewModel.onReturnToPlayerRequested()
        runCurrent()

        assertEquals(1, source.clearReturnRequestCalls)
        assertFalse(viewModel.uiState.value.returnToPlayerRequested)
    }

    @Test
    fun `没有回播放器请求时忽略`() = runTest(dispatcher) {
        val source = FakeSearchPageSource()
        val viewModel = SearchPageViewModel(source)
        runCurrent()

        viewModel.onReturnToPlayerRequested()

        assertEquals(0, source.clearReturnRequestCalls)
    }
}

private class FakeSearchPageSource : SearchPageSource {
    val state = MutableStateFlow(SearchPageUiState(hasSearchContent = true, returnToPlayerRequested = false))
    var clearResultsCalls = 0
    var hideResultsCalls = 0
    var clearErrorCalls = 0
    var clearReturnRequestCalls = 0

    fun replace(value: SearchPageUiState) {
        state.value = value
    }

    override fun snapshot(): SearchPageUiState = state.value

    override fun observe(): Flow<SearchPageUiState> = state

    override fun clearSearchResults() {
        clearResultsCalls++
        state.value = state.value.copy(hasSearchContent = false)
    }

    override fun setSearchResultsVisible(visible: Boolean) {
        hideResultsCalls++
        if (!visible) state.value = state.value.copy(hasSearchContent = false)
    }

    override fun clearError() {
        clearErrorCalls++
    }

    override fun clearReturnToPlayerRequest() {
        clearReturnRequestCalls++
        state.value = state.value.copy(returnToPlayerRequested = false)
    }
}