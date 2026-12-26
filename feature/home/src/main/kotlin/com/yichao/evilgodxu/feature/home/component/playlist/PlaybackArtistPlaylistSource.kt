package com.yichao.evilgodxu.feature.home.component.playlist

import android.content.Context
import com.yichao.evilgodxu.core.data.metadata.MetadataEnricher
import com.yichao.evilgodxu.core.data.playback.queue.switchToPlaylistQueue
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.playback.state.togglePlayPause
import com.yichao.evilgodxu.core.data.playlist.ArtistOrderStore
import com.yichao.evilgodxu.core.data.playlist.PlaylistSource
import com.yichao.evilgodxu.core.data.playlist.albumGroups
import com.yichao.evilgodxu.core.data.playlist.applySavedTrackOrder
import com.yichao.evilgodxu.core.data.playlist.resolveTracks
import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.core.model.PlaylistGroup
import com.yichao.evilgodxu.core.ui.observeSnapshot
import kotlinx.coroutines.flow.Flow

// 曲库仍是 Compose 快照态，歌手顺序已改 StateFlow，由 observeSnapshot 合并两种来源；未知专辑名由 Host 从资源取
internal class PlaybackArtistPlaylistSource(
    private val playbackState: MusicPlaybackState,
    private val context: Context,
    private val artistOrderStore: ArtistOrderStore,
    private val metadataEnricher: MetadataEnricher,
    private val group: PlaylistGroup,
    private val unknownAlbum: String,
) : ArtistPlaylistSource {

    private fun playlistSource(): PlaylistSource = PlaylistSource(group.key, group.name)

    override fun snapshot(): ArtistPlaylistUiState {
        val library = playbackState.libraryTracks
        // 按分组 trackIds 解析，避免多歌手曲目被过滤
        val tracks = resolveTracks(library, group.trackIds)
        // 顺序＝曲库顺序套存档，头图/背景/列表同源
        val savedOrder = artistOrderStore.orders[group.name].orEmpty()
        val orderedTracks = applySavedTrackOrder(tracks, savedOrder)
        return ArtistPlaylistUiState(
            title = group.name,
            headerTrack = orderedTracks.firstOrNull(),
            trackList = TrackListUiState(
                tracks = orderedTracks,
                activeTrackId = playbackState.currentTrack?.id,
                isPlaying = playbackState.isPlaying,
                likedIds = playbackState.likedIds,
            ),
            albums = albumGroups(tracks, unknownAlbum),
            libraryById = library.associateBy { it.id },
        )
    }

    override fun observe(): Flow<ArtistPlaylistUiState> = observeSnapshot(playbackState.stateFlow, artistOrderStore.state) { snapshot() }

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
        artistOrderStore.setOrder(group.name, ordered.map { it.id })
    }
}
