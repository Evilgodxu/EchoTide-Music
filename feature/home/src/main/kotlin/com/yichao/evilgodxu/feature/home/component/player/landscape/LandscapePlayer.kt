package com.yichao.evilgodxu.feature.home.component.player.landscape

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yichao.evilgodxu.core.data.library.PlaylistRefresher
import com.yichao.evilgodxu.core.data.metadata.MetadataEnricher
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.playlist.AlbumOrderStore
import com.yichao.evilgodxu.core.data.playlist.ArtistOrderStore
import com.yichao.evilgodxu.core.data.playlist.FavoriteOrderStore
import com.yichao.evilgodxu.core.data.playlist.PlaylistStore
import com.yichao.evilgodxu.core.data.proxy.ProxySourceStore
import com.yichao.evilgodxu.core.data.settings.LyricLayoutDefaults
import com.yichao.evilgodxu.core.data.settings.landscapeLyricLayoutFlow
import com.yichao.evilgodxu.core.ui.LocalIsTopLayer
import com.yichao.evilgodxu.core.ui.PlayModeSelectionScrim
import com.yichao.evilgodxu.feature.home.component.dialog.LosslessUpgradeDialogHost
import com.yichao.evilgodxu.feature.home.component.lyrics.LyricsPanelHost
import com.yichao.evilgodxu.feature.home.component.player.CoverCarouselOverlay
import com.yichao.evilgodxu.feature.home.component.player.HomeBlendedCover
import com.yichao.evilgodxu.feature.home.component.player.PlayerControlsHost
import com.yichao.evilgodxu.feature.home.component.player.VolumeSwipeHud
import com.yichao.evilgodxu.feature.home.component.player.playerLandscapeBottomClearance
import com.yichao.evilgodxu.feature.home.component.player.rememberVolumeSwipeState
import com.yichao.evilgodxu.feature.home.component.progress.TrackFormatInfoSectionHost
import com.yichao.evilgodxu.feature.home.component.queue.PlaylistSheetHost

// 横屏播放器：封面 + 歌词双栏，点击弹出 chrome
@Composable
internal fun LandscapePlayer(
    uiState: LandscapePlayerUiState,
    // 轮播选中曲目起播
    onCarouselTrackSelected: (Int) -> Unit,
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
    var showLosslessUpgrade by remember { mutableStateOf(false) }
    // 播放键横向滑动调音量，浮层贴左侧竖向显示
    val volumeSwipe = rememberVolumeSwipeState(playbackState = playbackState)
    // 点击层与封面的窗口坐标，判定是否命中
    var tapBounds by remember { mutableStateOf<Rect?>(null) }
    var coverBounds by remember { mutableStateOf<Rect?>(null) }
    val bottomClearance = playerLandscapeBottomClearance(
        with(LocalDensity.current) { WindowInsets.navigationBars.getBottom(this).toDp() },
    )

    // 被覆盖层压住时让出返回键
    val isTopLayer = LocalIsTopLayer.current
    // 返回键收起 3D 轮播
    BackHandler(enabled = isTopLayer && coverCarouselVisible) { onCoverCarouselVisibilityChange(false) }
    // 返回键优先收起播放列表面板
    BackHandler(enabled = isTopLayer && playlistVisible) { onPlaylistVisibilityChange(false) }

    // 进度由全局 ticker 驱动，此处不轮询

    Box(modifier = modifier.fillMaxSize()) {
        Row(modifier = Modifier.fillMaxSize()) {
            // 左栏封面，四边羽化居中
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(start = 24.dp, end = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                val track = uiState.displayTrack
                if (track != null) {
                    HomeBlendedCover(
                        track = track,
                        kind = uiState.displayTrackSwitchKind,
                        modifier = Modifier
                            .size(minOf(maxWidth, maxHeight) * LANDSCAPE_COVER_FRACTION)
                            .onGloballyPositioned { coords -> coverBounds = coords.boundsInWindow() },
                    )
                }
            }
            // 右：歌词透视区，水平居中
            LyricsPerspectiveZone(
                onVerticalFling = onVerticalFling,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
                    playbackState = playbackState,
            )
        }

        // 点封面进 3D 轮播，点其它切换 chrome
        Box(
            modifier = Modifier
                .fillMaxSize()
                .onGloballyPositioned { tapBounds = it.boundsInWindow() }
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        if (coverCarouselVisible) return@detectTapGestures
                        val tap = tapBounds ?: return@detectTapGestures
                        val windowPoint = Offset(tap.left + offset.x, tap.top + offset.y)
                        val cover = coverBounds
                        if (cover != null && cover.contains(windowPoint)) {
                            onCoverCarouselVisibilityChange(true)
                        } else {
                            onToggleChrome()
                        }
                    }
                },
        )

        // 播放模式遮罩：控制栏仍可点，其余点击收起
        PlayModeSelectionScrim(
            visible = modeSelectorExpanded,
            onDismiss = { onModeSelectorExpandedChange(false) },
        )

        AnimatedVisibility(
            visible = chromeVisible,
            enter = slideInVertically(animationSpec = tween(300)) { it } + fadeIn(),
            exit = slideOutVertically(animationSpec = tween(300)) { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    // 按可见导航栏底部 inset 避让
                    .padding(bottom = bottomClearance)
                    .background(Color.Transparent),
            ) {
                TrackFormatInfoSectionHost(
                    contentColor = Color.White,
                    onRequestLosslessUpgrade = { showLosslessUpgrade = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 6.dp),
                        playbackState = playbackState,
                )
                PlayerControlsHost(
                    volumeSwipe = volumeSwipe,
                    modeSelectorExpanded = modeSelectorExpanded,
                    onModeSelectorExpandedChange = onModeSelectorExpandedChange,
                    onPlaylistClick = { onPlaylistVisibilityChange(true) },
                    // 上滑播放键唤出音频信息
                    onPlayPauseSwipeUp = onAudioInfoOpen,
                    // 上滑播放列表按钮同样打开面板
                    onPlaylistSwipeUp = { onPlaylistVisibilityChange(true) },
                    onVolumeAdjustingChange = onVolumeAdjustingChange,
                    playbackState = playbackState,
                )
            }
        }

        VolumeSwipeHud(
            state = volumeSwipe,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 16.dp),
        )

        PlaylistSheetHost(
            visible = playlistVisible,
            mediaAudioGranted = mediaAudioGranted,
            onDismiss = { onPlaylistVisibilityChange(false) },
            onViewSpectrum = onOpenSpectrum,
            onEditMetadata = onOpenMetadata,
            playbackState = playbackState,
            playlistStore = playlistStore,
            artistOrderStore = artistOrderStore,
            albumOrderStore = albumOrderStore,
            favoriteOrderStore = favoriteOrderStore,
            metadataEnricher = metadataEnricher,
            playlistRefresher = playlistRefresher,
        )

        // 音频信息条点击触发的无损升级确认对话框
        LosslessUpgradeDialogHost(
            visible = showLosslessUpgrade,
            onDismiss = { showLosslessUpgrade = false },
            playbackState = playbackState,
            proxySourceStore = proxySourceStore,
        )

        // 3D 轮播全屏淡入 + 轻微缩放
        AnimatedVisibility(
            visible = coverCarouselVisible && uiState.playlist.isNotEmpty(),
            enter = fadeIn(animationSpec = tween(300)) + scaleIn(
                initialScale = 1.15f,
                animationSpec = tween(300)
            ),
            exit = fadeOut(animationSpec = tween(200)) + scaleOut(
                targetScale = 1.05f,
                animationSpec = tween(200)
            ),
            modifier = Modifier.fillMaxSize(),
        ) {
            CoverCarouselOverlay(
                playlist = uiState.playlist,
                currentIndex = uiState.currentIndex,
                onTrackSelected = { index ->
                    onCarouselTrackSelected(index)
                    onCoverCarouselVisibilityChange(false)
                },
                onDismiss = { onCoverCarouselVisibilityChange(false) },
            )
        }
    }
}

// 强度 1 时的旋转角与相机距离系数
private const val BASE_ROTATION_Y_DEGREES = -45f
private const val BASE_CAMERA_DISTANCE_FACTOR = 0.15f

// 歌词区做 3D 透视
@Composable
private fun LyricsPerspectiveZone(
    // 快速滑动切歌，交给首页手势
    onVerticalFling: ((next: Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    playbackState: MusicPlaybackState,
) {
    val context = LocalContext.current
    val landscapeLayout by context.landscapeLyricLayoutFlow()
        .collectAsStateWithLifecycle(initialValue = LyricLayoutDefaults.LANDSCAPE_LAYOUT)
    // 强度越大旋转角越大、相机越近
    val intensity = landscapeLayout.threeDIntensity
    val rotationYDegrees = (BASE_ROTATION_Y_DEGREES * intensity).coerceIn(-75f, 0f)
    val cameraDistanceFactor = if (intensity > 0f) {
        (BASE_CAMERA_DISTANCE_FACTOR / intensity).coerceAtLeast(0.05f)
    } else 1f
    Box(
        modifier = modifier
            .padding(start = 12.dp, end = 24.dp, top = 12.dp, bottom = 12.dp)
            .clipToBounds()
            .graphicsLayer {
                rotationY = rotationYDegrees
                // cameraDistance 不小于视图宽度，避免畸变
                cameraDistance = size.width * cameraDistanceFactor
            },
        contentAlignment = Alignment.Center,
    ) {
        LyricsPanelHost(
            onClick = {},
            fontSize = landscapeLayout.fontSizeSp.sp,
            contentColor = Color.White,
            visibleLines = landscapeLayout.visibleLines,
            lineSpacing = landscapeLayout.lineSpacingDp.dp,
            fadeLines = landscapeLayout.fadeLines,
            fadeInsetLines = landscapeLayout.fadeInsetLines,
            onVerticalFling = onVerticalFling,
            playbackState = playbackState,
        )
    }
}

// 封面占左栏短边 75%，留出羽化过渡带
private const val LANDSCAPE_COVER_FRACTION = 0.75f
