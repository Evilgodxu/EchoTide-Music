package com.yichao.evilgodxu.screens.home.component.playlist

import android.content.Context
import com.yichao.evilgodxu.feature.player.R
import com.yichao.evilgodxu.core.data.R as DataR
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.data.playlist.Playlist
import com.yichao.evilgodxu.data.playlist.PlaylistGroup
import com.yichao.evilgodxu.data.playlist.PlaylistStore
import com.yichao.evilgodxu.data.playlist.albumGroups
import com.yichao.evilgodxu.data.playlist.artistGroup
import com.yichao.evilgodxu.data.playlist.artistGroups
import com.yichao.evilgodxu.data.playlist.distinctAlbumCount
import com.yichao.evilgodxu.data.playlist.distinctArtistCount
import com.yichao.evilgodxu.data.playlist.smartTrackCount
import com.yichao.evilgodxu.ui.common.observeSnapshot
import kotlinx.coroutines.flow.Flow

// 曲库仍是 Compose 快照态，歌单存储已改 StateFlow，由 observeSnapshot 合并两种来源
internal class PlaybackPlaylistPanelSource(
    private val playbackState: MusicPlaybackState,
    private val context: Context,
    private val playlistStore: PlaylistStore,
) : PlaylistPanelSource {

    override fun snapshot(): PlaylistPanelUiState {
        val allTracks = playbackState.libraryTracks
        val recentIds = playbackState.recentPlayedIds
        val likedIds = playbackState.likedIds
        val playlists = playlistStore.playlists
        // 面板常驻合成树，分组与计数只在这里算一次，避免重扫全库持续卡顿
        val counts = SmartPlaylistCounts(
            recent = smartTrackCount(allTracks, recentIds),
            favorite = smartTrackCount(allTracks, likedIds),
            album = distinctAlbumCount(allTracks),
            artist = distinctArtistCount(allTracks),
        )
        // 按 id 查表取封面，避免逐行扫全库
        val libraryById = allTracks.associateBy { it.id }
        // 入口封面取类目首曲，不用播放队列首曲
        val firstAlbumCover = albumGroups(allTracks, context.getString(R.string.playlist_unknown_album))
            .firstOrNull()?.trackIds?.firstOrNull()?.let { libraryById[it] }
        val firstArtistCover = artistGroups(allTracks, context.getString(DataR.string.music_scanner_unknown_artist))
            .firstOrNull()?.trackIds?.firstOrNull()?.let { libraryById[it] }
        return PlaylistPanelUiState(
            counts = counts,
            firstAlbumCover = firstAlbumCover,
            firstArtistCover = firstArtistCover,
            playlists = playlists.map { playlist ->
                val tracks = playlist.trackIds.mapNotNull { libraryById[it] }
                PlaylistPanelPlaylist(
                    playlist = playlist,
                    count = tracks.size,
                    coverTrack = tracks.firstOrNull(),
                )
            },
        )
    }

    override fun observe(): Flow<PlaylistPanelUiState> =
        observeSnapshot(playbackState.stateFlow, playlistStore.state, playbackState.recentPlayedStore.state) { snapshot() }

    override fun artistGroup(artist: String): PlaylistGroup =
        artistGroup(playbackState.libraryTracks, artist)

    override suspend fun createPlaylist(name: String): Playlist? = playlistStore.create(name)

    override suspend fun renamePlaylist(id: Long, name: String) {
        playlistStore.rename(id, name)
    }

    override suspend fun deletePlaylist(id: Long) {
        playlistStore.delete(id)
    }
}