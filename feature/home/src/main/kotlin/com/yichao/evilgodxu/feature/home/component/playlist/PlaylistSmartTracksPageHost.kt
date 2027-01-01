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
import com.yichao.evilgodxu.core.data.playlist.FavoriteOrderStore
import com.yichao.evilgodxu.core.model.SmartPlaylistType
import com.yichao.evilgodxu.feature.home.component.smartTypeLabel

// 系统歌单曲目页接线：工厂在非组合上下文执行，依赖先取出；标签需在组合内取资源
@Composable
internal fun PlaylistSmartTracksPageHost(type: SmartPlaylistType, playbackState: MusicPlaybackState, favoriteOrderStore: FavoriteOrderStore, metadataEnricher: MetadataEnricher) {
    val context = LocalContext.current
    val label = smartTypeLabel(type)
    // 各类目分开实例，避免「常听」与「收藏」共用同一份快照
    val viewModel: PlaylistSmartTracksViewModel = viewModel(
        key = "playlist-smart-${type.name}",
        factory = viewModelFactory {
            initializer {
                PlaylistSmartTracksViewModel(
                    PlaybackPlaylistSmartTracksSource(
                        playbackState = playbackState,
                        context = context,
                        favoriteOrderStore = favoriteOrderStore,
                        metadataEnricher = metadataEnricher,
                        type = type,
                        label = label,
                    )
                )
            }
        },
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    PlaylistSmartTracksPage(
        uiState = uiState,
        onTrackLongClick = viewModel::onTrackLongClick,
        onRemoveConfirm = viewModel::onRemoveConfirm,
        onRemoveDismiss = viewModel::onRemoveDismiss,
        onPlayAll = viewModel::onPlayAll,
        onTrackClick = viewModel::onTrackClick,
        onFavoriteClick = viewModel::onFavoriteClick,
        onReorder = viewModel::onReorder,
    )
}
