package com.yichao.evilgodxu.feature.home.component.player.portrait

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.yichao.evilgodxu.core.data.library.PlaylistRefresher
import com.yichao.evilgodxu.core.data.metadata.MetadataEnricher
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.playlist.AlbumOrderStore
import com.yichao.evilgodxu.core.data.playlist.ArtistOrderStore
import com.yichao.evilgodxu.core.data.playlist.FavoriteOrderStore
import com.yichao.evilgodxu.core.data.playlist.PlaylistStore
import com.yichao.evilgodxu.core.data.proxy.ProxySourceStore
import com.yichao.evilgodxu.core.model.MusicSearchSource
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.core.permission.ensureTrackFileWritable
import com.yichao.evilgodxu.core.ui.ImmersiveMenuSurface
import com.yichao.evilgodxu.core.ui.LocalIsTopLayer
import com.yichao.evilgodxu.core.ui.PlayModeSelectionScrim
import com.yichao.evilgodxu.core.ui.menuEdgePositionProvider
import com.yichao.evilgodxu.feature.home.R
import com.yichao.evilgodxu.feature.home.component.analysis.LibraryAnalysisController
import com.yichao.evilgodxu.feature.home.component.analysis.LibraryAnalysisSheetHost
import com.yichao.evilgodxu.feature.home.component.cover.PortraitCoverSectionHost
import com.yichao.evilgodxu.feature.home.component.dialog.LosslessUpgradeDialogHost
import com.yichao.evilgodxu.feature.home.component.dialog.LyricsRefreshUiState
import com.yichao.evilgodxu.feature.home.component.lyrics.PortraitLyricsSectionHost
import com.yichao.evilgodxu.feature.home.component.permission.rememberAllFilesAccessRequest
import com.yichao.evilgodxu.feature.home.component.player.LyricsRefreshDialog
import com.yichao.evilgodxu.feature.home.component.player.MusicErrorBanner
import com.yichao.evilgodxu.feature.home.component.player.PlayerControlsHost
import com.yichao.evilgodxu.feature.home.component.player.PortraitPlayerUiState
import com.yichao.evilgodxu.feature.home.component.player.PortraitTrackInfoSectionHost
import com.yichao.evilgodxu.feature.home.component.player.VolumeSwipeHud
import com.yichao.evilgodxu.feature.home.component.player.playerBottomClearance
import com.yichao.evilgodxu.feature.home.component.player.rememberVolumeSwipeState
import com.yichao.evilgodxu.feature.home.component.progress.ProgressSectionHost
import com.yichao.evilgodxu.feature.home.component.queue.PlaylistSheetHost

// 无状态竖屏播放器：封面 + 歌词 + 信息 + 控制栏；状态与动作由 PortraitPlayerHost 传入
@Composable
internal fun PortraitPlayer(
    modifier: Modifier = Modifier,
    // 授权状态，用于区分空态文案
    mediaAudioGranted: Boolean,
    // 顶部避让高度（状态栏）：错误横幅避让基准
    topBarInset: Dp,
    // 纵向切歌预览提示：滑动未松手时显示于专辑封面底部
    swipePreviewText: String?,
    // 快速滑动切歌出口，true 为下一曲
    onVerticalFling: ((next: Boolean) -> Unit)?,
    // 曲库格式分析对话框显隐：常驻首页层
    libraryAnalysis: LibraryAnalysisController,
    // 播放列表显隐，显示时禁用纵向切歌
    playlistVisible: Boolean,
    onPlaylistVisibilityChange: (Boolean) -> Unit,
    // 上滑播放键唤出音频信息
    onAudioInfoOpen: () -> Unit,
    onOpenOnlineSearch: (String) -> Unit,
    // 点击歌手信息：跳转到该歌手的歌单页
    onOpenArtistPlaylist: (String) -> Unit,
    // 「查看频谱」：跳转频谱页
    onOpenSpectrum: (Long) -> Unit,
    // 「编辑元数据」：跳转元数据页
    onOpenMetadata: (Long) -> Unit,
    uiState: PortraitPlayerUiState,
    lyricsRefreshState: LyricsRefreshUiState,
    playbackState: MusicPlaybackState,
    playlistStore: PlaylistStore,
    artistOrderStore: ArtistOrderStore,
    albumOrderStore: AlbumOrderStore,
    favoriteOrderStore: FavoriteOrderStore,
    proxySourceStore: ProxySourceStore,
    metadataEnricher: MetadataEnricher,
    playlistRefresher: PlaylistRefresher,
    onOpenLyricsMenu: () -> Unit,
    onDismissLyricsMenu: () -> Unit,
    onLocalLyricsPicked: (Uri) -> Unit,
    onImportFailedDismissed: () -> Unit,
    onLyricsRefreshOpen: () -> Unit,
    onLyricsRefreshCandidateSelected: (NeteaseSongSearchResult) -> Unit,
    onLyricsRefreshSourceSelected: (MusicSearchSource) -> Unit,
    onLyricsRefreshRefresh: () -> Unit,
    onLyricsRefreshConfirm: () -> Unit,
    onLyricsRefreshCancel: () -> Unit,
) {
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

    val lyricsImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) onLocalLyricsPicked(uri)
    }
    var showLosslessUpgrade by remember { mutableStateOf(false) }
    // 模式展开态；点其它区域或选定后收起
    var playModeSelectorExpanded by remember { mutableStateOf(false) }
    // 播放键横向滑动调音量，浮层贴左侧竖向显示
    val volumeSwipe = rememberVolumeSwipeState(playbackState = playbackState)
    // 控制栏实测高度，遮罩据此剔除该区域
    var controlsHeightPx by remember { mutableIntStateOf(0) }

    // 按可见导航栏底部 inset 避让，导航栏隐藏时保留最小留白
    val navigationBarBottom = with(LocalDensity.current) {
        WindowInsets.navigationBars.getBottom(this).toDp()
    }
    val bottomClearance = playerBottomClearance(navigationBarBottom)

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
            PortraitCoverSectionHost(
                topBarInset = topBarInset,
                swipePreviewText = swipePreviewText,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(max = coverSquare),
                    playbackState = playbackState,
                    proxySourceStore = proxySourceStore,
            )
            PortraitLyricsSectionHost(
                mediaAudioGranted = mediaAudioGranted,
                onVerticalFling = onVerticalFling,
                onLongPress = {
                    // 菜单各项都要写文件，无权限先申请再展开
                    if (uiState.currentTrackId != null && ensureTrackFileWritable(requestAllFilesAccess)) {
                        onOpenLyricsMenu()
                    }
                },
                menuContent = {
                    LyricsContextMenu(
                        visible = uiState.lyricsMenuVisible,
                        onViewSpectrum = {
                            onDismissLyricsMenu()
                            uiState.currentTrackId?.let(onOpenSpectrum)
                        },
                        onEditMetadata = {
                            onDismissLyricsMenu()
                            uiState.currentTrackId?.let(onOpenMetadata)
                        },
                        onOnlineSearch = {
                            onDismissLyricsMenu()
                            onLyricsRefreshOpen()
                        },
                        onLocalImport = {
                            onDismissLyricsMenu()
                            lyricsImportLauncher.launch("*/*")
                        },
                        onDismiss = onDismissLyricsMenu,
                    )
                },
                playbackState = playbackState,
            )

            // 信息 + 进度 + 控制栏贴底，底部留避让
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = bottomClearance),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PortraitTrackInfoSectionHost(
                    onOpenOnlineSearch = onOpenOnlineSearch,
                    onOpenArtistPlaylist = onOpenArtistPlaylist,
                    playbackState = playbackState,
                )
                // 艺术家与音频格式条间距
                Spacer(Modifier.height(8.dp))
                // 收窄 15%，与封面羽化带对齐
                Box(
                    modifier = Modifier.fillMaxWidth(0.85f),
                ) {
                    ProgressSectionHost(
                        contentColor = Color.White,
                        onRequestLosslessUpgrade = { showLosslessUpgrade = true },
                        playbackState = playbackState,
                    )
                }
                // 进度条与控制栏间距
                Spacer(Modifier.height(8.dp))
                Box(modifier = Modifier.onGloballyPositioned { controlsHeightPx = it.size.height }) {
                    PlayerControlsHost(
                        volumeSwipe = volumeSwipe,
                        modeSelectorExpanded = playModeSelectorExpanded,
                        onModeSelectorExpandedChange = { playModeSelectorExpanded = it },
                        onPlaylistClick = { onPlaylistVisibilityChange(!playlistVisible) },
                        onPlaylistLongClick = { libraryAnalysis.open() },
                        onPlayPauseSwipeUp = onAudioInfoOpen,
                        onPlaylistSwipeUp = { onPlaylistVisibilityChange(true) },
                        playbackState = playbackState,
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

        LibraryAnalysisSheetHost(
            visible = libraryAnalysis.visible,
            onDismiss = { libraryAnalysis.dismiss() },
            playbackState = playbackState,
            metadataEnricher = metadataEnricher,
        )

        // 音频信息条点击触发的无损升级确认对话框
        LosslessUpgradeDialogHost(
            visible = showLosslessUpgrade,
            onDismiss = { showLosslessUpgrade = false },
            playbackState = playbackState,
            proxySourceStore = proxySourceStore,
        )

        LyricsRefreshDialog(
            visible = lyricsRefreshState.visible && lyricsRefreshState.currentTrackId != null,
            searching = lyricsRefreshState.isSearching,
            candidates = lyricsRefreshState.candidates,
            features = lyricsRefreshState.features,
            source = lyricsRefreshState.source,
            selectedId = lyricsRefreshState.selectedCandidateId,
            error = lyricsRefreshState.error,
            onCandidateSelected = onLyricsRefreshCandidateSelected,
            onSourceSelected = onLyricsRefreshSourceSelected,
            onRefresh = onLyricsRefreshRefresh,
            onConfirm = onLyricsRefreshConfirm,
            onCancel = onLyricsRefreshCancel,
            proxySourceStore = proxySourceStore,
        )

        if (uiState.lyricsImportFailed) {
            MusicErrorBanner(
                message = stringResource(R.string.music_panel_local_lyrics_failed),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(start = 16.dp, top = topBarInset + 10.dp, end = 16.dp),
                onDismiss = onImportFailedDismissed,
            )
        }
    }
}

// 歌词长按菜单：四项平铺
@Composable
private fun LyricsContextMenu(
    visible: Boolean,
    onViewSpectrum: () -> Unit,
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
            ImmersiveMenuSurface {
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
                    LyricsMenuItem(
                        text = stringResource(R.string.playlist_advanced_menu_spectrum),
                        onClick = onViewSpectrum,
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
