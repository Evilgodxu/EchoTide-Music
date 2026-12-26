package com.yichao.evilgodxu.feature.home.component.playlist

import android.content.Context
import com.yichao.evilgodxu.core.common.R as CommonR
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.playlist.AlbumOrderStore
import com.yichao.evilgodxu.core.data.playlist.ArtistOrderStore
import com.yichao.evilgodxu.core.data.playlist.albumGroups
import com.yichao.evilgodxu.core.data.playlist.artistGroups
import com.yichao.evilgodxu.core.data.playlist.playlistCoverTrack
import com.yichao.evilgodxu.core.model.SmartPlaylistType
import com.yichao.evilgodxu.core.ui.observeSnapshot
import com.yichao.evilgodxu.feature.home.R
import kotlinx.coroutines.flow.Flow

// 曲库仍是 Compose 快照态，顺序存档已改 StateFlow，由 observeSnapshot 合并两种来源
internal class PlaybackPlaylistGroupsSource(
    private val playbackState: MusicPlaybackState,
    private val context: Context,
    private val albumOrderStore: AlbumOrderStore,
    private val artistOrderStore: ArtistOrderStore,
    private val type: SmartPlaylistType,
) : PlaylistGroupsSource {

    override fun snapshot(): PlaylistGroupsUiState {
        val library = playbackState.libraryTracks
        val groups = when (type) {
            SmartPlaylistType.ALBUM -> albumGroups(library, context.getString(R.string.playlist_unknown_album))
            SmartPlaylistType.ARTIST -> artistGroups(library, context.getString(CommonR.string.music_scanner_unknown_artist))
            else -> emptyList()
        }
        // 按 id 查表取封面，避免逐行扫全库
        val libraryById = library.associateBy { it.id }
        // 封面与详情共用存档曲序，调整次序后同步
        val savedOrders = when (type) {
            SmartPlaylistType.ALBUM -> albumOrderStore.orders
            SmartPlaylistType.ARTIST -> artistOrderStore.orders
            else -> emptyMap()
        }
        val covers = groups.associate { group ->
            val orderKey = if (type == SmartPlaylistType.ALBUM) group.key else group.name
            group.key to playlistCoverTrack(
                tracksById = libraryById,
                trackIds = group.trackIds,
                savedTrackIds = savedOrders[orderKey].orEmpty(),
            )
        }
        return PlaylistGroupsUiState(type = type, groups = groups, covers = covers)
    }

    override fun observe(): Flow<PlaylistGroupsUiState> = observeSnapshot(playbackState.stateFlow, 
        albumOrderStore.state,
        artistOrderStore.state,
    ) { snapshot() }
}
