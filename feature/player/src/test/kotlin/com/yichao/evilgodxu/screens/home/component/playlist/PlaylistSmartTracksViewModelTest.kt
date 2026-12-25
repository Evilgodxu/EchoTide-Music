package com.yichao.evilgodxu.screens.home.component.playlist

import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.playlist.SmartPlaylistType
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

/** 系统歌单曲目页状态持有者：快照桥接、常听移除确认与行内操作分流 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaylistSmartTracksViewModelTest {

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
        val source = FakePlaylistSmartTracksSource()
        source.replace(PlaylistSmartTracksUiState(type = SmartPlaylistType.FAVORITE, trackList = listState))
        val viewModel = PlaylistSmartTracksViewModel(source)
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals(SmartPlaylistType.FAVORITE, state.type)
        assertEquals(listOf(1L, 2L), state.trackList.tracks.map { it.id })
        assertEquals(2L, state.trackList.activeTrackId)
        assertNull(state.removeTarget)
    }

    @Test
    fun `源快照变化后界面状态同步更新`() = runTest(dispatcher) {
        val source = FakePlaylistSmartTracksSource()
        val viewModel = PlaylistSmartTracksViewModel(source)
        runCurrent()

        source.replace(
            PlaylistSmartTracksUiState(
                type = SmartPlaylistType.RECENT,
                trackList = TrackListUiState(tracks = listOf(track(3L))),
            )
        )
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals(SmartPlaylistType.RECENT, state.type)
        assertEquals(listOf(3L), state.trackList.tracks.map { it.id })
    }

    @Test
    fun `常听长按弹出移除确认`() = runTest(dispatcher) {
        val source = FakePlaylistSmartTracksSource()
        source.replace(PlaylistSmartTracksUiState(type = SmartPlaylistType.RECENT, trackList = listState))
        val viewModel = PlaylistSmartTracksViewModel(source)
        runCurrent()
        val target = track(1L)

        viewModel.onTrackLongClick(target)
        runCurrent()

        assertEquals(target, viewModel.uiState.value.removeTarget)
    }

    @Test
    fun `收藏长按不弹移除确认`() = runTest(dispatcher) {
        val source = FakePlaylistSmartTracksSource()
        source.replace(PlaylistSmartTracksUiState(type = SmartPlaylistType.FAVORITE, trackList = listState))
        val viewModel = PlaylistSmartTracksViewModel(source)
        runCurrent()

        viewModel.onTrackLongClick(track(1L))
        runCurrent()

        assertNull(viewModel.uiState.value.removeTarget)
    }

    @Test
    fun `确认移除收起确认框并转发移除`() = runTest(dispatcher) {
        val source = FakePlaylistSmartTracksSource()
        source.replace(PlaylistSmartTracksUiState(type = SmartPlaylistType.RECENT, trackList = listState))
        val viewModel = PlaylistSmartTracksViewModel(source)
        runCurrent()
        viewModel.onTrackLongClick(track(1L))
        runCurrent()

        viewModel.onRemoveConfirm(track(1L))
        runCurrent()

        assertNull(viewModel.uiState.value.removeTarget)
        assertEquals(listOf(1L), source.removeCalls)
    }

    @Test
    fun `取消移除只收起确认框`() = runTest(dispatcher) {
        val source = FakePlaylistSmartTracksSource()
        source.replace(PlaylistSmartTracksUiState(type = SmartPlaylistType.RECENT, trackList = listState))
        val viewModel = PlaylistSmartTracksViewModel(source)
        runCurrent()
        viewModel.onTrackLongClick(track(1L))
        runCurrent()

        viewModel.onRemoveDismiss()
        runCurrent()

        assertNull(viewModel.uiState.value.removeTarget)
        assertTrue(source.removeCalls.isEmpty())
    }

    @Test
    fun `播放全部从首曲起播`() = runTest(dispatcher) {
        val source = FakePlaylistSmartTracksSource()
        source.replace(PlaylistSmartTracksUiState(type = SmartPlaylistType.FAVORITE, trackList = listState))
        val viewModel = PlaylistSmartTracksViewModel(source)
        runCurrent()

        viewModel.onPlayAll()
        runCurrent()

        assertEquals(listOf<MusicTrack?>(null), source.playCalls)
    }

    @Test
    fun `点击当前曲目切播放暂停`() = runTest(dispatcher) {
        val source = FakePlaylistSmartTracksSource()
        source.replace(PlaylistSmartTracksUiState(type = SmartPlaylistType.FAVORITE, trackList = listState))
        val viewModel = PlaylistSmartTracksViewModel(source)
        runCurrent()

        viewModel.onTrackClick(track(2L))
        runCurrent()

        assertEquals(1, source.togglePlayPauseCalls)
        assertTrue(source.playCalls.isEmpty())
    }

    @Test
    fun `点击其它曲目从该曲起播`() = runTest(dispatcher) {
        val source = FakePlaylistSmartTracksSource()
        source.replace(PlaylistSmartTracksUiState(type = SmartPlaylistType.FAVORITE, trackList = listState))
        val viewModel = PlaylistSmartTracksViewModel(source)
        runCurrent()

        viewModel.onTrackClick(track(1L))
        runCurrent()

        assertEquals(listOf<MusicTrack?>(track(1L)), source.playCalls)
        assertEquals(0, source.togglePlayPauseCalls)
    }

    @Test
    fun `收藏转发曲目id`() = runTest(dispatcher) {
        val source = FakePlaylistSmartTracksSource()
        val viewModel = PlaylistSmartTracksViewModel(source)
        runCurrent()

        viewModel.onFavoriteClick(1L)
        runCurrent()

        assertEquals(listOf(1L), source.favoriteCalls)
    }

    @Test
    fun `收藏页拖拽排序转发新顺序`() = runTest(dispatcher) {
        val source = FakePlaylistSmartTracksSource()
        source.replace(PlaylistSmartTracksUiState(type = SmartPlaylistType.FAVORITE, trackList = listState))
        val viewModel = PlaylistSmartTracksViewModel(source)
        runCurrent()

        viewModel.onReorder(listOf(track(2L), track(1L)))
        runCurrent()

        assertEquals(listOf(listOf(2L, 1L)), source.reorderCalls)
    }

    @Test
    fun `常听页忽略拖拽排序`() = runTest(dispatcher) {
        val source = FakePlaylistSmartTracksSource()
        source.replace(PlaylistSmartTracksUiState(type = SmartPlaylistType.RECENT, trackList = listState))
        val viewModel = PlaylistSmartTracksViewModel(source)
        runCurrent()

        viewModel.onReorder(listOf(track(2L), track(1L)))
        runCurrent()

        assertTrue(source.reorderCalls.isEmpty())
    }
}

private class FakePlaylistSmartTracksSource : PlaylistSmartTracksSource {
    val state = MutableStateFlow(PlaylistSmartTracksUiState())
    val reorderCalls = mutableListOf<List<Long>>()
    val removeCalls = mutableListOf<Long>()
    val playCalls = mutableListOf<MusicTrack?>()
    var togglePlayPauseCalls = 0
    val favoriteCalls = mutableListOf<Long>()

    fun replace(value: PlaylistSmartTracksUiState) {
        state.value = value
    }

    override fun snapshot(): PlaylistSmartTracksUiState = state.value

    override fun observe(): Flow<PlaylistSmartTracksUiState> = state

    override suspend fun reorder(ordered: List<MusicTrack>) {
        reorderCalls += ordered.map { it.id }
    }

    override fun removeFromRecent(trackId: Long) {
        removeCalls += trackId
    }

    override fun play(startTrack: MusicTrack?) {
        playCalls += startTrack
    }

    override fun togglePlayPause() {
        togglePlayPauseCalls++
    }

    override fun toggleFavorite(trackId: Long) {
        favoriteCalls += trackId
    }
}