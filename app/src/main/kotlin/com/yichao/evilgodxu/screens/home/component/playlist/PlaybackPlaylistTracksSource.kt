package com.yichao.evilgodxu.screens.home.component.playlist

import android.content.Context
import com.yichao.evilgodxu.data.music.metadata.MetadataEnricher
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.playback.queue.switchToPlaylistQueue
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.data.music.playback.state.togglePlayPause
import com.yichao.evilgodxu.data.playlist.Playlist
import com.yichao.evilgodxu.data.playlist.PlaylistSource
import com.yichao.evilgodxu.data.playlist.PlaylistStore
import com.yichao.evilgodxu.data.playlist.resolveTracks
import com.yichao.evilgodxu.ui.component.observeSnapshot
import kotlinx.coroutines.flow.Flow

// 播放状态仍是 Compose 快照态，歌单存储已改 StateFlow，由 observeSnapshot 合并两种来源
internal class PlaybackPlaylistTracksSource(
    private val playbackState: MusicPlaybackState,
    private val context: Context,
    private val playlistStore: PlaylistStore,
    private val metadataEnricher: MetadataEnricher,
    // 歌单被删后仍按进入时的快照展示，与原先页面回退口径一致
    private val initialPlaylist: Playlist,
) : PlaylistTracksSource {

    private val sourceKey = "custom:${initialPlaylist.id}"

    private fun currentPlaylist(): Playlist =
        playlistStore.playlists.find { it.id == initialPlaylist.id } ?: initialPlaylist

    private fun playlistSource(playlist: Playlist): PlaylistSource = PlaylistSource(sourceKey, playlist.name)

    override fun snapshot(): PlaylistTracksUiState {
        val library = playbackState.libraryTracks
        val playlist = currentPlaylist()
        return PlaylistTracksUiState(
            playlistId = playlist.id,
            playlistName = playlist.name,
            trackList = TrackListUiState(
                tracks = resolveTracks(library, playlist.trackIds),
                activeTrackId = playbackState.currentTrack?.id,
                isPlaying = playbackState.isPlaying,
                likedIds = playbackState.likedIds,
            ),
            libraryTracks = library,
            existingTrackIds = playlist.trackIds.toSet(),
        )
    }

    override fun observe(): Flow<PlaylistTracksUiState> = observeSnapshot(playbackState.stateFlow, playlistStore.state) { snapshot() }

    override suspend fun addTracks(ids: List<Long>) {
        playlistStore.addTracks(initialPlaylist.id, ids)
    }

    override suspend fun removeTrack(trackId: Long) {
        playlistStore.removeTracks(initialPlaylist.id, listOf(trackId))
    }

    override suspend fun reorder(ordered: List<MusicTrack>) {
        // 与当前过滤来源一致时实时同步播放结果顺序
        if (playbackState.queueFilter?.key == sourceKey) playbackState.reorderPlaylist(ordered)
        playlistStore.setTrackOrder(initialPlaylist.id, ordered.map { it.id })
    }

    override fun play(startTrack: MusicTrack?) {
        val state = snapshot()
        val tracks = state.trackList.tracks
        if (tracks.isEmpty()) return
        val start = startTrack?.takeIf { track -> tracks.any { it.id == track.id } } ?: tracks.first()
        switchToPlaylistQueue(
            context = context,
            state = playbackState,
            tracks = tracks,
            source = playlistSource(currentPlaylist()),
            metadataEnricher = metadataEnricher,
            startTrackId = start.id,
            autoPlay = true,
        )
    }

    override fun togglePlayPause() {
        togglePlayPause(playbackState)
    }

    override fun toggleFavorite(trackId: Long) {
        playbackState.toggleFavorite(trackId)
    }
}