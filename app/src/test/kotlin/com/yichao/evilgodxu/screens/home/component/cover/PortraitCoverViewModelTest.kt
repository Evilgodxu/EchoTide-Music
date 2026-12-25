package com.yichao.evilgodxu.screens.home.component.cover

import com.yichao.evilgodxu.data.music.metadata.CoverExporter
import com.yichao.evilgodxu.data.music.model.MusicSearchSource
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.data.music.model.RecentCover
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

/** 竖屏封面区状态持有者：长按菜单、在线换封面、覆盖确认与保存导出 */
@OptIn(ExperimentalCoroutinesApi::class)
class PortraitCoverViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun track(id: Long, audioUri: String = "file:///music/$id.flac") = MusicTrack(
        id = id,
        path = "/music/$id.flac",
        audioUri = audioUri,
        title = "晴天",
        artist = "周杰伦",
        duration = 1_000L,
        albumId = 1L,
    )

    private fun candidate(id: Long) = NeteaseSongSearchResult(
        id = id,
        title = "晴天",
        artist = "周杰伦",
        coverUrl = "https://example.com/$id.jpg",
    )

    @Test
    fun `无当前曲目时长按不弹菜单`() = runTest(dispatcher) {
        val source = FakePortraitCoverSource().apply { replaceTrack(null) }
        val viewModel = PortraitCoverViewModel(source)
        runCurrent()

        viewModel.onOpenMenu()
        runCurrent()

        assertFalse(viewModel.uiState.value.menuVisible)
    }

    @Test
    fun `有当前曲目时长按弹出并可收起菜单`() = runTest(dispatcher) {
        val source = FakePortraitCoverSource()
        val viewModel = PortraitCoverViewModel(source)
        runCurrent()

        viewModel.onOpenMenu()
        runCurrent()
        assertTrue(viewModel.uiState.value.menuVisible)

        viewModel.onDismissMenu()
        runCurrent()
        assertFalse(viewModel.uiState.value.menuVisible)
    }

    @Test
    fun `在线封面收起菜单开刷新框并搜索候选`() = runTest(dispatcher) {
        val source = FakePortraitCoverSource()
        val viewModel = PortraitCoverViewModel(source)
        runCurrent()
        viewModel.onOpenMenu()

        viewModel.onOnlineCover()
        runCurrent()

        assertFalse(viewModel.uiState.value.menuVisible)
        assertTrue(viewModel.uiState.value.refreshVisible)
        assertEquals(listOf(MusicSearchSource.NETEASE), source.searchCalls)
    }

    @Test
    fun `切换来源写入源并清选中重搜`() = runTest(dispatcher) {
        val source = FakePortraitCoverSource()
        val viewModel = PortraitCoverViewModel(source)
        runCurrent()
        viewModel.onOnlineCover()
        runCurrent()
        viewModel.onCandidateSelected(candidate(1L))
        runCurrent()

        viewModel.onSourceSelected(MusicSearchSource.QQ)
        runCurrent()

        assertEquals(1, source.setSourceCalls)
        assertEquals(MusicSearchSource.QQ, source.snapshot().source)
        assertNull(viewModel.uiState.value.selectedCandidate)
        assertEquals(listOf(MusicSearchSource.NETEASE, MusicSearchSource.QQ), source.searchCalls)
    }

    @Test
    fun `相同来源不重搜`() = runTest(dispatcher) {
        val source = FakePortraitCoverSource()
        val viewModel = PortraitCoverViewModel(source)
        runCurrent()
        viewModel.onOnlineCover()
        runCurrent()

        viewModel.onSourceSelected(MusicSearchSource.NETEASE)
        runCurrent()

        assertEquals(1, source.searchCalls.size)
        assertEquals(0, source.setSourceCalls)
    }

    @Test
    fun `目标曲目切走后忽略刷新与切换来源`() = runTest(dispatcher) {
        val source = FakePortraitCoverSource()
        val viewModel = PortraitCoverViewModel(source)
        runCurrent()
        viewModel.onOnlineCover()
        runCurrent()

        source.replaceTrack(track(2L))
        runCurrent()
        viewModel.onRefresh()
        viewModel.onSourceSelected(MusicSearchSource.QQ)
        runCurrent()

        assertEquals(1, source.searchCalls.size)
        assertEquals(0, source.setSourceCalls)
    }

    @Test
    fun `未索引曲目确认直接写入并关闭刷新框`() = runTest(dispatcher) {
        val source = FakePortraitCoverSource()
        val viewModel = PortraitCoverViewModel(source)
        runCurrent()
        viewModel.onOnlineCover()
        runCurrent()
        viewModel.onCandidateSelected(candidate(5L))

        viewModel.onCandidateConfirm()
        advanceUntilIdle()

        assertEquals(listOf(5L), source.applyCalls)
        assertFalse(viewModel.uiState.value.refreshVisible)
        assertFalse(viewModel.uiState.value.replaceVisible)
        assertNull(viewModel.uiState.value.selectedCandidate)
        assertFalse(viewModel.uiState.value.saving)
    }

    @Test
    fun `索引曲目确认先弹覆盖框再写入`() = runTest(dispatcher) {
        val source = FakePortraitCoverSource().apply {
            replaceTrack(track(1L, audioUri = "content://media/external/audio/media/1"))
        }
        val viewModel = PortraitCoverViewModel(source)
        runCurrent()
        viewModel.onOnlineCover()
        runCurrent()
        viewModel.onCandidateSelected(candidate(5L))

        viewModel.onCandidateConfirm()
        runCurrent()
        assertTrue(viewModel.uiState.value.replaceVisible)
        assertTrue(source.applyCalls.isEmpty())

        viewModel.onReplaceConfirm()
        advanceUntilIdle()
        assertEquals(listOf(5L), source.applyCalls)
        assertFalse(viewModel.uiState.value.replaceVisible)
        assertFalse(viewModel.uiState.value.refreshVisible)
    }

    @Test
    fun `取消覆盖框只收起覆盖框`() = runTest(dispatcher) {
        val source = FakePortraitCoverSource().apply {
            replaceTrack(track(1L, audioUri = "content://media/external/audio/media/1"))
        }
        val viewModel = PortraitCoverViewModel(source)
        runCurrent()
        viewModel.onOnlineCover()
        runCurrent()
        viewModel.onCandidateSelected(candidate(5L))
        viewModel.onCandidateConfirm()
        runCurrent()

        viewModel.onReplaceCancel()
        runCurrent()

        assertFalse(viewModel.uiState.value.replaceVisible)
        assertTrue(viewModel.uiState.value.refreshVisible)
    }

    @Test
    fun `写入失败显示错误横幅并保留对话框`() = runTest(dispatcher) {
        val source = FakePortraitCoverSource().apply { applyResult = false }
        val viewModel = PortraitCoverViewModel(source)
        runCurrent()
        viewModel.onOnlineCover()
        runCurrent()
        viewModel.onCandidateSelected(candidate(5L))

        viewModel.onCandidateConfirm()
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.refreshVisible)
        assertTrue(viewModel.uiState.value.saveFailed)
        assertFalse(viewModel.uiState.value.saving)
        assertEquals(candidate(5L), viewModel.uiState.value.selectedCandidate)

        viewModel.onDismissSaveFailed()
        runCurrent()
        assertFalse(viewModel.uiState.value.saveFailed)
    }

    @Test
    fun `取消候选关闭刷新框并清空候选`() = runTest(dispatcher) {
        val source = FakePortraitCoverSource().apply { replaceCandidates(listOf(candidate(1L))) }
        val viewModel = PortraitCoverViewModel(source)
        runCurrent()
        viewModel.onOnlineCover()
        runCurrent()
        viewModel.onCandidateSelected(candidate(1L))

        viewModel.onCandidateCancel()
        runCurrent()

        assertFalse(viewModel.uiState.value.refreshVisible)
        assertNull(viewModel.uiState.value.selectedCandidate)
        assertEquals(1, source.clearCandidatesCalls)
    }

    @Test
    fun `保存封面成功发出一次性提示，失败显示横幅`() = runTest(dispatcher) {
        val source = FakePortraitCoverSource().apply { exportResult = CoverExporter.Result.Saved }
        val viewModel = PortraitCoverViewModel(source)
        runCurrent()
        viewModel.onOpenMenu()

        viewModel.onSaveCover()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.menuVisible)
        assertEquals(CoverSaveToast.Saved, viewModel.uiState.value.toast)

        viewModel.onToastConsumed()
        runCurrent()
        assertNull(viewModel.uiState.value.toast)

        source.exportResult = CoverExporter.Result.Failed
        viewModel.onSaveCover()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.saveFailed)
        assertNull(viewModel.uiState.value.toast)
    }

    @Test
    fun `本地封面打开、加载候选与取消清空`() = runTest(dispatcher) {
        val source = FakePortraitCoverSource()
        val viewModel = PortraitCoverViewModel(source)
        runCurrent()

        viewModel.onLocalCover()
        viewModel.onLoadLocalCovers()
        runCurrent()
        assertTrue(viewModel.uiState.value.localVisible)
        assertFalse(viewModel.uiState.value.menuVisible)
        assertEquals(1, source.loadLocalCalls)

        viewModel.onLocalCoverCancel()
        runCurrent()
        assertFalse(viewModel.uiState.value.localVisible)
        assertNull(viewModel.uiState.value.selectedLocalCover)
        assertEquals(1, source.clearLocalCalls)
    }
}

private class FakePortraitCoverSource : PortraitCoverSource {
    private val _state = MutableStateFlow(PortraitCoverUiState(currentTrack = defaultTrack()))
    val searchCalls = mutableListOf<MusicSearchSource>()
    var setSourceCalls = 0
    val applyCalls = mutableListOf<Long>()
    var clearCandidatesCalls = 0
    var loadLocalCalls = 0
    var clearLocalCalls = 0
    var applyLocalCalls = 0
    var applyResult = true
    var exportResult = CoverExporter.Result.Saved

    override fun snapshot(): PortraitCoverUiState = _state.value

    override fun observe(): Flow<PortraitCoverUiState> = _state

    fun replaceTrack(track: MusicTrack?) {
        _state.value = _state.value.copy(currentTrack = track)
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
        return applyResult
    }

    override fun clearCandidates() {
        clearCandidatesCalls++
        _state.value = _state.value.copy(candidates = emptyList())
    }

    override suspend fun loadLocalCovers() {
        loadLocalCalls++
    }

    override fun clearLocalCovers() {
        clearLocalCalls++
        _state.value = _state.value.copy(localCandidates = emptyList())
    }

    override suspend fun applyLocalCover(cover: RecentCover): Boolean {
        applyLocalCalls++
        return true
    }

    override suspend fun exportCover(): CoverExporter.Result = exportResult

    private companion object {
        fun defaultTrack() = MusicTrack(
            id = 1L,
            path = "/music/1.flac",
            audioUri = "file:///music/1.flac",
            title = "晴天",
            artist = "周杰伦",
            duration = 1_000L,
            albumId = 1L,
        )
    }
}