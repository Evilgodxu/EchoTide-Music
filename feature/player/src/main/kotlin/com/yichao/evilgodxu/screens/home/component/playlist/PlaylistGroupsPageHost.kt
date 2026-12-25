package com.yichao.evilgodxu.screens.home.component.playlist

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.LocalAlbumOrderStore
import com.yichao.evilgodxu.LocalArtistOrderStore
import com.yichao.evilgodxu.LocalPlaybackState
import com.yichao.evilgodxu.data.playlist.PlaylistGroup
import com.yichao.evilgodxu.data.playlist.SmartPlaylistType

// 专辑/歌手分组页接线：工厂在非组合上下文执行，依赖先取出
@Composable
internal fun PlaylistGroupsPageHost(
    type: SmartPlaylistType,
    onOpenGroup: (PlaylistGroup) -> Unit,
) {
    val playbackState = LocalPlaybackState.current
    val context = LocalContext.current
    val albumOrderStore = LocalAlbumOrderStore.current
    val artistOrderStore = LocalArtistOrderStore.current
    // 专辑与歌手共用同一 VM 类，按类型分开实例，避免串用另一类目的分组
    val viewModel: PlaylistGroupsViewModel = viewModel(
        key = "playlist-groups-${type.name}",
        factory = viewModelFactory {
            initializer {
                PlaylistGroupsViewModel(
                    PlaybackPlaylistGroupsSource(
                        playbackState = playbackState,
                        context = context,
                        albumOrderStore = albumOrderStore,
                        artistOrderStore = artistOrderStore,
                        type = type,
                    )
                )
            }
        },
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    PlaylistGroupsPage(uiState = uiState, onOpenGroup = onOpenGroup)
}