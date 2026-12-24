package com.yichao.evilgodxu.screens.home.compact

import android.view.View
import android.view.WindowInsets as AndroidWindowInsets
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.yichao.evilgodxu.data.music.panel.performSearch
import com.yichao.evilgodxu.screens.home.compact.player.PortraitPlayer
import com.yichao.evilgodxu.screens.home.component.audioinfo.AudioInfoSheet
import com.yichao.evilgodxu.screens.home.component.bar.HomeTopBar
import com.yichao.evilgodxu.screens.home.component.dialog.HomeDialogs
import com.yichao.evilgodxu.screens.home.component.panel.HomePage
import com.yichao.evilgodxu.screens.home.component.panel.HomePanels
import com.yichao.evilgodxu.screens.home.component.panel.HomePanelState
import com.yichao.evilgodxu.screens.home.component.shell.HomeShell
import com.yichao.evilgodxu.screens.home.component.swipe.rememberHomeTrackSwipeGesture
import com.yichao.evilgodxu.screens.home.HomeUiState
import kotlinx.coroutines.launch

// 非播放页顶栏内容高度（不含状态栏）：顶栏改为悬浮后，搜索与歌单页顶部留白保持原值
private val NonPlayerTopBarContentHeight = 64.dp
private const val TopBarFadeDurationMs = 300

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

// 窄屏组装器：播放页全屏沉浸（定时/横屏等收进播放面板），非播放页悬浮常驻标题栏
@Composable
internal fun CompactAssembly(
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
    onAutoTransitionChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val playbackState = panelState.playbackState
    val context = LocalContext.current
    val topBarWindowInsets = rememberStatusBarTopInsets()
    val statusBarTopInset = with(LocalDensity.current) {
        topBarWindowInsets.getTop(this).toDp()
    }
    // 标题/艺术家在线搜索等协程作用域
    val scope = rememberCoroutineScope()
    val currentTrackId = playbackState.currentTrack?.id
    val isLiked = currentTrackId?.let { playbackState.likedIds.contains(it) } ?: false
    // 纵切歌手势挂播放页，横向交给 Pager
    val trackSwipe = rememberHomeTrackSwipeGesture(
        playbackState = playbackState,
        sheetVisible = panelState.playlistVisible || panelState.audioInfoVisible,
    )

    HomeShell(
        panelState = panelState,
        modifier = modifier,
    ) { _ ->
        HomePanels(
            panelState = panelState,
            topInset = statusBarTopInset + NonPlayerTopBarContentHeight,
            onOpenSettings = onOpenSettings,
        ) {
            // 播放页铺满，封面嵌入状态栏后方，不再叠放顶栏按钮
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(trackSwipe.modifier),
            ) {
                PortraitPlayer(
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
                        playbackState.setSearchQuery(query)
                        playbackState.setSearchResultsVisible(true)
                        panelState.goToPage(HomePage.SEARCH)
                        scope.launch { performSearch(playbackState, context) }
                    },
                    // 点击歌手：切歌单面板并进该歌手
                    onOpenArtistPlaylist = panelState::openArtistPlaylist,
                    onOpenSpectrum = onOpenSpectrum,
                    onOpenMetadata = onOpenMetadata,
                )
            }
        }
        // 标题栏仅在搜索/歌单等非播放页常驻悬浮，播放页不显示那四个按钮
        AnimatedVisibility(
            visible = panelState.currentPage != HomePage.PLAYER && !panelState.playlistImmersive,
            modifier = Modifier.align(Alignment.TopCenter),
            enter = slideInVertically(animationSpec = tween(TopBarFadeDurationMs)) { -it } + fadeIn(),
            exit = slideOutVertically(animationSpec = tween(TopBarFadeDurationMs)) { -it } + fadeOut(),
        ) {
            HomeTopBar(
                playbackState = playbackState,
                isLiked = isLiked,
                favoriteEnabled = currentTrackId != null,
                onShowTimer = { panelState.showTimer = true },
                onToggleFavorite = { currentTrackId?.let { playbackState.toggleFavorite(it) } },
                onToggleLandscape = onToggleLandscape,
                onOpenSettings = onOpenSettings,
                windowInsets = topBarWindowInsets,
            )
        }
        HomeDialogs(panelState = panelState)
        AudioInfoSheet(
            visible = panelState.audioInfoVisible,
            playbackState = playbackState,
            playbackSettings = uiState.playbackSettings,
            onUsbExclusiveChange = onUsbExclusiveChange,
            onScanVideosChange = onScanVideosChange,
            onVolumeGainChange = onVolumeGainChange,
            onAutoTransitionChange = onAutoTransitionChange,
            timerDialogVisible = panelState.showTimer,
            onTimerSwitchChange = panelState::applyTimerSwitch,
            onLandscapeModeChange = onLandscapeModeChange,
            onDismiss = { panelState.audioInfoVisible = false },
        )
    }
}
