package com.yichao.evilgodxu.screens.home.component.playlist

import android.content.Context
import com.yichao.evilgodxu.data.music.metadata.MetadataEnricher
import com.yichao.evilgodxu.data.music.metadata.MusicMetadataWriter
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.playback.queue.switchToPlaylistQueue
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.data.music.playback.state.togglePlayPause
import com.yichao.evilgodxu.data.playlist.AlbumOrderStore
import com.yichao.evilgodxu.data.playlist.PlaylistGroup
import com.yichao.evilgodxu.data.playlist.PlaylistSource
import com.yichao.evilgodxu.data.playlist.applySavedTrackOrder
import com.yichao.evilgodxu.ui.component.observeSnapshot
import kotlinx.coroutines.flow.Flow

// 曲库仍是 Compose 快照态，专辑顺序已改 StateFlow，由 observeSnapshot 合并两种来源
internal class PlaybackAlbumPlaylistSource(
    private val playbackState: MusicPlaybackState,
    private val context: Context,
    private val albumOrderStore: AlbumOrderStore,
    private val metadataEnricher: MetadataEnricher,
    private val group: PlaylistGroup,
) : AlbumPlaylistSource {

    private fun playlistSource(): PlaylistSource = PlaylistSource(group.key, group.name)

    override fun snapshot(): AlbumPlaylistUiState {
        val library = playbackState.libraryTracks
        // 按 albumId 实时筛曲目，改名即离开本页
        val albumId = group.key.removePrefix("album:").toLongOrNull()
        val tracks = if (albumId == null) emptyList() else library.filter { it.albumId == albumId }
        // 顺序＝曲库顺序套存档，头图/背景/列表同源
        val savedOrder = albumOrderStore.orders[group.key].orEmpty()
        val orderedTracks = applySavedTrackOrder(tracks, savedOrder)
        // 头图取正在播放那首（须在本专辑内），否则首曲
        val playingId = playbackState.currentTrack
            ?.takeIf { current -> orderedTracks.any { it.id == current.id } }
            ?.id
        val displayTrack = orderedTracks.firstOrNull { it.id == playingId } ?: orderedTracks.firstOrNull()
        return AlbumPlaylistUiState(
            title = group.name,
            displayTrack = displayTrack,
            trackList = TrackListUiState(
                tracks = orderedTracks,
                activeTrackId = playbackState.currentTrack?.id,
                isPlaying = playbackState.isPlaying,
                likedIds = playbackState.likedIds,
            ),
        )
    }

    override fun observe(): Flow<AlbumPlaylistUiState> = observeSnapshot(playbackState.stateFlow, albumOrderStore.state) { snapshot() }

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

    override suspend fun reorder(ordered: List<MusicTrack>) {
        // 与当前过滤来源一致时实时同步播放结果顺序
        if (playbackState.queueFilter?.key == group.key) playbackState.reorderPlaylist(ordered)
        albumOrderStore.setOrder(group.key, ordered.map { it.id })
    }

    override fun applyAlbumName(track: MusicTrack, albumName: String) {
        playbackState.updateTrack(track.copy(albumName = albumName))
    }

    override suspend fun writeAlbumTag(track: MusicTrack, albumName: String) {
        MusicMetadataWriter.writeAlbum(context, track, albumName)
    }
}