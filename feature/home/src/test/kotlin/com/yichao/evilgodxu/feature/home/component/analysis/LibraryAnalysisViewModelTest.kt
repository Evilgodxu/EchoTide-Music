package com.yichao.evilgodxu.feature.home.component.analysis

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

/** 曲库分析面板状态持有者：快照桥接与格式切换转发 */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryAnalysisViewModelTest {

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
        val source = FakeLibraryAnalysisSource()
        val viewModel = LibraryAnalysisViewModel(source)
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals(listOf("FLAC", "MP3"), state.stats.map { it.key })
        assertEquals("smart:FORMAT:FLAC", state.currentKey)
    }

    @Test
    fun `源快照变化后界面状态同步更新`() = runTest(dispatcher) {
        val source = FakeLibraryAnalysisSource()
        val viewModel = LibraryAnalysisViewModel(source)
        runCurrent()

        source.replace(LibraryAnalysisUiState(stats = emptyList(), currentKey = null))
        runCurrent()

        assertEquals(true, viewModel.uiState.value.stats.isEmpty())
        assertEquals(null, viewModel.uiState.value.currentKey)
    }

    @Test
    fun `选中格式转发到源`() = runTest(dispatcher) {
        val source = FakeLibraryAnalysisSource()
        val viewModel = LibraryAnalysisViewModel(source)

        viewModel.onFormatSelected(source.state.value.stats[1])

        assertEquals(listOf("MP3"), source.selected.map { it.key })
    }
}

private class FakeLibraryAnalysisSource : LibraryAnalysisSource {
    val state = MutableStateFlow(
        LibraryAnalysisUiState(
            stats = listOf(
                FormatStat(key = "FLAC", name = "FLAC", count = 12, percent = 60f),
                FormatStat(key = "MP3", name = "MP3", count = 8, percent = 40f),
            ),
            currentKey = "smart:FORMAT:FLAC",
        )
    )
    val selected = mutableListOf<FormatStat>()

    fun replace(value: LibraryAnalysisUiState) {
        state.value = value
    }

    override fun snapshot(): LibraryAnalysisUiState = state.value

    override fun observe(): Flow<LibraryAnalysisUiState> = state

    override fun selectFormat(stat: FormatStat) {
        selected += stat
    }
}