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
import com.yichao.evilgodxu.core.data.playlist.AlbumOrderStore
import com.yichao.evilgodxu.core.data.proxy.ProxySourceStore
import com.yichao.evilgodxu.core.model.PlaylistGroup

// 专辑页接线：工厂在非组合上下文执行，依赖先取出
@Composable
internal fun AlbumPlaylistPageHost(
    group: PlaylistGroup,
    playbackState: MusicPlaybackState,
    albumOrderStore: AlbumOrderStore,
    proxySourceStore: ProxySourceStore,
    metadataEnricher: MetadataEnricher,
    onSwipeBack: () -> Unit,
) {
    val context = LocalContext.current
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
        playbackState = playbackState,
        proxySourceStore = proxySourceStore,
    )
}
