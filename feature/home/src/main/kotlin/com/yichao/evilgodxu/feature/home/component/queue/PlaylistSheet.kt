package com.yichao.evilgodxu.feature.home.component.queue

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.core.data.playback.queue.PlaylistSortField
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.playlist.PlaylistSource
import com.yichao.evilgodxu.core.data.playlist.PlaylistStore
import com.yichao.evilgodxu.core.data.sharing.RingtoneUsage
import com.yichao.evilgodxu.core.data.sharing.shareTrack
import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.core.permission.ensureTrackFileWritable
import com.yichao.evilgodxu.core.ui.QueueCoverPreload
import com.yichao.evilgodxu.core.ui.immersiveBackdrop
import com.yichao.evilgodxu.core.ui.rememberWindowLandscape
import com.yichao.evilgodxu.core.ui.theme.AppShape
import com.yichao.evilgodxu.feature.home.R
import com.yichao.evilgodxu.feature.home.component.RemoveTrackDialog
import com.yichao.evilgodxu.feature.home.component.permission.rememberAllFilesAccessRequest
import com.yichao.evilgodxu.feature.home.component.player.libraryEmptyHint
import com.yichao.evilgodxu.feature.home.component.player.textRes
import kotlinx.coroutines.delay

// 竖屏半屏、横屏满高；竖屏搜索输入时扩展满高
private const val PORTRAIT_SHEET_HEIGHT_FRACTION = 0.5f
private const val FULL_SHEET_HEIGHT_FRACTION = 1f

internal fun playlistSheetHeightFraction(isLandscape: Boolean, searchExpanded: Boolean): Float =
    if (isLandscape || searchExpanded) FULL_SHEET_HEIGHT_FRACTION else PORTRAIT_SHEET_HEIGHT_FRACTION

// 无状态播放列表面板：点击遮罩或关闭按钮收起；数据与动作由 PlaylistSheetHost 传入
@Composable
internal fun PlaylistSheet(
    visible: Boolean,
    uiState: PlaylistSheetUiState,
    // 授权状态，用于区分空列表成因
    mediaAudioGranted: Boolean,
    playbackState: MusicPlaybackState,
    playlistStore: PlaylistStore,
    onDismiss: () -> Unit,
    // 「查看频谱」：跳转频谱页
    onViewSpectrum: (Long) -> Unit,
    // 「编辑元数据」：跳转元数据页
    onEditMetadata: (Long) -> Unit,
    onRefresh: () -> Unit,
    onSortFieldSelected: (PlaylistSortField) -> Unit,
    onSortDirectionToggled: () -> Unit,
    onSourceSwitchSelected: (PlaylistSource?) -> Unit,
    onTrackClick: (Int) -> Unit,
    onFavoriteClick: (Long) -> Unit,
    onPlayNextClick: (MusicTrack) -> Unit,
    onDeleteTrack: (MusicTrack) -> Unit,
) {
    val context = LocalContext.current
    val requestAllFilesAccess = rememberAllFilesAccessRequest()
    // 竖屏半屏，搜索输入时与键盘同步扩展全屏；横屏恒全高
    val isPortrait = !rememberWindowLandscape()
    var searchFocused by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val targetHeightFraction = playlistSheetHeightFraction(
        isLandscape = !isPortrait,
        searchExpanded = isPortrait && searchFocused,
    )
    val sheetHeightFraction by animateFloatAsState(
        targetValue = targetHeightFraction,
        animationSpec = tween(300),
        label = "playlist_sheet_height",
    )
    LaunchedEffect(visible, isPortrait) {
        if (!visible || !isPortrait) {
            searchFocused = false
            if (!visible) focusManager.clearFocus()
        }
    }
    // 菜单高上限＝面板高 × 80%，超出在菜单内滚动。
    // 组件还会按锚点下方空间再收紧，避免翻转。
    val sortMenuMaxHeight =
        LocalWindowInfo.current.containerDpSize.height * targetHeightFraction * 0.8f
    // 歌单副标题点击后的快捷切换弹层
    var showSwitcher by remember { mutableStateOf(false) }
    val tracks = uiState.tracks
    // 长按删除目标：非空时显示确认弹窗
    var deleteTrack by remember { mutableStateOf<MusicTrack?>(null) }
    // 右滑高级菜单目标：非空时显示菜单对话框
    var advancedTrack by remember { mutableStateOf<MusicTrack?>(null) }
    // 归属目标：非空时归属弹窗，勾选即时增删
    var playlistTarget by remember { mutableStateOf<MusicTrack?>(null) }
    // 铃声请求，授权往返后自动续做
    var soundRequest by remember { mutableStateOf<DefaultSoundRequest?>(null) }
    val shareChooserTitle = stringResource(R.string.playlist_advanced_menu_share)
    // 预读整份列表歌词由 ViewModel 触发，这里只记录 id 序列供列表定位
    val playlistTrackIds = remember(tracks) { tracks.map { it.id } }
    // 进首页即预取歌曲封面，不等面板展开
    QueueCoverPreload(
        tracks = tracks,
        currentTrackId = uiState.currentTrackId,
    )
    Box(Modifier.fillMaxSize()) {
        // 遮罩，点击收起
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.4f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
            )
        }
        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(animationSpec = tween(300)) { it } + fadeIn(),
            exit = slideOutVertically(animationSpec = tween(300)) { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    // 竖屏扩展全屏时避开状态栏，状态栏区域仍透出压暗背景保证图标可读
                    .then(if (isPortrait) Modifier.statusBarsPadding() else Modifier)
                    .fillMaxHeight(sheetHeightFraction)
                    .immersiveBackdrop(AppShape.SheetTop, MaterialTheme.colorScheme.surface)
                    // 内边距只给左右与顶部，底部留白会露出色带
                    .padding(start = 12.dp, end = 12.dp, top = 10.dp)
                    // 只避让键盘；导航栏已隐藏，预留高度只会留色带
                    .imePadding(),
            ) {
                // 等滑入动画完成再定位当前曲目，避免卡顿
                var playlistSettled by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    playlistSettled = false
                    delay(PLAYLIST_EXPAND_ANIM_MS)
                    playlistSettled = true
                }
                PlaylistSheetHeader(
                    trackCount = tracks.size,
                    viewedName = uiState.viewedName,
                    followsQueue = uiState.followsQueue,
                    isScanning = uiState.isScanning,
                    playlistSortField = uiState.playlistSortField,
                    playlistSortDescending = uiState.playlistSortDescending,
                    sortMenuMaxHeight = sortMenuMaxHeight,
                    onOpenSwitcher = { showSwitcher = true },
                    onRefresh = onRefresh,
                    onSortFieldSelected = onSortFieldSelected,
                    onSortDirectionToggled = onSortDirectionToggled,
                    onDismiss = onDismiss,
                )
                Spacer(Modifier.height(4.dp))
                if (uiState.isScanning) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                    }
                } else if (tracks.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(
                                libraryEmptyHint(mediaAudioGranted, uiState.isScanning).textRes
                            ),
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    PlaylistSheetList(
                        tracks = tracks,
                        currentTrackId = uiState.currentTrackId,
                        queuedIds = uiState.queuedIds,
                        playlistSettled = playlistSettled,
                        playlistTrackIds = playlistTrackIds,
                        searchFocused = searchFocused,
                        onSearchFocusChanged = { searchFocused = it },
                        onTrackClick = onTrackClick,
                        onFavoriteClick = onFavoriteClick,
                        onPlayNextClick = onPlayNextClick,
                        onDismiss = onDismiss,
                        onLongPressTrack = { track ->
                            // 删文件需权限，无权限先申请再弹框
                            if (ensureTrackFileWritable(requestAllFilesAccess)) deleteTrack = track
                        },
                        onSwipePlaylist = { playlistTarget = it },
                        onSwipeAdvanced = { advancedTrack = it },
                    )
                }
            }
        }
        PlaylistSwitcher(
            visible = showSwitcher,
            uiState = uiState,
            currentKey = uiState.viewedKey,
            onSwitch = onSourceSwitchSelected,
            onDismiss = { showSwitcher = false },
        )
        RemoveTrackDialog(
            track = deleteTrack,
            titleRes = R.string.music_panel_delete_title,
            messageRes = R.string.music_panel_delete_message,
            confirmRes = R.string.music_panel_delete_confirm,
            onConfirm = { track ->
                onDeleteTrack(track)
                deleteTrack = null
            },
            onDismiss = { deleteTrack = null },
        )
        TrackPlaylistDialogHost(
            track = playlistTarget,
            onDismiss = { playlistTarget = null },
            playbackState = playbackState,
            playlistStore = playlistStore,
        )
        TrackAdvancedMenuDialog(
            visible = advancedTrack != null,
            actionsEnabled = advancedTrack?.isLocalAudioSource == true,
            onShare = {
                advancedTrack?.let { shareTrack(context, it, shareChooserTitle) }
                advancedTrack = null
            },
            onSetRingtone = {
                advancedTrack?.let { soundRequest = DefaultSoundRequest(it, RingtoneUsage.RINGTONE) }
                advancedTrack = null
            },
            onSetAlarm = {
                advancedTrack?.let { soundRequest = DefaultSoundRequest(it, RingtoneUsage.ALARM) }
                advancedTrack = null
            },
            onViewSpectrum = {
                // 先收起面板再跳转，返回不停在展开面板
                val target = advancedTrack
                advancedTrack = null
                if (target != null) {
                    onDismiss()
                    onViewSpectrum(target.id)
                }
            },
            onEditMetadata = {
                // 先收起再跳转，返回不停在展开面板
                val target = advancedTrack
                advancedTrack = null
                if (target != null) {
                    onDismiss()
                    onEditMetadata(target.id)
                }
            },
            onDismiss = { advancedTrack = null },
        )
        // 安装不依赖对话框，面板收起仍续做
        DefaultSoundInstallerHost(
            request = soundRequest,
            onRequestChange = { soundRequest = it },
        )
    }
}

// 展开动画 300ms，完成后才滚动定位
private const val PLAYLIST_EXPAND_ANIM_MS = 300L
