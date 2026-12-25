package com.yichao.evilgodxu.screens.home.component.playlist

import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.playlist.PlaylistGroup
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
import org.junit.Before
import org.junit.Test

/** 专辑/歌手分组页状态持有者：快照桥接 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaylistGroupsViewModelTest {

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

    @Test
    fun `初始状态取源当前快照`() = runTest(dispatcher) {
        val group = PlaylistGroup(key = "album:1", name = "专辑A", trackIds = listOf(1L))
        val cover = track(1L)
        val source = FakePlaylistGroupsSource()
        source.replace(
            PlaylistGroupsUiState(
                type = SmartPlaylistType.ALBUM,
                groups = listOf(group),
                covers = mapOf(group.key to cover),
            )
        )

        val viewModel = PlaylistGroupsViewModel(source)
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals(SmartPlaylistType.ALBUM, state.type)
        assertEquals(listOf(group), state.groups)
        assertEquals(cover, state.covers[group.key])
    }

    @Test
    fun `源快照变化后界面状态同步更新`() = runTest(dispatcher) {
        val source = FakePlaylistGroupsSource()
        val viewModel = PlaylistGroupsViewModel(source)
        runCurrent()

        val group = PlaylistGroup(key = "artist:甲", name = "甲", trackIds = listOf(2L))
        source.replace(
            PlaylistGroupsUiState(
                type = SmartPlaylistType.ARTIST,
                groups = listOf(group),
                covers = mapOf(group.key to null),
            )
        )
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals(SmartPlaylistType.ARTIST, state.type)
        assertEquals(listOf(group), state.groups)
        assertEquals(null, state.covers[group.key])
    }
}

private class FakePlaylistGroupsSource : PlaylistGroupsSource {
    val state = MutableStateFlow(PlaylistGroupsUiState())

    fun replace(value: PlaylistGroupsUiState) {
        state.value = value
    }

    override fun snapshot(): PlaylistGroupsUiState = state.value

    override fun observe(): Flow<PlaylistGroupsUiState> = state
}