package com.yichao.evilgodxu.screens.home.compact.player

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.yichao.evilgodxu.theme.AppAlpha
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.data.music.panel.applyLocalLyrics
import com.yichao.evilgodxu.data.music.panel.applyLyricsCandidate
import com.yichao.evilgodxu.data.music.panel.searchLyricsCandidates
import com.yichao.evilgodxu.R
import com.yichao.evilgodxu.permission.ensureTrackFileWritable
import com.yichao.evilgodxu.permission.rememberAllFilesAccessRequest
import com.yichao.evilgodxu.navigation.LocalIsTopLayer
import com.yichao.evilgodxu.screens.home.component.dialog.LosslessUpgradeDialog
import com.yichao.evilgodxu.screens.home.component.analysis.LibraryAnalysisController
import com.yichao.evilgodxu.screens.home.component.analysis.LibraryAnalysisSheet
import com.yichao.evilgodxu.screens.home.component.queue.PlaylistSheet
import com.yichao.evilgodxu.screens.home.component.player.PlayerControls
import com.yichao.evilgodxu.screens.home.component.player.VolumeSwipeHud
import com.yichao.evilgodxu.screens.home.component.player.rememberVolumeSwipeState
import com.yichao.evilgodxu.ui.component.player.currentTrackNeedsLosslessUpgrade
import com.yichao.evilgodxu.ui.component.player.MusicErrorBanner
import com.yichao.evilgodxu.ui.component.player.ProgressSection
import com.yichao.evilgodxu.ui.component.player.LyricsRefreshDialog
import com.yichao.evilgodxu.ui.component.menuEdgePositionProvider
import com.yichao.evilgodxu.ui.component.immersiveBackdrop
import com.yichao.evilgodxu.ui.component.PlayModeSelectionScrim
import kotlinx.coroutines.launch
import com.yichao.evilgodxu.LocalPlaybackState

// 竖屏播放器：封面 + 歌词 + 信息 + 控制栏
@Composable
internal fun PortraitPlayer(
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
    val playbackState = LocalPlaybackState.current

    // 弹层展开时返回键收起；被压住时让出
    BackHandler(
        enabled = LocalIsTopLayer.current &&
            (playlistVisible || libraryAnalysis.visible)
    ) {
        when {
            libraryAnalysis.visible -> libraryAnalysis.dismiss()
            else -> onPlaylistVisibilityChange(false)
        }
    }

    // 进度由全局 ticker 驱动

    val context = LocalContext.current
    val requestAllFilesAccess = rememberAllFilesAccessRequest()

    // 复用播放器的歌词刷新能力
    val scope = rememberCoroutineScope()
    val lyricsRefreshFailedMessage = stringResource(R.string.music_panel_lyrics_refresh_failed)
    var showLyricsRefresh by remember { mutableStateOf(false) }
    var selectedLyricsCandidate by remember { mutableStateOf<NeteaseSongSearchResult?>(null) }
    var lyricsTargetId by remember { mutableStateOf<Long?>(null) }
    // 歌词长按菜单与本地歌词导入状态
    var showLyricsMenu by remember { mutableStateOf(false) }
    var lyricsImportFailed by remember { mutableStateOf(false) }
    val lyricsImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            val track = playbackState.currentTrack
            if (track != null) {
                scope.launch {
                    lyricsImportFailed = !applyLocalLyrics(context, playbackState, track, uri)
                }
            }
        }
    }
    var showLosslessUpgrade by remember { mutableStateOf(false) }
    // 模式展开态；点其它区域或选定后收起
    var playModeSelectorExpanded by remember { mutableStateOf(false) }
    // 播放键横向滑动调音量，浮层贴左侧竖向显示
    val volumeSwipe = rememberVolumeSwipeState(playbackState)
    // 控制栏实测高度，遮罩据此剔除该区域
    var controlsHeightPx by remember { mutableIntStateOf(0) }

    // 底部避让取固定留白与导航栏高度的较大者。
    // 系统栏通常已隐藏；多窗口下导航栏覆盖留白，避免控制栏被压住。
    val navigationBarBottom = with(LocalDensity.current) {
        WindowInsets.navigationBars.getBottom(this).toDp()
    }
    val bottomClearance = maxOf(BottomBarClearance, navigationBarBottom)

    // 三组由 SpaceBetween 分配余量
    // 余量只落在两处间隙，不拉伸封面，也不在底部堆空带。
    BoxWithConstraints(modifier = modifier) {
        // 封面正方形边长：全宽
        val coverSquare = maxWidth
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // 封面全宽置顶，仅下缘渐隐；不强制填充，高度上限为全宽正方形
            PortraitCoverSection(
                playbackState = playbackState,
                topBarInset = topBarInset,
                swipePreviewText = swipePreviewText,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(max = coverSquare),
            )
            PortraitLyricsSection(
                playbackState = playbackState,
                mediaAudioGranted = mediaAudioGranted,
                onVerticalFling = onVerticalFling,
                onLongPress = {
                    // 菜单各项都要写文件，无权限先申请再展开
                    val track = playbackState.currentTrack
                    if (track != null && ensureTrackFileWritable(requestAllFilesAccess)) {
                        showLyricsMenu = true
                    }
                },
                menuContent = {
                    LyricsContextMenu(
                        visible = showLyricsMenu,
                        onEditMetadata = {
                            showLyricsMenu = false
                            playbackState.currentTrack?.let { onOpenMetadata(it.id) }
                        },
                        onOnlineSearch = {
                            showLyricsMenu = false
                            lyricsTargetId = playbackState.currentTrack?.id
                            showLyricsRefresh = true
                            playbackState.currentTrack?.let { track ->
                                scope.launch { searchLyricsCandidates(playbackState, track, playbackState.lyricsRefreshSource) }
                            }
                        },
                        onLocalImport = {
                            showLyricsMenu = false
                            lyricsImportLauncher.launch("*/*")
                        },
                        onDismiss = { showLyricsMenu = false },
                    )
                },
            )

            // 信息 + 进度 + 控制栏贴底，底部留避让
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = bottomClearance),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PortraitTrackInfoSection(
                    playbackState = playbackState,
                    onOpenOnlineSearch = onOpenOnlineSearch,
                    onOpenArtistPlaylist = onOpenArtistPlaylist,
                )
                // 艺术家与音频格式条间距
                Spacer(Modifier.height(8.dp))
                // 收窄 15%，与封面羽化带对齐
                Box(
                    modifier = Modifier.fillMaxWidth(0.85f),
                ) {
                    ProgressSection(
                        playbackState = playbackState,
                        contentColor = Color.White,
                        onFormatClick = {
                            if (currentTrackNeedsLosslessUpgrade(playbackState)) {
                                showLosslessUpgrade = true
                            }
                        },
                    )
                }
                // 进度条与控制栏间距
                Spacer(Modifier.height(8.dp))
                Box(modifier = Modifier.onGloballyPositioned { controlsHeightPx = it.size.height }) {
                    PlayerControls(
                        playbackState = playbackState,
                        volumeSwipe = volumeSwipe,
                        modeSelectorExpanded = playModeSelectorExpanded,
                        onModeSelectorExpandedChange = { playModeSelectorExpanded = it },
                        onPlaylistClick = { onPlaylistVisibilityChange(!playlistVisible) },
                        onPlaylistLongClick = { libraryAnalysis.open() },
                        onPlayPauseSwipeUp = onAudioInfoOpen,
                        onPlaylistSwipeUp = { onPlaylistVisibilityChange(true) },
                    )
                }
            }
        }

        // 模式遮罩盖住控制栏以上，其余点击即收起
        PlayModeSelectionScrim(
            visible = playModeSelectorExpanded,
            onDismiss = { playModeSelectorExpanded = false },
            modifier = Modifier.padding(
                bottom = bottomClearance + with(LocalDensity.current) { controlsHeightPx.toDp() },
            ),
        )

        VolumeSwipeHud(
            state = volumeSwipe,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 12.dp),
        )

        PlaylistSheet(
            visible = playlistVisible,
            playbackState = playbackState,
            mediaAudioGranted = mediaAudioGranted,
            onDismiss = { onPlaylistVisibilityChange(false) },
            onViewSpectrum = onOpenSpectrum,
            onEditMetadata = onOpenMetadata,
        )

        LibraryAnalysisSheet(
            visible = libraryAnalysis.visible,
            playbackState = playbackState,
            analysis = libraryAnalysis,
            onDismiss = { libraryAnalysis.dismiss() },
        )

        // 音频信息条点击触发的无损升级确认对话框
        LosslessUpgradeDialog(
            visible = showLosslessUpgrade,
            playbackState = playbackState,
            onDismiss = { showLosslessUpgrade = false },
        )

        LyricsRefreshDialog(
            visible = showLyricsRefresh,
            track = playbackState.currentTrack,
            playbackState = playbackState,
            selectedId = selectedLyricsCandidate?.id,
            context = context,
            onCandidateSelected = { selectedLyricsCandidate = it },
            onSourceSelected = { source ->
                val track = playbackState.currentTrack
                if (track != null && track.id == lyricsTargetId && source != playbackState.lyricsRefreshSource) {
                    playbackState.setLyricsRefreshSource(source)
                    selectedLyricsCandidate = null
                    scope.launch { searchLyricsCandidates(playbackState, track, source) }
                }
            },
            onRefresh = {
                val track = playbackState.currentTrack
                if (track != null && track.id == lyricsTargetId) {
                    selectedLyricsCandidate = null
                    scope.launch { searchLyricsCandidates(playbackState, track, playbackState.lyricsRefreshSource) }
                }
            },
            onConfirm = {
                val candidate = selectedLyricsCandidate
                val track = playbackState.currentTrack
                if (candidate != null && track != null && track.id == lyricsTargetId) scope.launch {
                    val success = applyLyricsCandidate(context, playbackState, track, candidate)
                    if (success) {
                        showLyricsRefresh = false
                        selectedLyricsCandidate = null
                        playbackState.setLyricsCandidates(emptyList())
                    } else {
                        playbackState.setLyricsRefreshError(lyricsRefreshFailedMessage)
                    }
                }
            },
            onCancel = {
                showLyricsRefresh = false
                selectedLyricsCandidate = null
                playbackState.setLyricsCandidates(emptyList())
                playbackState.setLyricsRefreshError(null)
            },
        )

        if (lyricsImportFailed) {
            MusicErrorBanner(
                message = stringResource(R.string.music_panel_local_lyrics_failed),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(start = 16.dp, top = topBarInset + 10.dp, end = 16.dp),
                onDismiss = { lyricsImportFailed = false },
            )
        }
    }
}

// 歌词长按菜单：三项平铺
@Composable
private fun LyricsContextMenu(
    visible: Boolean,
    onEditMetadata: () -> Unit,
    onOnlineSearch: () -> Unit,
    onLocalImport: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (visible) {
        Popup(
            properties = PopupProperties(
                focusable = true,
                dismissOnBackPress = true,
                dismissOnClickOutside = true,
            ),
            onDismissRequest = onDismiss,
            popupPositionProvider = menuEdgePositionProvider(atTop = false),
        ) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .immersiveBackdrop(
                        shape = RoundedCornerShape(8.dp),
                        baseColor = MaterialTheme.colorScheme.surfaceVariant,
                        baseAlpha = AppAlpha.ImmersiveDialog,
                    ),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    LyricsMenuItem(
                        text = stringResource(R.string.music_panel_search_title),
                        onClick = onOnlineSearch,
                    )
                    LyricsMenuItem(
                        text = stringResource(R.string.music_panel_local_lyrics),
                        onClick = onLocalImport,
                    )
                    LyricsMenuItem(
                        text = stringResource(R.string.music_panel_edit_mode),
                        onClick = onEditMetadata,
                    )
                }
            }
        }
    }
}

// 菜单项
@Composable
private fun LyricsMenuItem(
    text: String,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = Color.Transparent,
        onClick = onClick,
    ) {
        Text(
            text = text,
            color = MaterialTheme.colorScheme.primary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
        )
    }
}

// 固定底部留白 24dp，兼作小窗控制条避让；留白恒定
private val BottomBarClearance = 24.dp
