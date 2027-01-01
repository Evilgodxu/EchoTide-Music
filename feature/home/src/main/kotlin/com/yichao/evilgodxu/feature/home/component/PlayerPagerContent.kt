package com.yichao.evilgodxu.feature.home.component

import android.view.View
import android.view.WindowInsets as AndroidWindowInsets
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yichao.evilgodxu.core.data.library.PlaylistRefresher
import com.yichao.evilgodxu.core.data.metadata.MetadataEnricher
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.playlist.AlbumOrderStore
import com.yichao.evilgodxu.core.data.playlist.ArtistOrderStore
import com.yichao.evilgodxu.core.data.playlist.FavoriteOrderStore
import com.yichao.evilgodxu.core.data.playlist.PlaylistStore
import com.yichao.evilgodxu.core.data.proxy.ProxySourceStore
import com.yichao.evilgodxu.feature.home.HomeUiState
import com.yichao.evilgodxu.feature.home.component.audioinfo.AudioInfoSheetHost
import com.yichao.evilgodxu.feature.home.component.dialog.HomeDialogs
import com.yichao.evilgodxu.feature.home.component.panel.HomePage
import com.yichao.evilgodxu.feature.home.component.panel.HomePanelState
import com.yichao.evilgodxu.feature.home.component.panel.HomePanels
import com.yichao.evilgodxu.feature.home.component.player.PortraitPlayerHost
import com.yichao.evilgodxu.feature.home.component.search.onlineSearchViewModel
import com.yichao.evilgodxu.feature.home.component.shell.HomeShell
import com.yichao.evilgodxu.feature.home.component.swipe.rememberHomeTrackSwipeGesture
import com.yichao.evilgodxu.feature.home.component.timer.homeTimerViewModel

// 隐藏状态栏后系统顶部内边距归零，按实际高度补齐。
// 否则标题栏嵌入状态栏区，切页时整体位移。
@Composable
private fun rememberStatusBarTopInsets(): WindowInsets {
    val view = LocalView.current
    val density = LocalDensity.current
    var insets by remember { mutableStateOf(WindowInsets(0.dp)) }
    DisposableEffect(view, density) {
        fun refresh() {
            val topPx = view.rootWindowInsets
                ?.getInsetsIgnoringVisibility(AndroidWindowInsets.Type.statusBars())
                ?.top ?: 0
            val next = with(density) {
                WindowInsets(left = 0.dp, top = topPx.toDp(), right = 0.dp, bottom = 0.dp)
            }
            if (insets != next) insets = next
        }
        // 状态栏高度随窗口变化，布局后重新取值
        val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> refresh() }
        view.addOnLayoutChangeListener(listener)
        refresh()
        onDispose { view.removeOnLayoutChangeListener(listener) }
    }
    return insets
}

// 竖向三页分页舞台：播放/搜索/歌单 Pager + 竖屏播放器
@Composable
internal fun PlayerPagerContent(
    uiState: HomeUiState,
    panelState: HomePanelState,
    onOpenSettings: () -> Unit,
    onOpenSpectrum: (Long) -> Unit,
    onOpenMetadata: (Long) -> Unit,
    onLandscapeModeChange: (Boolean) -> Unit,
    onUsbExclusiveChange: (Boolean) -> Unit,
    onScanVideosChange: (Boolean) -> Unit,
    onVolumeGainChange: (Boolean) -> Unit,
    onSwipeToChangeTrackChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    playbackState: MusicPlaybackState,
    playlistStore: PlaylistStore,
    artistOrderStore: ArtistOrderStore,
    albumOrderStore: AlbumOrderStore,
    favoriteOrderStore: FavoriteOrderStore,
    proxySourceStore: ProxySourceStore,
    metadataEnricher: MetadataEnricher,
    playlistRefresher: PlaylistRefresher,
) {
    // 定时关闭：定时对话框与播放面板开关共用同一份状态
    val timerViewModel = homeTimerViewModel(playbackState = playbackState)
    val timerState by timerViewModel.uiState.collectAsStateWithLifecycle()
    // 播放页「在线搜索」入口与搜索页面板共用同一份在线搜索状态
    val onlineSearchViewModel = onlineSearchViewModel(playbackState = playbackState)
    val topBarWindowInsets = rememberStatusBarTopInsets()
    val statusBarTopInset = with(LocalDensity.current) {
        topBarWindowInsets.getTop(this).toDp()
    }
    // 纵切歌手势挂播放页，横向交给 Pager
    val trackSwipe = rememberHomeTrackSwipeGesture(
        sheetVisible = panelState.playlistVisible || panelState.audioInfoVisible,
        playbackState = playbackState,
    )

    HomeShell(
        panelState = panelState,
        modifier = modifier,
        playbackState = playbackState,
    ) { _ ->
        HomePanels(
            panelState = panelState,
            topInset = statusBarTopInset,
            onOpenSettings = onOpenSettings,
            playbackState = playbackState,
            playlistStore = playlistStore,
            artistOrderStore = artistOrderStore,
            albumOrderStore = albumOrderStore,
            favoriteOrderStore = favoriteOrderStore,
            proxySourceStore = proxySourceStore,
            metadataEnricher = metadataEnricher,
        ) {
            // 播放页铺满，封面嵌入状态栏后方，不再叠放顶栏按钮
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(trackSwipe.modifier),
            ) {
                PortraitPlayerHost(
                    modifier = Modifier.fillMaxSize(),
                    mediaAudioGranted = uiState.mediaAudioGranted,
                    topBarInset = statusBarTopInset,
                    swipePreviewText = trackSwipe.previewText,
                    // 歌词快速滑动按切歌处理
                    onVerticalFling = trackSwipe::switchTrack,
                    libraryAnalysis = panelState.libraryAnalysis,
                    playlistVisible = panelState.playlistVisible,
                    onPlaylistVisibilityChange = { panelState.playlistVisible = it },
                    // 音频信息与播放列表同为底部弹层，打开前收起列表
                    onAudioInfoOpen = {
                        panelState.playlistVisible = false
                        panelState.audioInfoVisible = true
                    },
                    // 菜单「在线搜索」：切到搜索页并自动搜
                    onOpenOnlineSearch = { query ->
                        onlineSearchViewModel.onSearchFor(query)
                        panelState.goToPage(HomePage.SEARCH)
                    },
                    // 点击歌手：切歌单面板并进该歌手
                    onOpenArtistPlaylist = panelState::openArtistPlaylist,
                    onOpenSpectrum = onOpenSpectrum,
                    onOpenMetadata = onOpenMetadata,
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
        }
        HomeDialogs(playbackState = playbackState)
        AudioInfoSheetHost(
            visible = panelState.audioInfoVisible,
            playbackSettings = uiState.playbackSettings,
            onUsbExclusiveChange = onUsbExclusiveChange,
            onScanVideosChange = onScanVideosChange,
            onVolumeGainChange = onVolumeGainChange,
            onSwipeToChangeTrackChange = onSwipeToChangeTrackChange,
            timerDialogVisible = timerState.dialogVisible,
            onTimerSwitchChange = timerViewModel::onSwitchChange,
            onLandscapeModeChange = onLandscapeModeChange,
            onDismiss = { panelState.audioInfoVisible = false },
            playbackState = playbackState,
        )
    }
}
