package com.yichao.evilgodxu.screens.home.component.queue

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.LocalAlbumOrderStore
import com.yichao.evilgodxu.LocalArtistOrderStore
import com.yichao.evilgodxu.LocalFavoriteOrderStore
import com.yichao.evilgodxu.LocalMetadataEnricher
import com.yichao.evilgodxu.LocalPlaybackState
import com.yichao.evilgodxu.LocalPlaylistRefresher
import com.yichao.evilgodxu.LocalPlaylistStore

// 播放列表面板接线：工厂在非组合上下文执行，依赖先取出
@Composable
internal fun PlaylistSheetHost(
    visible: Boolean,
    // 授权状态，用于区分空列表成因
    mediaAudioGranted: Boolean,
    onDismiss: () -> Unit,
    // 「查看频谱」：跳转频谱页
    onViewSpectrum: (Long) -> Unit = {},
    // 「编辑元数据」：跳转元数据页
    onEditMetadata: (Long) -> Unit = {},
) {
    val playbackState = LocalPlaybackState.current
    val context = LocalContext.current
    val playlistStore = LocalPlaylistStore.current
    val albumOrderStore = LocalAlbumOrderStore.current
    val artistOrderStore = LocalArtistOrderStore.current
    val favoriteOrderStore = LocalFavoriteOrderStore.current
    val metadataEnricher = LocalMetadataEnricher.current
    val playlistRefresher = LocalPlaylistRefresher.current
    val viewModel: PlaylistSheetViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                PlaylistSheetViewModel(
                    PlaybackPlaylistSheetSource(
                        playbackState = playbackState,
                        context = context,
                        playlistStore = playlistStore,
                        albumOrderStore = albumOrderStore,
                        artistOrderStore = artistOrderStore,
                        favoriteOrderStore = favoriteOrderStore,
                        metadataEnricher = metadataEnricher,
                        playlistRefresher = playlistRefresher,
                    )
                )
            }
        },
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    PlaylistSheet(
        visible = visible,
        uiState = uiState,
        mediaAudioGranted = mediaAudioGranted,
        onDismiss = onDismiss,
        onViewSpectrum = onViewSpectrum,
        onEditMetadata = onEditMetadata,
        onRefresh = viewModel::onRefresh,
        onSortFieldSelected = viewModel::onSortFieldSelected,
        onSortDirectionToggled = viewModel::onSortDirectionToggled,
        onSourceSwitchSelected = viewModel::onSourceSwitchSelected,
        onTrackClick = viewModel::onTrackClick,
        onFavoriteClick = viewModel::onFavoriteClick,
        onPlayNextClick = viewModel::onPlayNextClick,
        onDeleteTrack = viewModel::onDeleteTrackConfirmed,
    )
}