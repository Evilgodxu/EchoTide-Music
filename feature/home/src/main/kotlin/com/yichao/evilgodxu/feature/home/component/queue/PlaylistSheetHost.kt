package com.yichao.evilgodxu.feature.home.component.queue

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.core.data.library.PlaylistRefresher
import com.yichao.evilgodxu.core.data.metadata.MetadataEnricher
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.playlist.AlbumOrderStore
import com.yichao.evilgodxu.core.data.playlist.ArtistOrderStore
import com.yichao.evilgodxu.core.data.playlist.FavoriteOrderStore
import com.yichao.evilgodxu.core.data.playlist.PlaylistStore

// 播放列表面板接线：工厂在非组合上下文执行，依赖先取出
@Composable
internal fun PlaylistSheetHost(
    visible: Boolean,
    // 授权状态，用于区分空列表成因
    mediaAudioGranted: Boolean,
    playbackState: MusicPlaybackState,
    playlistStore: PlaylistStore,
    artistOrderStore: ArtistOrderStore,
    albumOrderStore: AlbumOrderStore,
    favoriteOrderStore: FavoriteOrderStore,
    metadataEnricher: MetadataEnricher,
    playlistRefresher: PlaylistRefresher,
    onDismiss: () -> Unit,
    // 「查看频谱」：跳转频谱页
    onViewSpectrum: (Long) -> Unit = {},
    // 「编辑元数据」：跳转元数据页
    onEditMetadata: (Long) -> Unit = {},
) {
    val context = LocalContext.current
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
        playbackState = playbackState,
        playlistStore = playlistStore,
    )
}
