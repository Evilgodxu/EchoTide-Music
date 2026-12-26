package com.yichao.evilgodxu.feature.home.component.playlist

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.core.model.PlaylistGroup
import com.yichao.evilgodxu.feature.home.LocalHomeDependencies

// 专辑页接线：工厂在非组合上下文执行，依赖先取出
@Composable
internal fun AlbumPlaylistPageHost(
    group: PlaylistGroup,
    onSwipeBack: () -> Unit,
) {
    val playbackState = LocalHomeDependencies.current.playbackState
    val context = LocalContext.current
    val albumOrderStore = LocalHomeDependencies.current.albumOrderStore
    val metadataEnricher = LocalHomeDependencies.current.metadataEnricher
    // 按专辑分组 key 分开实例：不同专辑页互不串用
    val viewModel: AlbumPlaylistViewModel = viewModel(
        key = "playlist-album-${group.key}",
        factory = viewModelFactory {
            initializer {
                AlbumPlaylistViewModel(
                    PlaybackAlbumPlaylistSource(
                        playbackState = playbackState,
                        context = context,
                        albumOrderStore = albumOrderStore,
                        metadataEnricher = metadataEnricher,
                        group = group,
                    )
                )
            }
        },
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    AlbumPlaylistPage(
        uiState = uiState,
        onSwipeBack = onSwipeBack,
        onPlayAll = viewModel::onPlayAll,
        onTrackClick = viewModel::onTrackClick,
        onFavoriteClick = viewModel::onFavoriteClick,
        onReorder = viewModel::onReorder,
        onEditAlbumRequest = viewModel::onEditAlbumRequest,
        onEditAlbumConfirm = viewModel::onEditAlbumConfirm,
        onEditAlbumDismiss = viewModel::onEditAlbumDismiss,
    )
}
