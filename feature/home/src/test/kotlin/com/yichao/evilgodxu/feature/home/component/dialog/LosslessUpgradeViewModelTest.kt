package com.yichao.evilgodxu.feature.home.component.dialog

import com.yichao.evilgodxu.core.model.MusicSearchSource
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult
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

/** 无损升级对话框状态持有者：候选搜索生命周期、选择与确认后关闭流转 */
@OptIn(ExperimentalCoroutinesApi::class)
class LosslessUpgradeViewModelTest {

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
    fun `打开触发自动搜索并清掉上次选中`() = runTest(dispatcher) {
        val source = FakeLosslessUpgradeSource()
        val viewModel = LosslessUpgradeViewModel(source)
        runCurrent()
        viewModel.onCandidateSelect(candidate(1L))

        viewModel.onSearchTriggered(active = true)
        runCurrent()

        assertEquals(1, source.searchCalls)
        assertNull(viewModel.uiState.value.selectedCandidateId)
    }

    @Test
    fun `关闭对话框取消在途搜索`() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        val source = FakeLosslessUpgradeSource().apply { searchGate = gate }
        val viewModel = LosslessUpgradeViewModel(source)
        runCurrent()

        viewModel.onSearchTriggered(active = true)
        runCurrent()
        assertTrue(viewModel.uiState.value.isSearching)

        viewModel.onSearchTriggered(active = false)
        runCurrent()

        assertEquals(1, source.searchCalls)
        assertFalse(viewModel.uiState.value.isSearching)
    }

    @Test
    fun `刷新清掉选中并重新搜索`() = runTest(dispatcher) {
        val source = FakeLosslessUpgradeSource()
        val viewModel = LosslessUpgradeViewModel(source)
        runCurrent()
        viewModel.onCandidateSelect(candidate(1L))

        viewModel.onRefresh()
        runCurrent()

        assertEquals(1, source.searchCalls)
        assertNull(viewModel.uiState.value.selectedCandidateId)
    }

    @Test
    fun `搜索进行中刷新被忽略`() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        val source = FakeLosslessUpgradeSource().apply { searchGate = gate }
        val viewModel = LosslessUpgradeViewModel(source)
        runCurrent()
        viewModel.onSearchTriggered(active = true)
        runCurrent()

        viewModel.onRefresh()
        runCurrent()

        assertEquals(1, source.searchCalls)
        gate.complete(Unit)
        advanceUntilIdle()
    }

    @Test
    fun `切换平台仅在不同平台时写入源`() = runTest(dispatcher) {
        val source = FakeLosslessUpgradeSource()
        val viewModel = LosslessUpgradeViewModel(source)
        runCurrent()

        viewModel.onSourceSelect(MusicSearchSource.QQ)
        viewModel.onSourceSelect(MusicSearchSource.QQ)
        runCurrent()

        assertEquals(MusicSearchSource.QQ, source.snapshot().source)
        assertEquals(1, source.setSourceCalls)
    }

    @Test
    fun `确认升级启动后台任务后立即清空选中并请求关闭`() = runTest(dispatcher) {
        val source = FakeLosslessUpgradeSource().apply {
            replaceCandidates(listOf(candidate(1L), candidate(2L)))
        }
        val viewModel = LosslessUpgradeViewModel(source)
        runCurrent()
        viewModel.onCandidateSelect(candidate(2L))

        viewModel.onConfirm()
        runCurrent()

        assertEquals(listOf(2L), source.upgradeCalls)
        assertTrue(viewModel.uiState.value.dismissRequested)
        assertNull(viewModel.uiState.value.selectedCandidateId)

        viewModel.onDismissHandled()
        runCurrent()
        assertFalse(viewModel.uiState.value.dismissRequested)
    }

    @Test
    fun `后台升级启动失败时不关闭弹窗并保留选中`() = runTest(dispatcher) {
        val source = FakeLosslessUpgradeSource().apply {
            replaceCandidates(listOf(candidate(1L)))
            startUpgradeResult = false
        }
        val viewModel = LosslessUpgradeViewModel(source)
        runCurrent()
        viewModel.onCandidateSelect(candidate(1L))

        viewModel.onConfirm()
        runCurrent()

        assertEquals(listOf(1L), source.upgradeCalls)
        assertFalse(viewModel.uiState.value.dismissRequested)
        assertEquals(1L, viewModel.uiState.value.selectedCandidateId)
    }

    @Test
    fun `未选中候选不触发升级`() = runTest(dispatcher) {
        val source = FakeLosslessUpgradeSource()
        val viewModel = LosslessUpgradeViewModel(source)
        runCurrent()

        viewModel.onConfirm()
        advanceUntilIdle()

        assertTrue(source.upgradeCalls.isEmpty())
        assertFalse(viewModel.uiState.value.dismissRequested)
    }

    @Test
    fun `关闭请求可发出并在消费后复位`() = runTest(dispatcher) {
        val source = FakeLosslessUpgradeSource()
        val viewModel = LosslessUpgradeViewModel(source)
        runCurrent()

        viewModel.onDismissRequest()
        runCurrent()
        assertTrue(viewModel.uiState.value.dismissRequested)

        viewModel.onDismissHandled()
        runCurrent()
        assertFalse(viewModel.uiState.value.dismissRequested)
    }
}

private class FakeLosslessUpgradeSource : LosslessUpgradeSource {
    private val _state = MutableStateFlow(LosslessUpgradeUiState(trackId = 1L))
    var searchCalls = 0
    var setSourceCalls = 0
    var startUpgradeResult = true
    val upgradeCalls = mutableListOf<Long>()
    var searchGate: CompletableDeferred<Unit>? = null

    override fun snapshot(): LosslessUpgradeUiState = _state.value

    override fun observe(): Flow<LosslessUpgradeUiState> = _state

    fun replaceCandidates(candidates: List<NeteaseSongSearchResult>) {
        _state.value = _state.value.copy(candidates = candidates)
    }

    override fun setSource(source: MusicSearchSource) {
        setSourceCalls++
        _state.value = _state.value.copy(source = source)
    }

    override suspend fun searchCandidates() {
        searchCalls++
        _state.value = _state.value.copy(isSearching = true)
        try {
            searchGate?.await()
        } finally {
            _state.value = _state.value.copy(isSearching = false)
        }
    }

    override fun startUpgrade(candidateId: Long): Boolean {
        upgradeCalls += candidateId
        return startUpgradeResult
    }
}
