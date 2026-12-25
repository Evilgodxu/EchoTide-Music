package com.yichao.evilgodxu.screens.home.component.playlist

import android.content.Context
import androidx.compose.runtime.snapshotFlow
import com.yichao.evilgodxu.R
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.data.playlist.AlbumOrderStore
import com.yichao.evilgodxu.data.playlist.ArtistOrderStore
import com.yichao.evilgodxu.data.playlist.SmartPlaylistType
import com.yichao.evilgodxu.data.playlist.albumGroups
import com.yichao.evilgodxu.data.playlist.artistGroups
import com.yichao.evilgodxu.data.playlist.playlistCoverTrack
import kotlinx.coroutines.flow.Flow

// 曲库与顺序存档都是 Compose 快照态，借 snapshotFlow 转成数据流供 ViewModel 消费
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
            SmartPlaylistType.ARTIST -> artistGroups(library, context.getString(R.string.music_scanner_unknown_artist))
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

    override fun observe(): Flow<PlaylistGroupsUiState> = snapshotFlow { snapshot() }
}