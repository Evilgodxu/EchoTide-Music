package com.yichao.evilgodxu.feature.home.component.playlist.info

import androidx.lifecycle.viewModelScope
import com.yichao.evilgodxu.core.data.metadata.TagField
import com.yichao.evilgodxu.core.data.panel.MetadataFillOutcome
import com.yichao.evilgodxu.core.model.MusicSearchSource
import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 专辑信息栏状态持有者：文件读取、补全候选流程与写入后重读 */
@OptIn(ExperimentalCoroutinesApi::class)
class AlbumInfoViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun track(id: Long = 1L) = MusicTrack(
        id = id,
        path = "/music/$id.flac",
        audioUri = "file:///music/$id.flac",
        title = "曲目$id",
        artist = "歌手",
        duration = 1_000L,
        albumId = 1L,
    )

    private fun candidate(id: Long) = NeteaseSongSearchResult(
        id = id,
        title = "候选$id",
        artist = "歌手",
        coverUrl = null,
    )

    private val loadedInfo = AlbumTrackInfo(
        fields = mapOf(TagField.TITLE to "标签标题"),
        durationMs = 1_000L,
        path = "/music/1.flac",
        codec = "FLAC",
        format = null,
    )

    @Test
    fun `初始状态取源当前快照并带曲目身份`() = runTest(dispatcher) {
        val source = FakeAlbumInfoSource()
        source.replace(
            AlbumInfoUiState(
                fillSearching = true,
                fillSource = MusicSearchSource.QQ,
                fillCandidates = listOf(candidate(1L)),
            )
        )
        val viewModel = AlbumInfoViewModel(source, track(1L))
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals(1L, state.trackId)
        assertEquals("曲目1", state.fallbackTitle)
        assertTrue(state.fillSearching)
        assertEquals(MusicSearchSource.QQ, state.fillSource)
        assertEquals(listOf(1L), state.fillCandidates.map { it.id })
        assertNull(state.info)
    }

    @Test
    fun `源快照变化后界面状态同步更新`() = runTest(dispatcher) {
        val source = FakeAlbumInfoSource()
        val viewModel = AlbumInfoViewModel(source, track(1L))
        runCurrent()

        source.replace(
            AlbumInfoUiState(
                fillSearching = false,
                fillSource = MusicSearchSource.KUGOU,
                fillCandidates = listOf(candidate(2L)),
            )
        )
        runCurrent()

        val state = viewModel.uiState.value
        assertFalse(state.fillSearching)
        assertEquals(MusicSearchSource.KUGOU, state.fillSource)
        assertEquals(listOf(2L), state.fillCandidates.map { it.id })
    }

    @Test
    fun `可见时读取曲目信息`() = runTest(dispatcher) {
        val source = FakeAlbumInfoSource()
        val viewModel = AlbumInfoViewModel(source, track(1L))
        runCurrent()

        viewModel.onVisible()
        runCurrent()

        assertEquals(1, source.loadCalls)
        assertEquals("标签标题", viewModel.uiState.value.info?.fields?.get(TagField.TITLE))
    }

    @Test
    fun `信息未就绪打开补全无响应`() = runTest(dispatcher) {
        val source = FakeAlbumInfoSource()
        val viewModel = AlbumInfoViewModel(source, track(1L))
        runCurrent()

        viewModel.onOpenFill()
        runCurrent()

        assertFalse(viewModel.uiState.value.fillVisible)
        assertTrue(source.searchCalls.isEmpty())
    }

    @Test
    fun `打开补全用当前来源搜索并复位方式选项`() = runTest(dispatcher) {
        val source = FakeAlbumInfoSource()
        source.replace(AlbumInfoUiState(fillSource = MusicSearchSource.QQ))
        val viewModel = AlbumInfoViewModel(source, track(1L))
        runCurrent()
        viewModel.onVisible()
        runCurrent()

        viewModel.onOpenFill()
        runCurrent()

        val state = viewModel.uiState.value
        assertTrue(state.fillVisible)
        assertFalse(state.fillOverwrite)
        assertNull(state.fillSelectedId)
        assertEquals(listOf(1L to MusicSearchSource.QQ), source.searchCalls)
    }

    @Test
    fun `切换补全来源写入设置并清选中重搜`() = runTest(dispatcher) {
        val source = FakeAlbumInfoSource()
        val viewModel = AlbumInfoViewModel(source, track(1L))
        runCurrent()
        viewModel.onVisible()
        runCurrent()
        viewModel.onOpenFill()
        runCurrent()
        viewModel.onFillCandidateSelected(5L)
        runCurrent()

        viewModel.onFillSourceSelected(MusicSearchSource.KUGOU)
        runCurrent()

        assertNull(viewModel.uiState.value.fillSelectedId)
        assertEquals(listOf(MusicSearchSource.KUGOU), source.selectSourceCalls)
        assertEquals(1L to MusicSearchSource.KUGOU, source.searchCalls.last())
    }

    @Test
    fun `同来源不重搜`() = runTest(dispatcher) {
        val source = FakeAlbumInfoSource()
        val viewModel = AlbumInfoViewModel(source, track(1L))
        runCurrent()
        viewModel.onVisible()
        runCurrent()
        viewModel.onOpenFill()
        runCurrent()

        viewModel.onFillSourceSelected(MusicSearchSource.NETEASE)
        runCurrent()

        assertTrue(source.selectSourceCalls.isEmpty())
        assertEquals(1, source.searchCalls.size)
    }

    @Test
    fun `刷新清选中并沿用当前来源重搜`() = runTest(dispatcher) {
        val source = FakeAlbumInfoSource()
        source.replace(AlbumInfoUiState(fillSource = MusicSearchSource.KUWO))
        val viewModel = AlbumInfoViewModel(source, track(1L))
        runCurrent()
        viewModel.onVisible()
        runCurrent()
        viewModel.onOpenFill()
        runCurrent()
        viewModel.onFillCandidateSelected(5L)
        runCurrent()

        viewModel.onFillReload()
        runCurrent()

        assertNull(viewModel.uiState.value.fillSelectedId)
        assertEquals(1L to MusicSearchSource.KUWO, source.searchCalls.last())
        assertEquals(2, source.searchCalls.size)
    }

    @Test
    fun `未选候选确认不进入方式选择`() = runTest(dispatcher) {
        val source = FakeAlbumInfoSource()
        val viewModel = AlbumInfoViewModel(source, track(1L))
        runCurrent()
        viewModel.onVisible()
        runCurrent()
        viewModel.onOpenFill()
        runCurrent()

        viewModel.onFillConfirm()
        runCurrent()

        assertTrue(viewModel.uiState.value.fillVisible)
        assertFalse(viewModel.uiState.value.fillModeVisible)
    }

    @Test
    fun `选中候选确认进入方式选择`() = runTest(dispatcher) {
        val source = FakeAlbumInfoSource()
        val viewModel = AlbumInfoViewModel(source, track(1L))
        runCurrent()
        viewModel.onVisible()
        runCurrent()
        viewModel.onOpenFill()
        runCurrent()

        viewModel.onFillCandidateSelected(5L)
        runCurrent()
        viewModel.onFillConfirm()
        runCurrent()

        assertFalse(viewModel.uiState.value.fillVisible)
        assertTrue(viewModel.uiState.value.fillModeVisible)
    }

    @Test
    fun `取消补全收起对话框并清候选`() = runTest(dispatcher) {
        val source = FakeAlbumInfoSource()
        source.replace(AlbumInfoUiState(fillCandidates = listOf(candidate(1L))))
        val viewModel = AlbumInfoViewModel(source, track(1L))
        runCurrent()
        viewModel.onVisible()
        runCurrent()
        viewModel.onOpenFill()
        runCurrent()

        viewModel.onFillCancel()
        runCurrent()

        val state = viewModel.uiState.value
        assertFalse(state.fillVisible)
        assertFalse(state.fillModeVisible)
        assertNull(state.fillSelectedId)
        assertEquals(1, source.clearCalls)
    }

    @Test
    fun `取消方式选择回到候选对话框`() = runTest(dispatcher) {
        val source = FakeAlbumInfoSource()
        val viewModel = AlbumInfoViewModel(source, track(1L))
        runCurrent()
        viewModel.onVisible()
        runCurrent()
        viewModel.onOpenFill()
        runCurrent()
        viewModel.onFillCandidateSelected(5L)
        runCurrent()
        viewModel.onFillConfirm()
        runCurrent()

        viewModel.onFillModeDismiss()
        runCurrent()

        assertFalse(viewModel.uiState.value.fillModeVisible)
        assertTrue(viewModel.uiState.value.fillVisible)
    }

    @Test
    fun `确认写入成功后清候选重读信息并提示`() = runTest(dispatcher) {
        val source = FakeAlbumInfoSource()
        source.replace(AlbumInfoUiState(fillCandidates = listOf(candidate(5L))))
        source.applyOutcome = MetadataFillOutcome.Filled(3)
        val viewModel = AlbumInfoViewModel(source, track(1L))
        runCurrent()
        viewModel.onVisible()
        runCurrent()
        viewModel.onOpenFill()
        runCurrent()
        viewModel.onFillCandidateSelected(5L)
        runCurrent()
        viewModel.onFillConfirm()
        runCurrent()
        viewModel.onFillOverwriteChange(true)
        runCurrent()

        viewModel.onFillApply()
        runCurrent()

        val state = viewModel.uiState.value
        assertFalse(state.fillApplying)
        assertFalse(state.fillModeVisible)
        assertNull(state.fillSelectedId)
        assertEquals("已补全3项", state.fillMessage)
        assertEquals(listOf(Triple(5L, true, 1)), source.applyCalls.map { Triple(it.first, it.second, 1) })
        // 初次读取 + 写回后重读
        assertEquals(2, source.loadCalls)
        assertEquals(1, source.clearCalls)
    }

    @Test
    fun `确认写入失败保留提示且不重读信息`() = runTest(dispatcher) {
        val source = FakeAlbumInfoSource()
        source.replace(AlbumInfoUiState(fillCandidates = listOf(candidate(5L))))
        source.applyOutcome = MetadataFillOutcome.Failed
        val viewModel = AlbumInfoViewModel(source, track(1L))
        runCurrent()
        viewModel.onVisible()
        runCurrent()
        viewModel.onOpenFill()
        runCurrent()
        viewModel.onFillCandidateSelected(5L)
        runCurrent()
        viewModel.onFillConfirm()
        runCurrent()

        viewModel.onFillApply()
        runCurrent()

        assertEquals("写入失败", viewModel.uiState.value.fillMessage)
        assertEquals(1, source.loadCalls)
    }

    @Test
    fun `写入异常按失败处理`() = runTest(dispatcher) {
        val source = FakeAlbumInfoSource()
        source.replace(AlbumInfoUiState(fillCandidates = listOf(candidate(5L))))
        source.applyThrows = true
        val viewModel = AlbumInfoViewModel(source, track(1L))
        runCurrent()
        viewModel.onVisible()
        runCurrent()
        viewModel.onOpenFill()
        runCurrent()
        viewModel.onFillCandidateSelected(5L)
        runCurrent()
        viewModel.onFillConfirm()
        runCurrent()

        viewModel.onFillApply()
        runCurrent()

        assertFalse(viewModel.uiState.value.fillApplying)
        assertEquals("写入失败", viewModel.uiState.value.fillMessage)
    }

    @Test
    fun `写入进行中忽略重复确认`() = runTest(dispatcher) {
        val source = FakeAlbumInfoSource()
        source.replace(AlbumInfoUiState(fillCandidates = listOf(candidate(5L))))
        val gate = CompletableDeferred<Unit>()
        source.applyGate = gate
        val viewModel = AlbumInfoViewModel(source, track(1L))
        runCurrent()
        viewModel.onVisible()
        runCurrent()
        viewModel.onOpenFill()
        runCurrent()
        viewModel.onFillCandidateSelected(5L)
        runCurrent()
        viewModel.onFillConfirm()
        runCurrent()

        viewModel.onFillApply()
        runCurrent()
        viewModel.onFillApply()
        runCurrent()

        assertEquals(1, source.applyCalls.size)
        assertTrue(viewModel.uiState.value.fillApplying)
        gate.complete(Unit)
        runCurrent()
        assertFalse(viewModel.uiState.value.fillApplying)
    }

    @Test
    fun `写入进行中协程被取消时不当作失败也不清空候选`() = runTest(dispatcher) {
        val source = FakeAlbumInfoSource()
        source.replace(AlbumInfoUiState(fillCandidates = listOf(candidate(5L))))
        val gate = CompletableDeferred<Unit>()
        source.applyGate = gate
        val viewModel = AlbumInfoViewModel(source, track(1L))
        runCurrent()
        viewModel.onVisible()
        runCurrent()
        viewModel.onOpenFill()
        runCurrent()
        viewModel.onFillCandidateSelected(5L)
        runCurrent()
        viewModel.onFillConfirm()
        runCurrent()

        viewModel.onFillApply()
        runCurrent()
        assertEquals(1, source.applyCalls.size)

        viewModel.viewModelScope.cancel()
        runCurrent()

        assertEquals(0, source.clearCalls)
        assertNull(viewModel.uiState.value.fillMessage)
    }

    @Test
    fun `未选候选写入无响应`() = runTest(dispatcher) {
        val source = FakeAlbumInfoSource()
        source.replace(AlbumInfoUiState(fillCandidates = listOf(candidate(5L))))
        val viewModel = AlbumInfoViewModel(source, track(1L))
        runCurrent()
        viewModel.onVisible()
        runCurrent()
        viewModel.onOpenFill()
        runCurrent()

        viewModel.onFillApply()
        runCurrent()

        assertTrue(source.applyCalls.isEmpty())
        assertFalse(viewModel.uiState.value.fillApplying)
    }

    @Test
    fun `提示展示后复位`() = runTest(dispatcher) {
        val source = FakeAlbumInfoSource()
        source.replace(AlbumInfoUiState(fillCandidates = listOf(candidate(5L))))
        val viewModel = AlbumInfoViewModel(source, track(1L))
        runCurrent()
        viewModel.onVisible()
        runCurrent()
        viewModel.onOpenFill()
        runCurrent()
        viewModel.onFillCandidateSelected(5L)
        runCurrent()
        viewModel.onFillConfirm()
        runCurrent()
        viewModel.onFillApply()
        runCurrent()

        viewModel.onFillMessageShown()
        runCurrent()

        assertNull(viewModel.uiState.value.fillMessage)
    }
}

private class FakeAlbumInfoSource : AlbumInfoSource {
    val state = MutableStateFlow(AlbumInfoUiState())
    var loadCalls = 0
    val searchCalls = mutableListOf<Pair<Long, MusicSearchSource>>()
    val selectSourceCalls = mutableListOf<MusicSearchSource>()
    var clearCalls = 0
    var applyOutcome: MetadataFillOutcome = MetadataFillOutcome.Filled(1)
    var applyThrows = false
    var applyGate: CompletableDeferred<Unit>? = null
    // (候选 id, 是否覆盖)
    val applyCalls = mutableListOf<Pair<Long, Boolean>>()

    val info = AlbumTrackInfo(
        fields = mapOf(TagField.TITLE to "标签标题"),
        durationMs = 1_000L,
        path = "/music/1.flac",
        codec = "FLAC",
        format = null,
    )

    fun replace(value: AlbumInfoUiState) {
        state.value = value
    }

    override fun snapshot(): AlbumInfoUiState = state.value

    override fun observe(): Flow<AlbumInfoUiState> = state

    override suspend fun loadInfo(track: MusicTrack): AlbumTrackInfo {
        loadCalls++
        return info
    }

    override suspend fun searchCandidates(track: MusicTrack, source: MusicSearchSource) {
        searchCalls += track.id to source
    }

    override fun selectSource(source: MusicSearchSource) {
        selectSourceCalls += source
    }

    override fun clearCandidates() {
        clearCalls++
    }

    override suspend fun applyFill(
        track: MusicTrack,
        fields: Map<TagField, String>,
        candidate: NeteaseSongSearchResult,
        overwrite: Boolean,
    ): MetadataFillOutcome {
        applyCalls += candidate.id to overwrite
        applyGate?.await()
        if (applyThrows) error("写入异常")
        return applyOutcome
    }

    override fun fillResultMessage(outcome: MetadataFillOutcome): String = when (outcome) {
        is MetadataFillOutcome.Filled -> "已补全${outcome.fieldCount}项"
        MetadataFillOutcome.NothingToFill -> "无可补全字段"
        MetadataFillOutcome.Failed -> "写入失败"
    }
}