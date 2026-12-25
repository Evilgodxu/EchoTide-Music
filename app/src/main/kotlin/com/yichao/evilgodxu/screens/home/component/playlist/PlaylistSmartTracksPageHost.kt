package com.yichao.evilgodxu.screens.home.component.playlist

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.LocalFavoriteOrderStore
import com.yichao.evilgodxu.LocalMetadataEnricher
import com.yichao.evilgodxu.LocalPlaybackState
import com.yichao.evilgodxu.data.playlist.SmartPlaylistType
import com.yichao.evilgodxu.ui.component.smartTypeLabel

// 系统歌单曲目页接线：工厂在非组合上下文执行，依赖先取出；标签需在组合内取资源
@Composable
internal fun PlaylistSmartTracksPageHost(type: SmartPlaylistType) {
    val playbackState = LocalPlaybackState.current
    val context = LocalContext.current
    val favoriteOrderStore = LocalFavoriteOrderStore.current
    val metadataEnricher = LocalMetadataEnricher.current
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