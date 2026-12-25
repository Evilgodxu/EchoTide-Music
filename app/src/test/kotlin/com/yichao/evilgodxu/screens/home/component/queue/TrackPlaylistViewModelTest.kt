package com.yichao.evilgodxu.screens.home.component.queue

import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.playlist.Playlist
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
import org.junit.Before
import org.junit.Test

/** 歌单归属弹窗状态持有者：快照桥接与归属切换分流 */
@OptIn(ExperimentalCoroutinesApi::class)
class TrackPlaylistViewModelTest {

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

    private fun playlist(id: Long) = Playlist(id = id, name = "歌单$id", trackIds = listOf(1L), createdAt = 0L)

    @Test
    fun `初始状态取源当前快照`() = runTest(dispatcher) {
        val source = FakeTrackPlaylistSource()
        source.replace(
            TrackPlaylistDialogUiState(
                playlists = listOf(
                    TrackPlaylistMembership(playlist(1L), isMember = true, count = 3, coverTrack = track(1L)),
                    TrackPlaylistMembership(playlist(2L), isMember = false, count = 0, coverTrack = null),
                )
            )
        )
        val viewModel = TrackPlaylistViewModel(source)
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals(listOf(1L, 2L), state.playlists.map { it.playlist.id })
        assertEquals(listOf(true, false), state.playlists.map { it.isMember })
        assertEquals(listOf(3, 0), state.playlists.map { it.count })
    }

    @Test
    fun `源快照变化后归属同步更新`() = runTest(dispatcher) {
        val source = FakeTrackPlaylistSource()
        val viewModel = TrackPlaylistViewModel(source)
        runCurrent()

        source.replace(
            TrackPlaylistDialogUiState(
                playlists = listOf(TrackPlaylistMembership(playlist(1L), isMember = true, count = 1, coverTrack = null))
            )
        )
        runCurrent()

        assertEquals(listOf(1L), viewModel.uiState.value.playlists.map { it.playlist.id })
        assertEquals(1, viewModel.uiState.value.playlists.first().count)
    }

    @Test
    fun `点击未加入的歌单加入曲目`() = runTest(dispatcher) {
        val source = FakeTrackPlaylistSource()
        val viewModel = TrackPlaylistViewModel(source)
        runCurrent()

        viewModel.onMembershipClick(playlist(2L), isMember = false)
        runCurrent()

        assertEquals(listOf(2L to true), source.setMemberCalls)
    }

    @Test
    fun `点击已加入的歌单移出曲目`() = runTest(dispatcher) {
        val source = FakeTrackPlaylistSource()
        val viewModel = TrackPlaylistViewModel(source)
        runCurrent()

        viewModel.onMembershipClick(playlist(1L), isMember = true)
        runCurrent()

        assertEquals(listOf(1L to false), source.setMemberCalls)
    }
}

private class FakeTrackPlaylistSource : TrackPlaylistSource {
    val state = MutableStateFlow(TrackPlaylistDialogUiState())
    // (歌单 id, 是否加入)
    val setMemberCalls = mutableListOf<Pair<Long, Boolean>>()

    fun replace(value: TrackPlaylistDialogUiState) {
        state.value = value
    }

    override fun snapshot(): TrackPlaylistDialogUiState = state.value

    override fun observe(): Flow<TrackPlaylistDialogUiState> = state

    override suspend fun setMember(playlistId: Long, member: Boolean) {
        setMemberCalls += playlistId to member
    }
}