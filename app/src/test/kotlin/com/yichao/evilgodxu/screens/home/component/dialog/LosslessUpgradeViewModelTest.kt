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

/** 无损升级对话框状态持有者：候选搜索生命周期、选择与升级流转 */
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
    fun `升级进行中忽略候选选择与关闭请求`() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        val source = FakeLosslessUpgradeSource().apply {
            replaceCandidates(listOf(candidate(1L), candidate(2L)))
            upgradeGate = gate
        }
        val viewModel = LosslessUpgradeViewModel(source)
        runCurrent()
        viewModel.onCandidateSelect(candidate(1L))

        viewModel.onConfirm()
        runCurrent()
        assertTrue(viewModel.uiState.value.busy)

        viewModel.onCandidateSelect(candidate(2L))
        viewModel.onDismissRequest()
        runCurrent()

        assertEquals(1L, viewModel.uiState.value.selectedCandidateId)
        assertFalse(viewModel.uiState.value.dismissRequested)
        gate.complete(Unit)
        advanceUntilIdle()
    }

    @Test
    fun `升级成功清空候选并请求关闭`() = runTest(dispatcher) {
        val source = FakeLosslessUpgradeSource().apply {
            replaceCandidates(listOf(candidate(1L), candidate(2L)))
        }
        val viewModel = LosslessUpgradeViewModel(source)
        runCurrent()
        viewModel.onCandidateSelect(candidate(2L))

        viewModel.onConfirm()
        advanceUntilIdle()

        assertEquals(listOf(2L), source.upgradeCalls)
        assertFalse(source.snapshot().busy)
        assertTrue(source.snapshot().candidates.isEmpty())
        assertTrue(viewModel.uiState.value.dismissRequested)
        assertNull(viewModel.uiState.value.selectedCandidateId)

        viewModel.onDismissHandled()
        runCurrent()
        assertFalse(viewModel.uiState.value.dismissRequested)
    }

    @Test
    fun `升级失败保留候选并显示提示`() = runTest(dispatcher) {
        val candidates = listOf(candidate(1L))
        val source = FakeLosslessUpgradeSource().apply {
            replaceCandidates(candidates)
            upgradeResult = false
        }
        val viewModel = LosslessUpgradeViewModel(source)
        runCurrent()
        viewModel.onCandidateSelect(candidate(1L))

        viewModel.onConfirm()
        advanceUntilIdle()

        assertFalse(source.snapshot().busy)
        assertEquals(source.upgradeFailedMessage, source.snapshot().error)
        assertEquals(candidates, source.snapshot().candidates)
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
        assertFalse(viewModel.uiState.value.busy)
    }

    @Test
    fun `空闲时关闭请求可发出并在消费后复位`() = runTest(dispatcher) {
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
    var upgradeResult = true
    val upgradeCalls = mutableListOf<Long>()
    var searchGate: CompletableDeferred<Unit>? = null
    var upgradeGate: CompletableDeferred<Unit>? = null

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

    override suspend fun upgrade(candidateId: Long): Boolean {
        upgradeCalls += candidateId
        upgradeGate?.await()
        return upgradeResult
    }

    override fun beginUpgrade() {
        _state.value = _state.value.copy(busy = true, error = null)
    }

    override fun finishUpgradeSuccess() {
        _state.value = _state.value.copy(busy = false, error = null, candidates = emptyList())
    }

    override fun finishUpgradeFailure(message: String) {
        _state.value = _state.value.copy(busy = false, error = message)
    }

    override val upgradeFailedMessage: String = "升级失败"
}