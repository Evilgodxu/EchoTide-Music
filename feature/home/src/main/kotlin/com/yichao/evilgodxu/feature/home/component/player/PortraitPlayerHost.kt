package com.yichao.evilgodxu.feature.home.component.player

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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
import com.yichao.evilgodxu.feature.home.component.analysis.LibraryAnalysisController
import com.yichao.evilgodxu.feature.home.component.dialog.LyricsRefreshViewModel
import com.yichao.evilgodxu.feature.home.component.dialog.PlaybackLyricsRefreshSource
import com.yichao.evilgodxu.feature.home.component.player.portrait.PortraitPlayer

// 竖屏播放页接线：组装页面自身状态与歌词刷新对话框状态；工厂在非组合上下文执行，依赖先取出
@Composable
internal fun PortraitPlayerHost(
    modifier: Modifier = Modifier,
    // 授权状态，用于区分空态文案
    mediaAudioGranted: Boolean,
    // 顶部避让高度（状态栏）：错误横幅避让基准
    topBarInset: Dp = 0.dp,
    // 纵向切歌预览提示：滑动未松手时显示于专辑封面底部
    swipePreviewText: String? = null,
    // 快速滑动切歌出口，true 为下一曲
    onVerticalFling: ((next: Boolean) -> Unit)? = null,
    // 曲库格式分析对话框显隐：常驻首页层
    libraryAnalysis: LibraryAnalysisController,
    // 播放列表显隐，显示时禁用纵向切歌
    playlistVisible: Boolean,
    playbackState: MusicPlaybackState,
    playlistStore: PlaylistStore,
    artistOrderStore: ArtistOrderStore,
    albumOrderStore: AlbumOrderStore,
    favoriteOrderStore: FavoriteOrderStore,
    proxySourceStore: ProxySourceStore,
    metadataEnricher: MetadataEnricher,
    playlistRefresher: PlaylistRefresher,
    onPlaylistVisibilityChange: (Boolean) -> Unit,
    // 上滑播放键唤出音频信息
    onAudioInfoOpen: () -> Unit = {},
    onOpenOnlineSearch: (String) -> Unit = {},
    // 点击歌手信息：跳转到该歌手的歌单页
    onOpenArtistPlaylist: (String) -> Unit = {},
    // 「查看频谱」：跳转频谱页
    onOpenSpectrum: (Long) -> Unit = {},
    // 「编辑元数据」：跳转元数据页
    onOpenMetadata: (Long) -> Unit = {},
) {
    val appContext = LocalContext.current.applicationContext
    val context = LocalContext.current
    val viewModel: PortraitPlayerViewModel<Uri> = viewModel(
        factory = viewModelFactory {
            initializer {
                PortraitPlayerViewModel(PlaybackPortraitPlayerSource(playbackState, context))
            }
        },
    )
    val lyricsRefreshViewModel: LyricsRefreshViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                LyricsRefreshViewModel(PlaybackLyricsRefreshSource(playbackState, appContext))
            }
        },
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val lyricsRefreshState by lyricsRefreshViewModel.uiState.collectAsStateWithLifecycle()
    // 离开竖屏页（切横屏等）时收起对话框，避免 VM 是 Activity 作用域导致返回时残留
    DisposableEffect(Unit) {
        onDispose { lyricsRefreshViewModel.onCancel() }
    }
    PortraitPlayer(
        modifier = modifier,
        mediaAudioGranted = mediaAudioGranted,
        topBarInset = topBarInset,
        swipePreviewText = swipePreviewText,
        onVerticalFling = onVerticalFling,
        libraryAnalysis = libraryAnalysis,
        playlistVisible = playlistVisible,
        onPlaylistVisibilityChange = onPlaylistVisibilityChange,
        onAudioInfoOpen = onAudioInfoOpen,
        onOpenOnlineSearch = onOpenOnlineSearch,
        onOpenArtistPlaylist = onOpenArtistPlaylist,
        onOpenSpectrum = onOpenSpectrum,
        onOpenMetadata = onOpenMetadata,
        uiState = uiState,
        lyricsRefreshState = lyricsRefreshState,
        onOpenLyricsMenu = viewModel::onOpenLyricsMenu,
        onDismissLyricsMenu = viewModel::onDismissLyricsMenu,
        onLocalLyricsPicked = viewModel::onLocalLyricsPicked,
        onImportFailedDismissed = viewModel::onImportFailedDismissed,
        onLyricsRefreshOpen = lyricsRefreshViewModel::onOpen,
        onLyricsRefreshCandidateSelected = lyricsRefreshViewModel::onCandidateSelected,
        onLyricsRefreshSourceSelected = lyricsRefreshViewModel::onSourceSelected,
        onLyricsRefreshRefresh = lyricsRefreshViewModel::onRefresh,
        onLyricsRefreshConfirm = lyricsRefreshViewModel::onConfirm,
        onLyricsRefreshCancel = lyricsRefreshViewModel::onCancel,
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
