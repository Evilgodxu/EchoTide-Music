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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 自定义歌单页状态持有者：快照桥接、弹窗交互态与增删排序播放分流 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaylistTracksViewModelTest {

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
        tracks = listOf(track(1L), track(2L), track(3L)),
        activeTrackId = 2L,
        isPlaying = true,
        likedIds = setOf(1L),
    )

    @Test
    fun `初始状态取源当前快照`() = runTest(dispatcher) {
        val source = FakePlaylistTracksSource()
        source.replace(
            PlaylistTracksUiState(
                playlistId = 7L,
                playlistName = "我的歌单",
                trackList = listState,
                libraryTracks = listOf(track(4L)),
                existingTrackIds = setOf(1L, 2L, 3L),
            )
        )
        val viewModel = PlaylistTracksViewModel(source)
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals("我的歌单", state.playlistName)
        assertEquals(listOf(1L, 2L, 3L), state.trackList.tracks.map { it.id })
        assertEquals(2L, state.trackList.activeTrackId)
        assertTrue(state.trackList.isPlaying)
        assertFalse(state.pickerVisible)
        assertNull(state.removeTarget)
    }

    @Test
    fun `源快照变化后界面状态同步更新`() = runTest(dispatcher) {
        val source = FakePlaylistTracksSource()
        val viewModel = PlaylistTracksViewModel(source)
        runCurrent()

        source.replace(
            PlaylistTracksUiState(
                playlistId = 7L,
                playlistName = "新名字",
                trackList = TrackListUiState(tracks = listOf(track(3L))),
            )
        )
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals("新名字", state.playlistName)
        assertEquals(listOf(3L), state.trackList.tracks.map { it.id })
    }

    @Test
    fun `点击添加歌曲打开选歌弹窗`() = runTest(dispatcher) {
        val source = FakePlaylistTracksSource()
        val viewModel = PlaylistTracksViewModel(source)
        runCurrent()

        viewModel.onAddSongsClick()
        runCurrent()

        assertTrue(viewModel.uiState.value.pickerVisible)
    }

    @Test
    fun `确认选歌收起弹窗并转发曲目id`() = runTest(dispatcher) {
        val source = FakePlaylistTracksSource()
        val viewModel = PlaylistTracksViewModel(source)
        runCurrent()
        viewModel.onAddSongsClick()
        runCurrent()

        viewModel.onPickerConfirm(listOf(4L, 5L))
        runCurrent()

        assertFalse(viewModel.uiState.value.pickerVisible)
        assertEquals(listOf(listOf(4L, 5L)), source.addCalls)
    }

    @Test
    fun `确认选歌为空不转发`() = runTest(dispatcher) {
        val source = FakePlaylistTracksSource()
        val viewModel = PlaylistTracksViewModel(source)
        runCurrent()
        viewModel.onAddSongsClick()
        runCurrent()

        viewModel.onPickerConfirm(emptyList())
        runCurrent()

        assertFalse(viewModel.uiState.value.pickerVisible)
        assertTrue(source.addCalls.isEmpty())
    }

    @Test
    fun `取消选歌只收起弹窗`() = runTest(dispatcher) {
        val source = FakePlaylistTracksSource()
        val viewModel = PlaylistTracksViewModel(source)
        runCurrent()
        viewModel.onAddSongsClick()
        runCurrent()

        viewModel.onPickerDismiss()
        runCurrent()

        assertFalse(viewModel.uiState.value.pickerVisible)
        assertTrue(source.addCalls.isEmpty())
    }

    @Test
    fun `长按曲目弹出移除确认`() = runTest(dispatcher) {
        val source = FakePlaylistTracksSource()
        val viewModel = PlaylistTracksViewModel(source)
        runCurrent()
        val target = track(1L)

        viewModel.onTrackLongClick(target)
        runCurrent()

        assertEquals(target, viewModel.uiState.value.removeTarget)
    }

    @Test
    fun `确认移除收起确认框并转发曲目id`() = runTest(dispatcher) {
        val source = FakePlaylistTracksSource()
        val viewModel = PlaylistTracksViewModel(source)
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
        val source = FakePlaylistTracksSource()
        val viewModel = PlaylistTracksViewModel(source)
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
        val source = FakePlaylistTracksSource()
        source.replace(PlaylistTracksUiState(trackList = listState))
        val viewModel = PlaylistTracksViewModel(source)
        runCurrent()

        viewModel.onPlayAll()
        runCurrent()

        assertEquals(listOf<MusicTrack?>(null), source.playCalls)
    }

    @Test
    fun `点击当前曲目切播放暂停`() = runTest(dispatcher) {
        val source = FakePlaylistTracksSource()
        source.replace(PlaylistTracksUiState(trackList = listState))
        val viewModel = PlaylistTracksViewModel(source)
        runCurrent()

        viewModel.onTrackClick(track(2L))
        runCurrent()

        assertEquals(1, source.togglePlayPauseCalls)
        assertTrue(source.playCalls.isEmpty())
    }

    @Test
    fun `点击其它曲目从该曲起播`() = runTest(dispatcher) {
        val source = FakePlaylistTracksSource()
        source.replace(PlaylistTracksUiState(trackList = listState))
        val viewModel = PlaylistTracksViewModel(source)
        runCurrent()

        viewModel.onTrackClick(track(3L))
        runCurrent()

        assertEquals(listOf<MusicTrack?>(track(3L)), source.playCalls)
        assertEquals(0, source.togglePlayPauseCalls)
    }

    @Test
    fun `收藏转发曲目id`() = runTest(dispatcher) {
        val source = FakePlaylistTracksSource()
        val viewModel = PlaylistTracksViewModel(source)
        runCurrent()

        viewModel.onFavoriteClick(2L)
        runCurrent()

        assertEquals(listOf(2L), source.favoriteCalls)
    }

    @Test
    fun `拖拽排序转发新顺序`() = runTest(dispatcher) {
        val source = FakePlaylistTracksSource()
        val viewModel = PlaylistTracksViewModel(source)
        runCurrent()
        val ordered = listOf(track(2L), track(1L), track(3L))

        viewModel.onReorder(ordered)
        runCurrent()

        assertEquals(listOf(listOf(2L, 1L, 3L)), source.reorderCalls)
    }
}

private class FakePlaylistTracksSource : PlaylistTracksSource {
    val state = MutableStateFlow(PlaylistTracksUiState())
    val addCalls = mutableListOf<List<Long>>()
    val removeCalls = mutableListOf<Long>()
    val reorderCalls = mutableListOf<List<Long>>()
    val playCalls = mutableListOf<MusicTrack?>()
    var togglePlayPauseCalls = 0
    val favoriteCalls = mutableListOf<Long>()

    fun replace(value: PlaylistTracksUiState) {
        state.value = value
    }

    override fun snapshot(): PlaylistTracksUiState = state.value

    override fun observe(): Flow<PlaylistTracksUiState> = state

    override suspend fun addTracks(ids: List<Long>) {
        addCalls += ids
    }

    override suspend fun removeTrack(trackId: Long) {
        removeCalls += trackId
    }

    override suspend fun reorder(ordered: List<MusicTrack>) {
        reorderCalls += ordered.map { it.id }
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