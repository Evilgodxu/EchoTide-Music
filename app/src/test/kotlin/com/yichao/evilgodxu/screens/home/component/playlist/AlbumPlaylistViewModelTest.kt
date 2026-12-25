package com.yichao.evilgodxu.screens.home.component.playlist

import com.yichao.evilgodxu.data.music.model.MusicTrack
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 专辑页状态持有者：快照桥接、行内操作分流与编辑专辑名流程 */
@OptIn(ExperimentalCoroutinesApi::class)
class AlbumPlaylistViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun track(id: Long) = MusicTrack(
        id = id,
        path = "/music/$id.flac",
        audioUri = "file:///music/$id.flac",
        title = "曲目$id",
        artist = "歌手",
        duration = 1_000L,
        albumId = 1L,
    )

    private val listState = TrackListUiState(
        tracks = listOf(track(1L), track(2L)),
        activeTrackId = 2L,
        isPlaying = true,
        likedIds = setOf(1L),
    )

    @Test
    fun `初始状态取源当前快照`() = runTest(dispatcher) {
        val source = FakeAlbumPlaylistSource()
        source.replace(
            AlbumPlaylistUiState(
                title = "专辑A",
                displayTrack = track(1L),
                trackList = listState,
            )
        )
        val viewModel = AlbumPlaylistViewModel(source)
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals("专辑A", state.title)
        assertEquals(1L, state.displayTrack?.id)
        assertEquals(listOf(1L, 2L), state.trackList.tracks.map { it.id })
        assertNull(state.editAlbumTrack)
    }

    @Test
    fun `源快照变化后界面状态同步更新`() = runTest(dispatcher) {
        val source = FakeAlbumPlaylistSource()
        val viewModel = AlbumPlaylistViewModel(source)
        runCurrent()

        source.replace(
            AlbumPlaylistUiState(
                title = "专辑B",
                displayTrack = track(3L),
                trackList = TrackListUiState(tracks = listOf(track(3L))),
            )
        )
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals("专辑B", state.title)
        assertEquals(3L, state.displayTrack?.id)
        assertEquals(listOf(3L), state.trackList.tracks.map { it.id })
    }

    @Test
    fun `播放全部从首曲起播`() = runTest(dispatcher) {
        val source = FakeAlbumPlaylistSource()
        source.replace(AlbumPlaylistUiState(trackList = listState))
        val viewModel = AlbumPlaylistViewModel(source)
        runCurrent()

        viewModel.onPlayAll()
        runCurrent()

        assertEquals(listOf<MusicTrack?>(null), source.playCalls)
    }

    @Test
    fun `点击当前曲目切播放暂停`() = runTest(dispatcher) {
        val source = FakeAlbumPlaylistSource()
        source.replace(AlbumPlaylistUiState(trackList = listState))
        val viewModel = AlbumPlaylistViewModel(source)
        runCurrent()

        viewModel.onTrackClick(track(2L))
        runCurrent()

        assertEquals(1, source.togglePlayPauseCalls)
        assertTrue(source.playCalls.isEmpty())
    }

    @Test
    fun `点击其它曲目从该曲起播`() = runTest(dispatcher) {
        val source = FakeAlbumPlaylistSource()
        source.replace(AlbumPlaylistUiState(trackList = listState))
        val viewModel = AlbumPlaylistViewModel(source)
        runCurrent()

        viewModel.onTrackClick(track(1L))
        runCurrent()

        assertEquals(listOf<MusicTrack?>(track(1L)), source.playCalls)
        assertEquals(0, source.togglePlayPauseCalls)
    }

    @Test
    fun `收藏转发曲目id`() = runTest(dispatcher) {
        val source = FakeAlbumPlaylistSource()
        val viewModel = AlbumPlaylistViewModel(source)
        runCurrent()

        viewModel.onFavoriteClick(1L)
        runCurrent()

        assertEquals(listOf(1L), source.favoriteCalls)
    }

    @Test
    fun `拖拽排序转发新顺序`() = runTest(dispatcher) {
        val source = FakeAlbumPlaylistSource()
        val viewModel = AlbumPlaylistViewModel(source)
        runCurrent()

        viewModel.onReorder(listOf(track(2L), track(1L)))
        runCurrent()

        assertEquals(listOf(listOf(2L, 1L)), source.reorderCalls)
    }

    @Test
    fun `长按曲目弹出编辑专辑框`() = runTest(dispatcher) {
        val source = FakeAlbumPlaylistSource()
        val viewModel = AlbumPlaylistViewModel(source)
        runCurrent()
        val target = track(1L)

        viewModel.onEditAlbumRequest(target)
        runCurrent()

        assertEquals(target, viewModel.uiState.value.editAlbumTrack)
    }

    @Test
    fun `确认改名先收起编辑框再改内存并写标签`() = runTest(dispatcher) {
        val source = FakeAlbumPlaylistSource()
        val viewModel = AlbumPlaylistViewModel(source)
        runCurrent()
        viewModel.onEditAlbumRequest(track(1L))
        runCurrent()

        viewModel.onEditAlbumConfirm(track(1L), "新专辑名")
        runCurrent()

        assertNull(viewModel.uiState.value.editAlbumTrack)
        // 先改内存态（false），再写文件标签（true）
        assertEquals(
            listOf(Triple(1L, "新专辑名", false), Triple(1L, "新专辑名", true)),
            source.events,
        )
    }

    @Test
    fun `取消改名只收起编辑框`() = runTest(dispatcher) {
        val source = FakeAlbumPlaylistSource()
        val viewModel = AlbumPlaylistViewModel(source)
        runCurrent()
        viewModel.onEditAlbumRequest(track(1L))
        runCurrent()

        viewModel.onEditAlbumDismiss()
        runCurrent()

        assertNull(viewModel.uiState.value.editAlbumTrack)
        assertTrue(source.events.isEmpty())
    }
}

private class FakeAlbumPlaylistSource : AlbumPlaylistSource {
    val state = MutableStateFlow(AlbumPlaylistUiState())
    val playCalls = mutableListOf<MusicTrack?>()
    var togglePlayPauseCalls = 0
    val favoriteCalls = mutableListOf<Long>()
    val reorderCalls = mutableListOf<List<Long>>()
    // (曲目 id, 专辑名, 是否写文件)
    val events = mutableListOf<Triple<Long, String, Boolean>>()

    fun replace(value: AlbumPlaylistUiState) {
        state.value = value
    }

    override fun snapshot(): AlbumPlaylistUiState = state.value

    override fun observe(): Flow<AlbumPlaylistUiState> = state

    override fun play(startTrack: MusicTrack?) {
        playCalls += startTrack
    }

    override fun togglePlayPause() {
        togglePlayPauseCalls++
    }

    override fun toggleFavorite(trackId: Long) {
        favoriteCalls += trackId
    }

    override suspend fun reorder(ordered: List<MusicTrack>) {
        reorderCalls += ordered.map { it.id }
    }

    override fun applyAlbumName(track: MusicTrack, albumName: String) {
        events += Triple(track.id, albumName, false)
    }

    override suspend fun writeAlbumTag(track: MusicTrack, albumName: String) {
        events += Triple(track.id, albumName, true)
    }
}