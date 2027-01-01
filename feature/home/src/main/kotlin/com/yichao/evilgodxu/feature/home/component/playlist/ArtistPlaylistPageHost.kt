package com.yichao.evilgodxu.feature.home.component.playlist

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.core.data.metadata.MetadataEnricher
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.playlist.ArtistOrderStore
import com.yichao.evilgodxu.core.model.PlaylistGroup
import com.yichao.evilgodxu.feature.home.R

// 歌手页接线：工厂在非组合上下文执行，依赖与资源先取出
@Composable
internal fun ArtistPlaylistPageHost(
    group: PlaylistGroup,
    playbackState: MusicPlaybackState,
    artistOrderStore: ArtistOrderStore,
    metadataEnricher: MetadataEnricher,
    onOpenAlbum: (PlaylistGroup) -> Unit,
    onSwipeBack: () -> Unit,
) {
    val context = LocalContext.current
    val unknownAlbum = stringResource(R.string.playlist_unknown_album)
    // 按分组 key 分开实例：不同歌手页互不串用
    val viewModel: ArtistPlaylistViewModel = viewModel(
        key = "playlist-artist-${group.key}",
        factory = viewModelFactory {
            initializer {
                ArtistPlaylistViewModel(
                    PlaybackArtistPlaylistSource(
                        playbackState = playbackState,
                        context = context,
                        artistOrderStore = artistOrderStore,
                        metadataEnricher = metadataEnricher,
                        group = group,
                        unknownAlbum = unknownAlbum,
                    )
                )
            }
        },
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    ArtistPlaylistPage(
        uiState = uiState,
        onOpenAlbum = onOpenAlbum,
        onSwipeBack = onSwipeBack,
        onPlayAll = viewModel::onPlayAll,
        onTrackClick = viewModel::onTrackClick,
        onFavoriteClick = viewModel::onFavoriteClick,
        onReorder = viewModel::onReorder,
    )
}
