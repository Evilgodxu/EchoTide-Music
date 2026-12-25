package com.yichao.evilgodxu.screens.home.component.search

import com.yichao.evilgodxu.data.music.api.MusicQuality
import com.yichao.evilgodxu.data.music.model.MusicSearchSource
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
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

/** 在线搜索面板状态持有者：动作转发、校验与音质尝试流转 */
@OptIn(ExperimentalCoroutinesApi::class)
class OnlineSearchViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private val track = NeteaseSongSearchResult(
        id = 1L,
        title = "晴天",
        artist = "周杰伦",
        coverUrl = null,
    )

    @Test
    fun `输入与清空直接写入源`() = runTest(dispatcher) {
        val source = FakeOnlineSearchSource()
        val viewModel = OnlineSearchViewModel(source)
        runCurrent()

        viewModel.onQueryChange("周杰伦")
        runCurrent()
        assertEquals("周杰伦", source.snapshot().query)

        viewModel.onClearQuery()
        runCurrent()
        assertEquals("", source.snapshot().query)
    }

    @Test
    fun `空白关键词不发起搜索`() = runTest(dispatcher) {
        val source = FakeOnlineSearchSource().apply { setQuery("   ") }
        val viewModel = OnlineSearchViewModel(source)
        runCurrent()

        viewModel.onSearch()
        runCurrent()

        assertEquals(0, source.searchCalls)
    }

    @Test
    fun `提交关键词发起搜索`() = runTest(dispatcher) {
        val source = FakeOnlineSearchSource().apply { setQuery("晴天") }
        val viewModel = OnlineSearchViewModel(source)
        runCurrent()

        viewModel.onSearch()
        runCurrent()

        assertEquals(1, source.searchCalls)
    }

    @Test
    fun `切换平台后有关键词立即重搜`() = runTest(dispatcher) {
        val source = FakeOnlineSearchSource().apply { setQuery("晴天") }
        val viewModel = OnlineSearchViewModel(source)
        runCurrent()

        viewModel.onSourceSelect(MusicSearchSource.QQ)
        runCurrent()

        assertEquals(MusicSearchSource.QQ, source.snapshot().source)
        assertEquals(1, source.searchCalls)
    }

    @Test
    fun `无关键词时切换平台不发起搜索`() = runTest(dispatcher) {
        val source = FakeOnlineSearchSource()
        val viewModel = OnlineSearchViewModel(source)
        runCurrent()

        viewModel.onSourceSelect(MusicSearchSource.QQ)
        runCurrent()

        assertEquals(MusicSearchSource.QQ, source.snapshot().source)
        assertEquals(0, source.searchCalls)
    }

    @Test
    fun `点历史标签先回填关键词再搜索`() = runTest(dispatcher) {
        val source = FakeOnlineSearchSource()
        val viewModel = OnlineSearchViewModel(source)
        runCurrent()

        viewModel.onHistoryClick("七里香")
        runCurrent()

        assertEquals("七里香", source.snapshot().query)
        assertEquals(1, source.searchCalls)
    }

    @Test
    fun `删除与清空历史转发到源`() = runTest(dispatcher) {
        val source = FakeOnlineSearchSource()
        source.replaceHistory(listOf("晴天", "七里香"))
        val viewModel = OnlineSearchViewModel(source)
        runCurrent()

        viewModel.onHistoryRemove("晴天")
        runCurrent()
        assertEquals(listOf("七里香"), source.snapshot().history)

        viewModel.onHistoryClear()
        runCurrent()
        assertTrue(source.snapshot().history.isEmpty())
    }

    @Test
    fun `本地命中直接播放不弹音质框`() = runTest(dispatcher) {
        val source = FakeOnlineSearchSource().apply { localMatch = true }
        val viewModel = OnlineSearchViewModel(source)
        runCurrent()

        viewModel.onResultClick(track)
        runCurrent()

        assertEquals(1, source.tryLocalCalls)
        assertNull(source.snapshot().qualityPickTrack)
    }

    @Test
    fun `本地未命中弹音质框并复位忙碌与错误`() = runTest(dispatcher) {
        val source = FakeOnlineSearchSource().apply {
            replaceQuality(track = null, busy = true, error = "旧错误")
        }
        val viewModel = OnlineSearchViewModel(source)
        runCurrent()

        viewModel.onResultClick(track)
        runCurrent()

        assertEquals(track, source.snapshot().qualityPickTrack)
        assertFalse(source.snapshot().qualityBusy)
        assertNull(source.snapshot().qualityError)
    }

    @Test
    fun `音质尝试中忽略重复选择与关闭`() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        val source = FakeOnlineSearchSource().apply {
            showQualityDialog(track)
            qualityGate = gate
        }
        val viewModel = OnlineSearchViewModel(source)
        runCurrent()

        viewModel.onQualitySelect(MusicQuality.HIGH)
        runCurrent()
        assertEquals(MusicQuality.HIGH, viewModel.uiState.value.pendingQuality)

        viewModel.onQualitySelect(MusicQuality.LOSSLESS)
        viewModel.onQualityDismiss()
        runCurrent()

        assertEquals(listOf(MusicQuality.HIGH), source.qualityCalls)
        assertEquals(track, source.snapshot().qualityPickTrack)
        gate.complete(Unit)
        advanceUntilIdle()
    }

    @Test
    fun `音质尝试失败显示提示并复位`() = runTest(dispatcher) {
        val source = FakeOnlineSearchSource().apply {
            showQualityDialog(track)
            qualityStarts = false
        }
        val viewModel = OnlineSearchViewModel(source)
        runCurrent()

        viewModel.onQualitySelect(MusicQuality.HIGH)
        advanceUntilIdle()

        assertFalse(source.snapshot().qualityBusy)
        assertEquals(source.qualityFailedMessage, source.snapshot().qualityError)
        assertNull(viewModel.uiState.value.pendingQuality)
        assertEquals(track, source.snapshot().qualityPickTrack)
    }

    @Test
    fun `音质尝试成功保持忙碌直到播放回调结算`() = runTest(dispatcher) {
        val source = FakeOnlineSearchSource().apply { showQualityDialog(track) }
        val viewModel = OnlineSearchViewModel(source)
        runCurrent()

        viewModel.onQualitySelect(MusicQuality.HIGH)
        runCurrent()
        assertTrue(source.snapshot().qualityBusy)
        assertEquals(MusicQuality.HIGH, viewModel.uiState.value.pendingQuality)

        // 播放器就绪回调清掉待播曲目与忙碌
        source.replaceQuality(track = null, busy = false, error = null)
        runCurrent()
        assertNull(viewModel.uiState.value.qualityPickTrack)
        assertNull(viewModel.uiState.value.pendingQuality)
    }

    @Test
    fun `空闲时可关闭音质框并清掉错误`() = runTest(dispatcher) {
        val source = FakeOnlineSearchSource().apply {
            replaceQuality(track = track, busy = false, error = "失败")
        }
        val viewModel = OnlineSearchViewModel(source)
        runCurrent()

        viewModel.onQualityDismiss()
        runCurrent()

        assertNull(source.snapshot().qualityPickTrack)
        assertNull(source.snapshot().qualityError)
    }

    @Test
    fun `加载更多等到源完成才返回`() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        val source = FakeOnlineSearchSource().apply { loadMoreGate = gate }
        val viewModel = OnlineSearchViewModel(source)
        runCurrent()

        var finished = false
        val job = launch {
            viewModel.onLoadMore()
            finished = true
        }
        runCurrent()
        assertEquals(1, source.loadMoreCalls)
        assertFalse(finished)

        gate.complete(Unit)
        advanceUntilIdle()
        assertTrue(finished)
        job.join()
    }

    @Test
    fun `源状态变化同步到界面状态`() = runTest(dispatcher) {
        val source = FakeOnlineSearchSource()
        val viewModel = OnlineSearchViewModel(source)
        runCurrent()

        source.replaceResults(listOf(track))
        runCurrent()

        assertEquals(listOf(track), viewModel.uiState.value.results)
    }

    @Test
    fun `由曲目信息发起搜索写入关键词并直接搜`() = runTest(dispatcher) {
        val source = FakeOnlineSearchSource()
        val viewModel = OnlineSearchViewModel(source)
        runCurrent()

        viewModel.onSearchFor("晴天")
        advanceUntilIdle()

        assertEquals("晴天", source.snapshot().query)
        assertEquals(listOf(true), source.resultsVisibleCalls)
        assertEquals(1, source.searchCalls)
    }
}

private class FakeOnlineSearchSource : OnlineSearchSource {
    private val _state = MutableStateFlow(OnlineSearchUiState())
    var searchCalls = 0
    val resultsVisibleCalls = mutableListOf<Boolean>()
    var loadMoreCalls = 0
    var tryLocalCalls = 0
    var localMatch = false
    var qualityStarts = true
    val qualityCalls = mutableListOf<MusicQuality>()
    var loadMoreGate: CompletableDeferred<Unit>? = null
    var qualityGate: CompletableDeferred<Unit>? = null

    override fun snapshot(): OnlineSearchUiState = _state.value

    override fun observe(): Flow<OnlineSearchUiState> = _state

    override fun setQuery(query: String) {
        _state.value = _state.value.copy(query = query)
    }

    override fun setSearchResultsVisible(visible: Boolean) {
        resultsVisibleCalls += visible
        _state.value = _state.value.copy(showResults = visible)
    }

    override fun setSource(source: MusicSearchSource) {
        _state.value = _state.value.copy(source = source)
    }

    override fun removeHistory(query: String) {
        _state.value = _state.value.copy(history = _state.value.history - query)
    }

    override fun clearHistory() {
        _state.value = _state.value.copy(history = emptyList())
    }

    fun replaceHistory(history: List<String>) {
        _state.value = _state.value.copy(history = history)
    }

    fun replaceResults(results: List<NeteaseSongSearchResult>) {
        _state.value = _state.value.copy(results = results)
    }

    fun replaceQuality(track: NeteaseSongSearchResult?, busy: Boolean, error: String?) {
        _state.value = _state.value.copy(qualityPickTrack = track, qualityBusy = busy, qualityError = error)
    }

    override fun showQualityDialog(track: NeteaseSongSearchResult) {
        replaceQuality(track = track, busy = false, error = null)
    }

    override fun clearQualityDialog() {
        _state.value = _state.value.copy(qualityPickTrack = null, qualityError = null)
    }

    override fun setQualityBusy(busy: Boolean) {
        _state.value = _state.value.copy(qualityBusy = busy)
    }

    override fun setQualityError(message: String?) {
        _state.value = _state.value.copy(qualityError = message)
    }

    override suspend fun search() {
        searchCalls++
    }

    override suspend fun loadMore() {
        loadMoreCalls++
        loadMoreGate?.await()
    }

    override suspend fun tryPlayLocal(result: NeteaseSongSearchResult): Boolean {
        tryLocalCalls++
        return localMatch
    }

    override suspend fun playWithQuality(result: NeteaseSongSearchResult, quality: MusicQuality): Boolean {
        qualityCalls += quality
        qualityGate?.await()
        return qualityStarts
    }

    override val qualityFailedMessage: String = "音质解析失败"
}