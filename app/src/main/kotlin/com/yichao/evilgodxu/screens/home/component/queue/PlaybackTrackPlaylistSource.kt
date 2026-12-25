package com.yichao.evilgodxu.screens.home.component.queue

import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.data.playlist.PlaylistStore
import com.yichao.evilgodxu.ui.component.observeSnapshot
import kotlinx.coroutines.flow.Flow

// 曲库仍是 Compose 快照态，歌单存储已改 StateFlow，由 observeSnapshot 合并两种来源
internal class PlaybackTrackPlaylistSource(
    private val playbackState: MusicPlaybackState,
    private val playlistStore: PlaylistStore,
    private val track: MusicTrack,
) : TrackPlaylistSource {

    override fun snapshot(): TrackPlaylistDialogUiState {
        // 按 id 查表取封面，避免逐行扫全库
        val libraryById = playbackState.libraryTracks.associateBy { it.id }
        return TrackPlaylistDialogUiState(
            playlists = playlistStore.playlists.map { playlist ->
                TrackPlaylistMembership(
                    playlist = playlist,
                    isMember = track.id in playlist.trackIds,
                    count = playlist.trackIds.size,
                    coverTrack = playlist.trackIds.firstOrNull()?.let { libraryById[it] },
                )
            },
        )
    }

    override fun observe(): Flow<TrackPlaylistDialogUiState> =
        observeSnapshot(playbackState.stateFlow, playlistStore.state) { snapshot() }

    override suspend fun setMember(playlistId: Long, member: Boolean) {
        if (member) {
            playlistStore.addTracks(playlistId, listOf(track.id))
        } else {
            playlistStore.removeTracks(playlistId, listOf(track.id))
        }
    }
}