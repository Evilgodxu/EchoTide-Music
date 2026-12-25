package com.yichao.evilgodxu.screens.home.component.playlist

import android.content.Context
import com.yichao.evilgodxu.data.music.metadata.MetadataEnricher
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.playback.queue.switchToPlaylistQueue
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.data.music.playback.state.togglePlayPause
import com.yichao.evilgodxu.data.playlist.FavoriteOrderStore
import com.yichao.evilgodxu.data.playlist.PlaylistSource
import com.yichao.evilgodxu.data.playlist.SmartPlaylistType
import com.yichao.evilgodxu.data.playlist.resolveSourceTracks
import com.yichao.evilgodxu.ui.component.observeSnapshot
import kotlinx.coroutines.flow.Flow

// 播放状态仍是 Compose 快照态，收藏顺序已改 StateFlow，由 observeSnapshot 合并两种来源；label 由 Host 从资源取
internal class PlaybackPlaylistSmartTracksSource(
    private val playbackState: MusicPlaybackState,
    private val context: Context,
    private val favoriteOrderStore: FavoriteOrderStore,
    private val metadataEnricher: MetadataEnricher,
    private val type: SmartPlaylistType,
    private val label: String,
) : PlaylistSmartTracksSource {

    private val sourceKey = "smart:${type.name}"

    private fun playlistSource(): PlaylistSource = PlaylistSource(sourceKey, label)

    override fun snapshot(): PlaylistSmartTracksUiState {
        val library = playbackState.libraryTracks
        val likedIds = playbackState.likedIds
        val recentPlayedIds = playbackState.recentPlayedIds
        val favoriteOrder = favoriteOrderStore.order
        val source = playlistSource()
        val tracks = resolveSourceTracks(
            all = library,
            playlists = emptyList(),
            likedIds = likedIds,
            recentPlayedIds = recentPlayedIds,
            source = source,
            albumOrders = emptyMap(),
            artistOrders = emptyMap(),
            favoriteOrder = favoriteOrder,
        )
        return PlaylistSmartTracksUiState(
            type = type,
            trackList = TrackListUiState(
                tracks = tracks,
                activeTrackId = playbackState.currentTrack?.id,
                isPlaying = playbackState.isPlaying,
                likedIds = likedIds,
            ),
        )
    }

    override fun observe(): Flow<PlaylistSmartTracksUiState> =
        observeSnapshot(playbackState.stateFlow, favoriteOrderStore.state, playbackState.recentPlayedStore.state) { snapshot() }

    override suspend fun reorder(ordered: List<MusicTrack>) {
        // 与当前过滤来源一致时实时同步播放结果顺序
        if (playbackState.queueFilter?.key == sourceKey) playbackState.reorderPlaylist(ordered)
        favoriteOrderStore.setOrder(ordered.map { it.id })
    }

    override fun removeFromRecent(trackId: Long) {
        playbackState.removeFromRecentPlayed(trackId)
    }

    override fun play(startTrack: MusicTrack?) {
        val tracks = snapshot().trackList.tracks
        if (tracks.isEmpty()) return
        val start = startTrack?.takeIf { track -> tracks.any { it.id == track.id } } ?: tracks.first()
        switchToPlaylistQueue(
            context = context,
            state = playbackState,
            tracks = tracks,
            source = playlistSource(),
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