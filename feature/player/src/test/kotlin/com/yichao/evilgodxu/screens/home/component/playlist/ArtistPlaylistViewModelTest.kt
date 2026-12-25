package com.yichao.evilgodxu.screens.home.component.playlist

import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.playlist.PlaylistGroup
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

/** 歌手页状态持有者：快照桥接与行内操作分流 */
@OptIn(ExperimentalCoroutinesApi::class)
class ArtistPlaylistViewModelTest {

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
        val albums = listOf(PlaylistGroup(key = "album:1", name = "专辑A", trackIds = listOf(1L)))
        val source = FakeArtistPlaylistSource()
        source.replace(
            ArtistPlaylistUiState(
                title = "歌手甲",
                headerTrack = track(1L),
                trackList = listState,
                albums = albums,
                libraryById = mapOf(1L to track(1L)),
            )
        )
        val viewModel = ArtistPlaylistViewModel(source)
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals("歌手甲", state.title)
        assertEquals(1L, state.headerTrack?.id)
        assertEquals(listOf(1L, 2L), state.trackList.tracks.map { it.id })
        assertEquals(albums, state.albums)
        assertEquals(1L, state.libraryById[1L]?.id)
    }

    @Test
    fun `源快照变化后界面状态同步更新`() = runTest(dispatcher) {
        val source = FakeArtistPlaylistSource()
        val viewModel = ArtistPlaylistViewModel(source)
        runCurrent()

        source.replace(
            ArtistPlaylistUiState(
                title = "歌手乙",
                headerTrack = track(3L),
                trackList = TrackListUiState(tracks = listOf(track(3L))),
            )
        )
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals("歌手乙", state.title)
        assertEquals(3L, state.headerTrack?.id)
        assertEquals(listOf(3L), state.trackList.tracks.map { it.id })
    }

    @Test
    fun `播放全部从首曲起播`() = runTest(dispatcher) {
        val source = FakeArtistPlaylistSource()
        source.replace(ArtistPlaylistUiState(trackList = listState))
        val viewModel = ArtistPlaylistViewModel(source)
        runCurrent()

        viewModel.onPlayAll()
        runCurrent()

        assertEquals(listOf<MusicTrack?>(null), source.playCalls)
    }

    @Test
    fun `点击当前曲目切播放暂停`() = runTest(dispatcher) {
        val source = FakeArtistPlaylistSource()
        source.replace(ArtistPlaylistUiState(trackList = listState))
        val viewModel = ArtistPlaylistViewModel(source)
        runCurrent()

        viewModel.onTrackClick(track(2L))
        runCurrent()

        assertEquals(1, source.togglePlayPauseCalls)
        assertTrue(source.playCalls.isEmpty())
    }

    @Test
    fun `点击其它曲目从该曲起播`() = runTest(dispatcher) {
        val source = FakeArtistPlaylistSource()
        source.replace(ArtistPlaylistUiState(trackList = listState))
        val viewModel = ArtistPlaylistViewModel(source)
        runCurrent()

        viewModel.onTrackClick(track(1L))
        runCurrent()

        assertEquals(listOf<MusicTrack?>(track(1L)), source.playCalls)
        assertEquals(0, source.togglePlayPauseCalls)
    }

    @Test
    fun `收藏转发曲目id`() = runTest(dispatcher) {
        val source = FakeArtistPlaylistSource()
        val viewModel = ArtistPlaylistViewModel(source)
        runCurrent()

        viewModel.onFavoriteClick(1L)
        runCurrent()

        assertEquals(listOf(1L), source.favoriteCalls)
    }

    @Test
    fun `拖拽排序转发新顺序`() = runTest(dispatcher) {
        val source = FakeArtistPlaylistSource()
        val viewModel = ArtistPlaylistViewModel(source)
        runCurrent()

        viewModel.onReorder(listOf(track(2L), track(1L)))
        runCurrent()

        assertEquals(listOf(listOf(2L, 1L)), source.reorderCalls)
    }
}

private class FakeArtistPlaylistSource : ArtistPlaylistSource {
    val state = MutableStateFlow(ArtistPlaylistUiState())
    val playCalls = mutableListOf<MusicTrack?>()
    var togglePlayPauseCalls = 0
    val favoriteCalls = mutableListOf<Long>()
    val reorderCalls = mutableListOf<List<Long>>()

    fun replace(value: ArtistPlaylistUiState) {
        state.value = value
    }

    override fun snapshot(): ArtistPlaylistUiState = state.value

    override fun observe(): Flow<ArtistPlaylistUiState> = state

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
}