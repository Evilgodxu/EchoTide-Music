package com.yichao.evilgodxu.feature.home.component.playlist

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.core.data.metadata.MetadataEnricher
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.playlist.PlaylistStore
import com.yichao.evilgodxu.core.model.Playlist

// 自定义歌单页接线：工厂在非组合上下文执行，依赖先取出
@Composable
internal fun PlaylistTracksPageHost(playlist: Playlist, playbackState: MusicPlaybackState, playlistStore: PlaylistStore, metadataEnricher: MetadataEnricher) {
    val context = LocalContext.current
    // 按歌单 id 分开实例：同一次组合里不同歌单页互不串用
    val viewModel: PlaylistTracksViewModel = viewModel(
        key = "playlist-tracks-${playlist.id}",
        factory = viewModelFactory {
            initializer {
                PlaylistTracksViewModel(
                    PlaybackPlaylistTracksSource(
                        playbackState = playbackState,
                        context = context,
                        playlistStore = playlistStore,
                        metadataEnricher = metadataEnricher,
                        initialPlaylist = playlist,
                    )
                )
            }
        },
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    PlaylistTracksPage(
        uiState = uiState,
        onAddSongsClick = viewModel::onAddSongsClick,
        onPickerConfirm = viewModel::onPickerConfirm,
        onPickerDismiss = viewModel::onPickerDismiss,
        onTrackLongClick = viewModel::onTrackLongClick,
        onRemoveConfirm = viewModel::onRemoveConfirm,
        onRemoveDismiss = viewModel::onRemoveDismiss,
        onPlayAll = viewModel::onPlayAll,
        onTrackClick = viewModel::onTrackClick,
        onFavoriteClick = viewModel::onFavoriteClick,
        onReorder = viewModel::onReorder,
    )
}
