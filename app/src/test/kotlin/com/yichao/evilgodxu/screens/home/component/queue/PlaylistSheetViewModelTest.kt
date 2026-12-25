package com.yichao.evilgodxu.screens.home.component.queue

import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.playback.queue.PlaylistSortField
import com.yichao.evilgodxu.data.playlist.PlaylistSource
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 播放列表面板状态持有者：快照桥接、失效回落、元数据预读与行内操作分流 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaylistSheetViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun track(id: Long, title: String = "曲目$id") = MusicTrack(
        id = id,
        path = "/music/$id.flac",
        audioUri = "file:///music/$id.flac",
        title = title,
        artist = "歌手",
        duration = 1_000L,
        albumId = 1L,
    )

    private val customSource = PlaylistSource("custom:7", "我的歌单")

    @Test
    fun `初始状态取源当前快照`() = runTest(dispatcher) {
        val source = FakePlaylistSheetSource()
        source.replace(
            PlaylistSheetUiState(
                tracks = listOf(track(1L), track(2L)),
                currentTrackId = 2L,
                playlistSortField = PlaylistSortField.TITLE,
                playlistSortDescending = true,
            )
        )
        val viewModel = PlaylistSheetViewModel(source)
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals(listOf(1L, 2L), state.tracks.map { it.id })
        assertEquals(2L, state.currentTrackId)
        assertEquals(PlaylistSortField.TITLE, state.playlistSortField)
        assertTrue(state.playlistSortDescending)
    }

    @Test
    fun `源快照变化后界面状态同步更新`() = runTest(dispatcher) {
        val source = FakePlaylistSheetSource()
        val viewModel = PlaylistSheetViewModel(source)
        runCurrent()

        source.replace(
            PlaylistSheetUiState(
                tracks = listOf(track(3L)),
                currentTrackId = 3L,
                queuedIds = setOf(3L),
            )
        )
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals(listOf(3L), state.tracks.map { it.id })
        assertEquals(setOf(3L), state.queuedIds)
    }

    @Test
    fun `浏览歌单失效时回落默认来源`() = runTest(dispatcher) {
        val source = FakePlaylistSheetSource()
        PlaylistSheetViewModel(source)
        runCurrent()

        source.replace(
            PlaylistSheetUiState(
                followsQueue = false,
                viewedSource = customSource,
                playlistStoreLoaded = true,
                isScanning = false,
                viewSourceValid = false,
            )
        )
        runCurrent()

        assertEquals(listOf<PlaylistSource?>(null), source.viewPlaylistCalls)
    }

    @Test
    fun `歌单读盘未完成时不判定失效`() = runTest(dispatcher) {
        val source = FakePlaylistSheetSource()
        source.replace(
            PlaylistSheetUiState(
                followsQueue = false,
                viewedSource = customSource,
                playlistStoreLoaded = false,
                viewSourceValid = false,
            )
        )
        PlaylistSheetViewModel(source)
        runCurrent()

        assertTrue(source.viewPlaylistCalls.isEmpty())
    }

    @Test
    fun `扫描期间不判定失效`() = runTest(dispatcher) {
        val source = FakePlaylistSheetSource()
        source.replace(
            PlaylistSheetUiState(
                followsQueue = false,
                viewedSource = customSource,
                playlistStoreLoaded = true,
                isScanning = true,
                viewSourceValid = false,
            )
        )
        PlaylistSheetViewModel(source)
        runCurrent()

        assertTrue(source.viewPlaylistCalls.isEmpty())
    }

    @Test
    fun `浏览来源仍有效时不回落`() = runTest(dispatcher) {
        val source = FakePlaylistSheetSource()
        source.replace(
            PlaylistSheetUiState(
                followsQueue = false,
                viewedSource = customSource,
                playlistStoreLoaded = true,
                viewSourceValid = true,
            )
        )
        PlaylistSheetViewModel(source)
        runCurrent()

        assertTrue(source.viewPlaylistCalls.isEmpty())
    }

    @Test
    fun `跟随队列时不判定失效`() = runTest(dispatcher) {
        val source = FakePlaylistSheetSource()
        source.replace(
            PlaylistSheetUiState(
                followsQueue = true,
                viewedSource = customSource,
                playlistStoreLoaded = true,
                viewSourceValid = false,
            )
        )
        PlaylistSheetViewModel(source)
        runCurrent()

        assertTrue(source.viewPlaylistCalls.isEmpty())
    }

    @Test
    fun `曲目列表出现后预读元数据`() = runTest(dispatcher) {
        val source = FakePlaylistSheetSource()
        val viewModel = PlaylistSheetViewModel(source)
        runCurrent()
        assertTrue(source.metadataCalls.isEmpty())

        source.replace(
            PlaylistSheetUiState(
                tracks = listOf(track(1L), track(2L)),
                currentTrackId = 2L,
            )
        )
        runCurrent()

        assertEquals(listOf(listOf(1L, 2L) to 2L), source.metadataCalls)
        assertEquals(2L, viewModel.uiState.value.currentTrackId)
    }

    @Test
    fun `曲目内容变化但 id 不变时不重复预读`() = runTest(dispatcher) {
        val source = FakePlaylistSheetSource()
        source.replace(PlaylistSheetUiState(tracks = listOf(track(1L), track(2L)), currentTrackId = 1L))
        PlaylistSheetViewModel(source)
        runCurrent()

        source.replace(
            PlaylistSheetUiState(
                tracks = listOf(track(1L, title = "改名后"), track(2L)),
                currentTrackId = 2L,
            )
        )
        runCurrent()

        assertEquals(1, source.metadataCalls.size)
    }

    @Test
    fun `扫描中忽略刷新`() = runTest(dispatcher) {
        val source = FakePlaylistSheetSource()
        source.replace(PlaylistSheetUiState(isScanning = true))
        val viewModel = PlaylistSheetViewModel(source)
        runCurrent()

        viewModel.onRefresh()
        runCurrent()

        assertEquals(0, source.refreshCalls)
    }

    @Test
    fun `非扫描时刷新转发到源`() = runTest(dispatcher) {
        val source = FakePlaylistSheetSource()
        val viewModel = PlaylistSheetViewModel(source)
        runCurrent()

        viewModel.onRefresh()
        runCurrent()

        assertEquals(1, source.refreshCalls)
    }

    @Test
    fun `选择排序字段保留当前方向`() = runTest(dispatcher) {
        val source = FakePlaylistSheetSource()
        source.replace(PlaylistSheetUiState(playlistSortField = PlaylistSortField.DEFAULT, playlistSortDescending = true))
        val viewModel = PlaylistSheetViewModel(source)
        runCurrent()

        viewModel.onSortFieldSelected(PlaylistSortField.TITLE)
        runCurrent()

        assertEquals(listOf(PlaylistSortField.TITLE to true), source.sortCalls)
    }

    @Test
    fun `切换排序方向翻转当前方向`() = runTest(dispatcher) {
        val source = FakePlaylistSheetSource()
        source.replace(PlaylistSheetUiState(playlistSortField = PlaylistSortField.TITLE, playlistSortDescending = false))
        val viewModel = PlaylistSheetViewModel(source)
        runCurrent()

        viewModel.onSortDirectionToggled()
        runCurrent()

        assertEquals(listOf(PlaylistSortField.TITLE to true), source.sortCalls)
    }

    @Test
    fun `跟随队列点当前曲目切换播放暂停`() = runTest(dispatcher) {
        val source = FakePlaylistSheetSource()
        source.replace(PlaylistSheetUiState(tracks = listOf(track(1L), track(2L)), currentTrackId = 1L, followsQueue = true))
        val viewModel = PlaylistSheetViewModel(source)
        runCurrent()

        viewModel.onTrackClick(0)
        runCurrent()

        assertEquals(1, source.togglePlayPauseCalls)
        assertTrue(source.playAtCalls.isEmpty())
        assertTrue(source.playFromViewCalls.isEmpty())
    }

    @Test
    fun `跟随队列点其它曲目按列表位起播`() = runTest(dispatcher) {
        val source = FakePlaylistSheetSource()
        source.replace(PlaylistSheetUiState(tracks = listOf(track(1L), track(2L)), currentTrackId = 1L, followsQueue = true))
        val viewModel = PlaylistSheetViewModel(source)
        runCurrent()

        viewModel.onTrackClick(1)
        runCurrent()

        assertEquals(listOf(1), source.playAtCalls)
        assertEquals(0, source.togglePlayPauseCalls)
        assertTrue(source.playFromViewCalls.isEmpty())
    }

    @Test
    fun `浏览态点当前曲目切换播放暂停`() = runTest(dispatcher) {
        val source = FakePlaylistSheetSource()
        source.replace(
            PlaylistSheetUiState(
                tracks = listOf(track(1L), track(2L)),
                currentTrackId = 1L,
                followsQueue = false,
                viewedSource = customSource,
            )
        )
        val viewModel = PlaylistSheetViewModel(source)
        runCurrent()

        viewModel.onTrackClick(0)
        runCurrent()

        assertEquals(1, source.togglePlayPauseCalls)
        assertTrue(source.playAtCalls.isEmpty())
        assertTrue(source.playFromViewCalls.isEmpty())
    }

    @Test
    fun `浏览态点其它曲目设为过滤并起播`() = runTest(dispatcher) {
        val source = FakePlaylistSheetSource()
        source.replace(
            PlaylistSheetUiState(
                tracks = listOf(track(1L), track(2L)),
                currentTrackId = 1L,
                followsQueue = false,
                viewedSource = customSource,
            )
        )
        val viewModel = PlaylistSheetViewModel(source)
        runCurrent()

        viewModel.onTrackClick(1)
        runCurrent()

        assertEquals(listOf(2L), source.playFromViewCalls)
        assertEquals(0, source.togglePlayPauseCalls)
        assertTrue(source.playAtCalls.isEmpty())
    }

    @Test
    fun `越界索引点击无响应`() = runTest(dispatcher) {
        val source = FakePlaylistSheetSource()
        source.replace(PlaylistSheetUiState(tracks = listOf(track(1L)), currentTrackId = 1L))
        val viewModel = PlaylistSheetViewModel(source)
        runCurrent()

        viewModel.onTrackClick(5)
        runCurrent()

        assertEquals(0, source.togglePlayPauseCalls)
        assertTrue(source.playAtCalls.isEmpty())
        assertTrue(source.playFromViewCalls.isEmpty())
    }

    @Test
    fun `切换来源成功时跟随队列`() = runTest(dispatcher) {
        val source = FakePlaylistSheetSource()
        val viewModel = PlaylistSheetViewModel(source)
        runCurrent()

        viewModel.onSourceSwitchSelected(customSource)
        runCurrent()

        assertEquals(listOf<PlaylistSource?>(customSource), source.switchCalls)
        assertEquals(1, source.followCalls)
        assertTrue(source.viewPlaylistCalls.isEmpty())
    }

    @Test
    fun `切换来源未应用时进入浏览态`() = runTest(dispatcher) {
        val source = FakePlaylistSheetSource().apply { switchResult = false }
        val viewModel = PlaylistSheetViewModel(source)
        runCurrent()

        viewModel.onSourceSwitchSelected(customSource)
        runCurrent()

        assertEquals(listOf<PlaylistSource?>(customSource), source.viewPlaylistCalls)
        assertEquals(0, source.followCalls)
    }

    @Test
    fun `收藏与下一首与删除转发到源`() = runTest(dispatcher) {
        val source = FakePlaylistSheetSource()
        val viewModel = PlaylistSheetViewModel(source)
        runCurrent()
        val target = track(9L)

        viewModel.onFavoriteClick(9L)
        viewModel.onPlayNextClick(target)
        viewModel.onDeleteTrackConfirmed(target)
        runCurrent()

        assertEquals(listOf(9L), source.favoriteCalls)
        assertEquals(listOf(9L), source.playNextCalls)
        assertEquals(listOf(9L), source.deleteCalls)
    }
}

private class FakePlaylistSheetSource : PlaylistSheetSource {
    val state = MutableStateFlow(PlaylistSheetUiState())
    val viewPlaylistCalls = mutableListOf<PlaylistSource?>()
    val switchCalls = mutableListOf<PlaylistSource?>()
    var switchResult = true
    var followCalls = 0
    val metadataCalls = mutableListOf<Pair<List<Long>, Long?>>()
    var refreshCalls = 0
    val sortCalls = mutableListOf<Pair<PlaylistSortField, Boolean>>()
    val favoriteCalls = mutableListOf<Long>()
    val playNextCalls = mutableListOf<Long>()
    var togglePlayPauseCalls = 0
    val playAtCalls = mutableListOf<Int>()
    val playFromViewCalls = mutableListOf<Long>()
    val deleteCalls = mutableListOf<Long>()

    fun replace(value: PlaylistSheetUiState) {
        state.value = value
    }

    override fun snapshot(): PlaylistSheetUiState = state.value

    override fun observe(): Flow<PlaylistSheetUiState> = state

    override fun viewPlaylist(source: PlaylistSource?) {
        viewPlaylistCalls += source
    }

    override fun followPlaybackQueue() {
        followCalls++
    }

    override fun switchSource(source: PlaylistSource?): Boolean {
        switchCalls += source
        return switchResult
    }

    override fun requestMetadata(tracks: List<MusicTrack>, currentTrackId: Long?) {
        metadataCalls += tracks.map { it.id } to currentTrackId
    }

    override fun refreshLibrary() {
        refreshCalls++
    }

    override fun setPlaylistSort(field: PlaylistSortField, descending: Boolean) {
        sortCalls += field to descending
    }

    override fun toggleFavorite(trackId: Long) {
        favoriteCalls += trackId
    }

    override fun togglePlayNext(track: MusicTrack) {
        playNextCalls += track.id
    }

    override fun togglePlayPause() {
        togglePlayPauseCalls++
    }

    override suspend fun playAt(index: Int) {
        playAtCalls += index
    }

    override fun playFromView(trackId: Long) {
        playFromViewCalls += trackId
    }

    override suspend fun deleteTrack(track: MusicTrack) {
        deleteCalls += track.id
    }
}