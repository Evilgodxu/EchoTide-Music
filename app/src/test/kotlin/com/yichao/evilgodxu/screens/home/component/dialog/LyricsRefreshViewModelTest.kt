package com.yichao.evilgodxu.screens.home.component.dialog

import com.yichao.evilgodxu.data.music.model.MusicSearchSource
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult
import kotlinx.coroutines.CompletableDeferred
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 歌词刷新对话框状态持有者：打开搜索、目标曲目校验、切换来源与确认应用 */
@OptIn(ExperimentalCoroutinesApi::class)
class LyricsRefreshViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun candidate(id: Long) = NeteaseSongSearchResult(
        id = id,
        title = "晴天",
        artist = "周杰伦",
        coverUrl = null,
    )

    @Test
    fun `打开以当前曲目为目标并搜索候选`() = runTest(dispatcher) {
        val source = FakeLyricsRefreshSource()
        val viewModel = LyricsRefreshViewModel(source)
        runCurrent()

        viewModel.onOpen()
        runCurrent()

        assertTrue(viewModel.uiState.value.visible)
        assertEquals(1L, viewModel.uiState.value.targetTrackId)
        assertEquals(listOf(MusicSearchSource.NETEASE), source.searchCalls)
    }

    @Test
    fun `无当前曲目时打开不生效`() = runTest(dispatcher) {
        val source = FakeLyricsRefreshSource().apply { replaceCurrentTrack(null) }
        val viewModel = LyricsRefreshViewModel(source)
        runCurrent()

        viewModel.onOpen()
        runCurrent()

        assertFalse(viewModel.uiState.value.visible)
        assertTrue(source.searchCalls.isEmpty())
    }

    @Test
    fun `切换来源先写源再清选中重搜`() = runTest(dispatcher) {
        val source = FakeLyricsRefreshSource()
        val viewModel = LyricsRefreshViewModel(source)
        runCurrent()
        viewModel.onOpen()
        runCurrent()
        viewModel.onCandidateSelected(candidate(1L))

        viewModel.onSourceSelected(MusicSearchSource.QQ)
        runCurrent()

        assertEquals(MusicSearchSource.QQ, source.snapshot().source)
        assertNull(viewModel.uiState.value.selectedCandidateId)
        assertEquals(listOf(MusicSearchSource.NETEASE, MusicSearchSource.QQ), source.searchCalls)
    }

    @Test
    fun `相同来源不重搜`() = runTest(dispatcher) {
        val source = FakeLyricsRefreshSource()
        val viewModel = LyricsRefreshViewModel(source)
        runCurrent()
        viewModel.onOpen()
        runCurrent()

        viewModel.onSourceSelected(MusicSearchSource.NETEASE)
        runCurrent()

        assertEquals(1, source.searchCalls.size)
        assertEquals(0, source.setSourceCalls)
    }

    @Test
    fun `目标曲目已切走时忽略刷新与切换来源`() = runTest(dispatcher) {
        val source = FakeLyricsRefreshSource()
        val viewModel = LyricsRefreshViewModel(source)
        runCurrent()
        viewModel.onOpen()
        runCurrent()

        source.replaceCurrentTrack(2L)
        runCurrent()
        viewModel.onRefresh()
        viewModel.onSourceSelected(MusicSearchSource.QQ)
        runCurrent()

        assertEquals(1, source.searchCalls.size)
        assertEquals(0, source.setSourceCalls)
    }

    @Test
    fun `取消关闭并清空候选与错误`() = runTest(dispatcher) {
        val source = FakeLyricsRefreshSource().apply {
            replaceCandidates(listOf(candidate(1L)))
            setError("旧错误")
        }
        val viewModel = LyricsRefreshViewModel(source)
        runCurrent()
        viewModel.onOpen()
        runCurrent()
        viewModel.onCandidateSelected(candidate(1L))

        viewModel.onCancel()
        runCurrent()

        assertFalse(viewModel.uiState.value.visible)
        assertNull(viewModel.uiState.value.selectedCandidateId)
        assertTrue(source.snapshot().candidates.isEmpty())
        assertNull(source.snapshot().error)
    }

    @Test
    fun `确认成功关闭并清空候选`() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        val source = FakeLyricsRefreshSource().apply {
            replaceCandidates(listOf(candidate(1L), candidate(2L)))
            applyGate = gate
        }
        val viewModel = LyricsRefreshViewModel(source)
        runCurrent()
        viewModel.onOpen()
        runCurrent()
        viewModel.onCandidateSelected(candidate(2L))

        viewModel.onConfirm()
        runCurrent()
        assertEquals(2L, source.applyCalls.single())
        assertTrue(viewModel.uiState.value.visible)
        gate.complete(Unit)
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.visible)
        assertNull(viewModel.uiState.value.selectedCandidateId)
        assertTrue(source.snapshot().candidates.isEmpty())
    }

    @Test
    fun `确认失败保留对话框并显示提示`() = runTest(dispatcher) {
        val source = FakeLyricsRefreshSource().apply {
            replaceCandidates(listOf(candidate(1L)))
            applyResult = false
        }
        val viewModel = LyricsRefreshViewModel(source)
        runCurrent()
        viewModel.onOpen()
        runCurrent()
        viewModel.onCandidateSelected(candidate(1L))

        viewModel.onConfirm()
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.visible)
        assertEquals(source.applyFailedMessage, source.snapshot().error)
        assertEquals(listOf(candidate(1L)), source.snapshot().candidates)
        assertEquals(1L, viewModel.uiState.value.selectedCandidateId)
    }

    @Test
    fun `未选中候选或目标已切走时确认被忽略`() = runTest(dispatcher) {
        val source = FakeLyricsRefreshSource().apply {
            replaceCandidates(listOf(candidate(1L)))
        }
        val viewModel = LyricsRefreshViewModel(source)
        runCurrent()
        viewModel.onOpen()
        runCurrent()

        viewModel.onConfirm()
        advanceUntilIdle()
        assertTrue(source.applyCalls.isEmpty())

        viewModel.onCandidateSelected(candidate(1L))
        source.replaceCurrentTrack(2L)
        runCurrent()
        viewModel.onConfirm()
        advanceUntilIdle()
        assertTrue(source.applyCalls.isEmpty())
    }
}

private class FakeLyricsRefreshSource : LyricsRefreshSource {
    private val _state = MutableStateFlow(LyricsRefreshUiState(currentTrackId = 1L))
    val searchCalls = mutableListOf<MusicSearchSource>()
    var setSourceCalls = 0
    val applyCalls = mutableListOf<Long>()
    var applyResult = true
    var applyGate: CompletableDeferred<Unit>? = null

    override fun snapshot(): LyricsRefreshUiState = _state.value

    override fun observe(): Flow<LyricsRefreshUiState> = _state

    fun replaceCurrentTrack(trackId: Long?) {
        _state.value = _state.value.copy(currentTrackId = trackId)
    }

    fun replaceCandidates(candidates: List<NeteaseSongSearchResult>) {
        _state.value = _state.value.copy(candidates = candidates)
    }

    override fun setSource(source: MusicSearchSource) {
        setSourceCalls++
        _state.value = _state.value.copy(source = source)
    }

    override suspend fun searchCandidates(source: MusicSearchSource) {
        searchCalls += source
    }

    override suspend fun applyCandidate(candidateId: Long): Boolean {
        applyCalls += candidateId
        applyGate?.await()
        return applyResult
    }

    override fun clearCandidates() {
        _state.value = _state.value.copy(candidates = emptyList())
    }

    override fun setError(message: String?) {
        _state.value = _state.value.copy(error = message)
    }

    override val applyFailedMessage: String = "应用歌词失败"
}