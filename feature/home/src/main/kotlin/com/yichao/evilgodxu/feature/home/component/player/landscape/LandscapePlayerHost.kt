package com.yichao.evilgodxu.feature.home.component.player.landscape

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
import com.yichao.evilgodxu.core.data.proxy.ProxySourceStore

// 横屏播放页接线：工厂在非组合上下文执行，依赖先取出
@Composable
internal fun LandscapePlayerHost(
    // 授权状态，用于区分空列表成因
    mediaAudioGranted: Boolean,
    chromeVisible: Boolean,
    onToggleChrome: () -> Unit,
    // 播放模式展开态，由首页层持有
    modeSelectorExpanded: Boolean,
    onModeSelectorExpandedChange: (Boolean) -> Unit,
    // 播放列表显隐，显示时禁用纵向切歌
    playlistVisible: Boolean,
    onPlaylistVisibilityChange: (Boolean) -> Unit,
    // 3D 轮播显隐，由首页层持有
    coverCarouselVisible: Boolean,
    onCoverCarouselVisibilityChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    playbackState: MusicPlaybackState,
    playlistStore: PlaylistStore,
    artistOrderStore: ArtistOrderStore,
    albumOrderStore: AlbumOrderStore,
    favoriteOrderStore: FavoriteOrderStore,
    proxySourceStore: ProxySourceStore,
    metadataEnricher: MetadataEnricher,
    playlistRefresher: PlaylistRefresher,
    // 上滑播放键唤出音频信息
    onAudioInfoOpen: () -> Unit = {},
    // 音量调节中，供首页层暂停自动收起
    onVolumeAdjustingChange: (Boolean) -> Unit = {},
    // 高级菜单「查看频谱」：跳转频谱页
    onOpenSpectrum: (Long) -> Unit = {},
    // 高级菜单「编辑元数据」：跳转元数据页
    onOpenMetadata: (Long) -> Unit = {},
    // 歌词快速滑动切歌出口，true 为下一曲
    onVerticalFling: ((next: Boolean) -> Unit)? = null,
) {
    val context = LocalContext.current
    val viewModel: LandscapePlayerViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                LandscapePlayerViewModel(PlaybackLandscapePlayerSource(playbackState, context))
            }
        },
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    LandscapePlayer(
        uiState = uiState,
        onCarouselTrackSelected = viewModel::onCarouselTrackSelected,
        mediaAudioGranted = mediaAudioGranted,
        chromeVisible = chromeVisible,
        onToggleChrome = onToggleChrome,
        modeSelectorExpanded = modeSelectorExpanded,
        onModeSelectorExpandedChange = onModeSelectorExpandedChange,
        playlistVisible = playlistVisible,
        onPlaylistVisibilityChange = onPlaylistVisibilityChange,
        coverCarouselVisible = coverCarouselVisible,
        onCoverCarouselVisibilityChange = onCoverCarouselVisibilityChange,
        modifier = modifier,
        onAudioInfoOpen = onAudioInfoOpen,
        onVolumeAdjustingChange = onVolumeAdjustingChange,
        onOpenSpectrum = onOpenSpectrum,
        onOpenMetadata = onOpenMetadata,
        onVerticalFling = onVerticalFling,
        playbackState = playbackState,
        playlistStore = playlistStore,
        artistOrderStore = artistOrderStore,
        albumOrderStore = albumOrderStore,
        favoriteOrderStore = favoriteOrderStore,
        proxySourceStore = proxySourceStore,
        metadataEnricher = metadataEnricher,
        playlistRefresher = playlistRefresher,
    )
}
