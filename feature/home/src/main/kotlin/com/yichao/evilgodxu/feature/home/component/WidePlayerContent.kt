package com.yichao.evilgodxu.feature.home.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.yichao.evilgodxu.feature.home.component.bar.HomeTopBarHost
import com.yichao.evilgodxu.feature.home.component.dialog.HomeDialogs
import com.yichao.evilgodxu.feature.home.component.panel.HomePanelState
import com.yichao.evilgodxu.feature.home.component.player.landscape.LandscapePlayerHost
import com.yichao.evilgodxu.feature.home.component.shell.HomeShell
import com.yichao.evilgodxu.feature.home.component.swipe.rememberHomeTrackSwipeGesture
import com.yichao.evilgodxu.feature.home.component.timer.homeTimerViewModel
import kotlinx.coroutines.delay

// 宽屏双栏舞台：悬浮标题栏 + 封面歌词双栏播放器，只保留播放页
@Composable
internal fun WidePlayerContent(
    uiState: HomeUiState,
    panelState: HomePanelState,
    onOpenSettings: () -> Unit,
    onOpenSpectrum: (Long) -> Unit,
    onOpenMetadata: (Long) -> Unit,
    onToggleLandscape: () -> Unit,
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
    // 定时关闭：标题栏倒计时、定时对话框与播放面板开关共用同一份状态
    val timerViewModel = homeTimerViewModel(playbackState = playbackState)
    val timerState by timerViewModel.uiState.collectAsStateWithLifecycle()
    // 纵切歌手势挂播放页
    val trackSwipe = rememberHomeTrackSwipeGesture(
        sheetVisible = panelState.playlistVisible || panelState.audioInfoVisible,
        playbackState = playbackState,
    )
    // 横屏下标题栏与控制栏的统一显隐状态
    var chromeVisible by remember { mutableStateOf(false) }
    // 音量调节中不自动收起，否则中断手势
    var volumeAdjusting by remember { mutableStateOf(false) }
    // 播放模式展开时控制栏常显，否则遮罩残留
    var modeSelectorExpanded by remember { mutableStateOf(false) }
    // 3D 轮播显隐；进入时联动隐藏 chrome
    var coverCarouselVisible by remember { mutableStateOf(false) }

    // chrome 3 秒后隐藏，调模式/音量时常显
    LaunchedEffect(chromeVisible, modeSelectorExpanded, volumeAdjusting) {
        if (chromeVisible && !modeSelectorExpanded && !volumeAdjusting) {
            delay(3000)
            chromeVisible = false
        }
    }
    // chrome 收起时复位播放模式选择
    LaunchedEffect(chromeVisible) {
        if (!chromeVisible) modeSelectorExpanded = false
    }
    // 播放列表或音频信息面板展开时隐藏 chrome
    LaunchedEffect(panelState.playlistVisible, panelState.audioInfoVisible) {
        if (panelState.playlistVisible || panelState.audioInfoVisible) chromeVisible = false
    }
    // 进入 3D 轮播时收起 chrome
    LaunchedEffect(coverCarouselVisible) {
        if (coverCarouselVisible) chromeVisible = false
    }

    HomeShell(
        panelState = panelState,
        modifier = modifier,
        // 轮播自带同源背景，盖住本层时停掉首页那份
        backgroundSuppressed = coverCarouselVisible,
        playbackState = playbackState,
    ) {
        // 播放器页铺满全屏
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(trackSwipe.modifier),
        ) {
            LandscapePlayerHost(
                mediaAudioGranted = uiState.mediaAudioGranted,
                chromeVisible = chromeVisible,
                onToggleChrome = { chromeVisible = !chromeVisible },
                modeSelectorExpanded = modeSelectorExpanded,
                onModeSelectorExpandedChange = { modeSelectorExpanded = it },
                playlistVisible = panelState.playlistVisible,
                onPlaylistVisibilityChange = { panelState.playlistVisible = it },
                // 音频信息与播放列表同为底部弹层，打开前收起列表
                onAudioInfoOpen = {
                    panelState.playlistVisible = false
                    panelState.audioInfoVisible = true
                },
                onVolumeAdjustingChange = { volumeAdjusting = it },
                coverCarouselVisible = coverCarouselVisible,
                onCoverCarouselVisibilityChange = { coverCarouselVisible = it },
                onOpenSpectrum = onOpenSpectrum,
                onOpenMetadata = onOpenMetadata,
                // 歌词快速滑动按切歌处理
                onVerticalFling = trackSwipe::switchTrack,
                modifier = Modifier.fillMaxSize(),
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
        // 标题栏随 chrome 显隐，不挤压布局
        AnimatedVisibility(
            visible = chromeVisible,
            modifier = Modifier.align(Alignment.TopCenter),
            enter = slideInVertically(animationSpec = tween(300)) { -it } + fadeIn(),
            exit = slideOutVertically(animationSpec = tween(300)) { -it } + fadeOut(),
        ) {
            HomeTopBarHost(
                timerRemainingMinutes = timerState.remainingMinutes,
                onShowTimer = timerViewModel::onDialogOpen,
                onStopTimer = timerViewModel::onStopTimer,
                windowInsets = WindowInsets(0, 0, 0, 0),
                onToggleLandscape = onToggleLandscape,
                onOpenSettings = onOpenSettings,
                playbackState = playbackState,
            )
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
