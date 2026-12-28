package com.yichao.evilgodxu.feature.home.plugin

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.core.data.playback.queue.PlaylistSortField
import com.yichao.evilgodxu.core.data.playlist.PlaylistSource
import com.yichao.evilgodxu.core.data.playlist.albumGroups
import com.yichao.evilgodxu.core.data.playlist.artistGroups
import com.yichao.evilgodxu.core.data.playlist.smartTrackCount
import com.yichao.evilgodxu.core.data.sharing.RingtoneUsage
import com.yichao.evilgodxu.core.data.sharing.shareTrack
import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.core.model.SmartPlaylistType
import com.yichao.evilgodxu.core.permission.ensureTrackFileWritable
import com.yichao.evilgodxu.core.permission.rememberAllFilesAccessRequest
import com.yichao.evilgodxu.core.ui.AppIcons
import com.yichao.evilgodxu.core.ui.rememberSystemThumbnail
import com.yichao.evilgodxu.feature.home.LocalHomeDependencies
import com.yichao.evilgodxu.feature.home.R
import com.yichao.evilgodxu.feature.home.component.RemoveTrackDialog
import com.yichao.evilgodxu.feature.home.component.queue.DefaultSoundInstallerHost
import com.yichao.evilgodxu.feature.home.component.queue.DefaultSoundRequest
import com.yichao.evilgodxu.feature.home.component.queue.PlaybackPlaylistSheetSource
import com.yichao.evilgodxu.feature.home.component.queue.PlaylistSheetUiState
import com.yichao.evilgodxu.feature.home.component.queue.PlaylistSheetViewModel
import androidx.compose.ui.window.Dialog
import com.yichao.evilgodxu.feature.home.component.queue.searchPlaylistTracks
import kotlinx.coroutines.delay

private val PaperBg = Color(0xFFECEBE6)
private val PaperFg = Color(0xFF191919)
private val PaperMu = Color(0xFF6E6D68)
private val PaperLn = Color(0xFFC4C2BB)
private val PaperUnselected = Color(0xFFB4B2AB)

private val PaperSortIcon: ImageVector = ImageVector.Builder(
    name = "PaperSort", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f,
).apply {
    addPath(
        pathData = addPathNodes("M3 18h6v-2H3v2zM3 6v2h18V6H3zm0 7h12v-2H3v2z"),
        fill = SolidColor(Color.Black),
    )
}.build()

@Composable
private fun rememberPaperPlaylistViewModel(): PlaylistSheetViewModel {
    val context = LocalContext.current.applicationContext
    val deps = LocalHomeDependencies.current
    return viewModel(
        factory = viewModelFactory {
            initializer {
                PlaylistSheetViewModel(
                    PlaybackPlaylistSheetSource(
                        playbackState = deps.playbackState,
                        context = context,
                        playlistStore = deps.playlistStore,
                        albumOrderStore = deps.albumOrderStore,
                        artistOrderStore = deps.artistOrderStore,
                        favoriteOrderStore = deps.favoriteOrderStore,
                        metadataEnricher = deps.metadataEnricher,
                        playlistRefresher = deps.playlistRefresher,
                    ),
                )
            }
        },
    )
}

@Composable
private fun paperTextStyle(size: Float, color: Color, family: FontFamily, weight: FontWeight? = null) =
    TextStyle(fontSize = size.sp, lineHeight = (size * 1.36f).sp, color = color, fontFamily = family, fontWeight = weight)

@Composable
private fun PaperLine() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(PaperLn))
}

private fun sortFieldLabelRes(field: PlaylistSortField): Int = when (field) {
    PlaylistSortField.DEFAULT -> R.string.music_panel_sort_default
    PlaylistSortField.FAVORITE -> R.string.music_panel_sort_by_favorite
    PlaylistSortField.MODIFIED_TIME -> R.string.music_panel_sort_modified
    PlaylistSortField.TITLE -> R.string.music_panel_sort_by_title
    PlaylistSortField.ARTIST -> R.string.music_panel_sort_by_artist
    PlaylistSortField.ALBUM -> R.string.music_panel_sort_by_album
    PlaylistSortField.DURATION -> R.string.music_panel_sort_by_duration
}

internal const val PaperQueueCollapsedFraction = 0.5f
internal const val PaperQueueSearchExpandedFraction = 0.85f

internal fun paperQueueTargetFraction(searchExpanded: Boolean): Float =
    if (searchExpanded) PaperQueueSearchExpandedFraction else PaperQueueCollapsedFraction

/** 搜索展开期间键盘曾弹出、随后被系统收起时，同步收回搜索框以恢复原面板高度。 */
internal fun shouldCollapseQueueSearchForIme(
    searchExpanded: Boolean,
    sawImeVisible: Boolean,
    imeVisible: Boolean,
): Boolean = searchExpanded && sawImeVisible && !imeVisible

/**
 * 功能与忆潮原生播放列表弹窗一致、外观为 Monaria 纸墨风格的播放队列面板。
 * 次级能力（歌单切换、删除确认、归属歌单、高级菜单、铃声/闹钟安装）直接复用原生组件。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MonariaQueuePanel(
    onDismiss: () -> Unit,
    onViewSpectrum: (Long) -> Unit,
    onEditMetadata: (Long) -> Unit,
    fontFamily: FontFamily,
) {
    val viewModel = rememberPaperPlaylistViewModel()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val requestAllFilesAccess = rememberAllFilesAccessRequest()
    val containerHeight = LocalWindowInfo.current.containerDpSize.height

    var searchExpanded by remember { mutableStateOf(false) }
    var sawImeVisible by remember { mutableStateOf(false) }
    val searchState = rememberTextFieldState()
    val searchQuery = searchState.text.toString()
    val searchFocusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > 0

    LaunchedEffect(imeVisible, searchExpanded) {
        if (!searchExpanded) {
            sawImeVisible = false
            return@LaunchedEffect
        }
        if (imeVisible) {
            sawImeVisible = true
        } else if (shouldCollapseQueueSearchForIme(searchExpanded, sawImeVisible, imeVisible)) {
            searchExpanded = false
            searchState.edit { replace(0, length, "") }
            focusManager.clearFocus()
            keyboardController?.hide()
        }
    }
    BackHandler(enabled = searchExpanded) {
        searchExpanded = false
        searchState.edit { replace(0, length, "") }
        focusManager.clearFocus()
        keyboardController?.hide()
    }
    LaunchedEffect(searchExpanded) {
        if (searchExpanded) {
            delay(60)
            try {
                searchFocusRequester.requestFocus()
            } catch (_: IllegalStateException) {
            }
            keyboardController?.show()
            delay(140)
            try {
                searchFocusRequester.requestFocus()
            } catch (_: IllegalStateException) {
            }
            keyboardController?.show()
        } else {
            keyboardController?.hide()
        }
    }
    DisposableEffect(Unit) {
        onDispose { keyboardController?.hide() }
    }
    var showSortMenu by remember { mutableStateOf(false) }
    var showSwitcher by remember { mutableStateOf(false) }
    var deleteTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var advancedTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var soundRequest by remember { mutableStateOf<DefaultSoundRequest?>(null) }
    val shareChooserTitle = stringResource(R.string.playlist_advanced_menu_share)

    val targetFraction = paperQueueTargetFraction(searchExpanded)
    val heightFraction by animateFloatAsState(
        targetValue = targetFraction.coerceAtMost(0.96f),
        animationSpec = tween(320),
        label = "paper_queue_height",
    )
    val sheetHeight = (containerHeight * heightFraction).coerceAtLeast(240.dp)

    val tracks = uiState.tracks
    val hits = remember(tracks, searchQuery) { searchPlaylistTracks(tracks, searchQuery) }
    val listState = rememberLazyListState()

    // 展开稳定后定位当前曲目；搜索时按过滤结果定位
    LaunchedEffect(Unit) {
        delay(460)
        val currentIndex = tracks.indexOfFirst { it.id == uiState.currentTrackId }
        if (currentIndex >= 0 && searchQuery.isBlank()) listState.scrollToItem(currentIndex)
    }
    LaunchedEffect(searchQuery) {
        if (searchQuery.isNotBlank()) listState.scrollToItem(0)
    }

    Box(Modifier.fillMaxWidth().height(sheetHeight)) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(PaperBg),
        ) {
            // 顶部细线与标题行
            Box(Modifier.fillMaxWidth().height(2.dp).background(PaperFg))
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f).clickable { showSwitcher = !showSwitcher; showSortMenu = false },
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BasicText(
                            text = stringResource(R.string.music_panel_playlist_title),
                            style = paperTextStyle(15f, PaperFg, fontFamily, FontWeight.SemiBold),
                        )
                        Spacer(Modifier.width(8.dp))
                        BasicText(
                            text = uiState.viewedName ?: stringResource(R.string.playlist_switch_default),
                            style = paperTextStyle(11f, PaperMu, fontFamily),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                BasicText(
                    text = pluralStringResource(R.plurals.music_panel_track_count, tracks.size, tracks.size),
                    style = paperTextStyle(11f, PaperMu, fontFamily),
                )
                Spacer(Modifier.width(6.dp))
                PaperIconAction(icon = AppIcons.Search, tint = if (searchExpanded) PaperFg else PaperMu, desc = "搜索队列") {
                    searchExpanded = !searchExpanded
                    if (!searchExpanded) searchState.edit { replace(0, length, "") }
                    if (searchExpanded) showSortMenu = false
                }
                PaperIconAction(icon = AppIcons.Refresh, tint = if (uiState.isScanning) PaperUnselected else PaperFg, desc = "刷新曲库") {
                    viewModel.onRefresh()
                }
                val sortEnabled = uiState.followsQueue && !uiState.isScanning
                PaperIconAction(icon = PaperSortIcon, tint = if (sortEnabled) PaperFg else PaperUnselected, desc = "排序队列") {
                    if (sortEnabled) {
                        showSortMenu = !showSortMenu
                        if (showSortMenu) searchExpanded = false
                    }
                }
                PaperIconAction(icon = AppIcons.Close, tint = PaperFg, desc = "关闭播放列表", onClick = onDismiss)
            }
            PaperLine()

            AnimatedVisibility(visible = showSortMenu) {
                Column(Modifier.fillMaxWidth().background(PaperBg).padding(horizontal = 14.dp, vertical = 8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { viewModel.onSortDirectionToggled() }.padding(vertical = 9.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicText(text = "排序方向", style = paperTextStyle(12f, PaperMu, fontFamily))
                        BasicText(
                            text = stringResource(if (uiState.playlistSortDescending) R.string.music_panel_sort_descending else R.string.music_panel_sort_ascending),
                            style = paperTextStyle(12f, PaperFg, fontFamily, FontWeight.SemiBold),
                        )
                    }
                    val fields = PlaylistSortField.entries
                    fields.chunked(2).forEach { rowFields ->
                        Row(Modifier.fillMaxWidth()) {
                            rowFields.forEach { field ->
                                val selected = field == uiState.playlistSortField
                                Row(
                                    modifier = Modifier.weight(1f).clickable { viewModel.onSortFieldSelected(field) }.padding(vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    BasicText(
                                        text = if (selected) "✓ " else "　",
                                        style = paperTextStyle(11f, PaperFg, fontFamily),
                                    )
                                    BasicText(
                                        text = stringResource(sortFieldLabelRes(field)),
                                        style = paperTextStyle(12f, if (selected) PaperFg else PaperMu, fontFamily, if (selected) FontWeight.SemiBold else FontWeight.Normal),
                                    )
                                }
                            }
                            if (rowFields.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(PaperLn))
            }

            AnimatedVisibility(visible = searchExpanded) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().border(1.dp, PaperFg).padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(AppIcons.Search, contentDescription = null, tint = PaperMu, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Box(Modifier.weight(1f)) {
                            if (searchQuery.isEmpty()) {
                                BasicText(text = "搜索标题、歌手或歌词", style = paperTextStyle(12f, PaperMu, fontFamily))
                            }
                            BasicTextField(
                                state = searchState,
                                modifier = Modifier.fillMaxWidth().focusRequester(searchFocusRequester),
                                lineLimits = TextFieldLineLimits.SingleLine,
                                textStyle = paperTextStyle(12f, PaperFg, fontFamily),
                                cursorBrush = SolidColor(PaperFg),
                            )
                        }
                        if (searchQuery.isNotEmpty()) {
                            BasicText(
                                text = "×",
                                style = paperTextStyle(15f, PaperMu, fontFamily),
                                modifier = Modifier.clickable { searchState.edit { replace(0, length, "") } }.padding(horizontal = 6.dp),
                            )
                        }
                    }
                }
            }

            if (showSwitcher) {
                MonariaSourceSwitchContent(
                    uiState = uiState,
                    onSelect = { source ->
                        viewModel.onSourceSwitchSelected(source)
                        showSwitcher = false
                    },
                    fontFamily = fontFamily,
                    modifier = Modifier.weight(1f),
                )
            } else if (uiState.isScanning) {
                Box(Modifier.fillMaxSize().weight(1f), contentAlignment = Alignment.Center) {
                    BasicText(text = "正在刷新…", style = paperTextStyle(13f, PaperMu, fontFamily))
                }
            } else if (tracks.isEmpty() || hits.isEmpty()) {
                Box(Modifier.fillMaxSize().weight(1f), contentAlignment = Alignment.Center) {
                    BasicText(
                        text = if (searchQuery.isNotBlank()) "没有匹配的曲目" else "暂无曲目",
                        style = paperTextStyle(13f, PaperMu, fontFamily),
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
                ) {
                    items(count = hits.size, key = { tracks[hits[it].index].id }) { pos ->
                        val hit = hits[pos]
                        val index = hit.index
                        val track = tracks[index]
                        val isCurrent = track.id == uiState.currentTrackId
                        val inPlayNext = track.id in uiState.queuedIds
                        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .combinedClickable(
                                        onClick = {
                                            viewModel.onTrackClick(index)
                                            if (!uiState.followsQueue) onDismiss()
                                        },
                                        onLongClick = {
                                            if (ensureTrackFileWritable(requestAllFilesAccess)) deleteTrack = track
                                        },
                                    )
                                    .padding(vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(Modifier.width(18.dp), contentAlignment = Alignment.CenterStart) {
                                    if (isCurrent) {
                                        BasicText(text = "▸", style = paperTextStyle(12f, PaperFg, fontFamily, FontWeight.Bold))
                                    }
                                }
                                QueueTrackThumbnail(track = track, size = 34.dp)
                                Spacer(Modifier.width(8.dp))
                                Column(Modifier.weight(1f)) {
                                    BasicText(
                                        text = track.title,
                                        style = paperTextStyle(14f, if (isCurrent) PaperFg else PaperFg.copy(alpha = 0.86f), fontFamily, if (isCurrent) FontWeight.SemiBold else FontWeight.Normal),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    BasicText(
                                        text = hit.lyricSnippet?.let { "“$it”" } ?: track.artist.ifBlank { "未知歌手" },
                                        style = paperTextStyle(10.5f, PaperMu, fontFamily),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                PaperIconAction(
                                    icon = if (inPlayNext) AppIcons.Remove else AppIcons.Add,
                                    tint = if (inPlayNext) PaperFg else PaperMu,
                                    desc = "插队播放",
                                    iconSize = 17.dp,
                                ) { viewModel.onPlayNextClick(track) }
                                PaperIconAction(
                                    icon = AppIcons.Favorite,
                                    tint = if (track.id in uiState.likedIds) PaperFg else PaperUnselected,
                                    desc = "收藏",
                                    iconSize = 17.dp,
                                ) { viewModel.onFavoriteClick(track.id) }
                                PaperIconAction(
                                    icon = AppIcons.MoreVert,
                                    tint = PaperMu,
                                    desc = "更多操作",
                                    iconSize = 17.dp,
                                ) { advancedTrack = track }
                            }
                            Box(Modifier.fillMaxWidth().height(0.5.dp).background(PaperLn.copy(alpha = 0.55f)))
                        }
                    }
                }
            }
        }

        RemoveTrackDialog(
            track = deleteTrack,
            titleRes = R.string.music_panel_delete_title,
            messageRes = R.string.music_panel_delete_message,
            confirmRes = R.string.music_panel_delete_confirm,
            onConfirm = { track ->
                viewModel.onDeleteTrackConfirmed(track)
                deleteTrack = null
            },
            onDismiss = { deleteTrack = null },
        )
        PaperAdvancedMenuDialog(
            visible = advancedTrack != null,
            trackName = advancedTrack?.title.orEmpty(),
            fontFamily = fontFamily,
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
                val target = advancedTrack
                advancedTrack = null
                if (target != null) {
                    onDismiss()
                    onViewSpectrum(target.id)
                }
            },
            onEditMetadata = {
                val target = advancedTrack
                advancedTrack = null
                if (target != null) {
                    onDismiss()
                    onEditMetadata(target.id)
                }
            },
            onDismiss = { advancedTrack = null },
        )
        DefaultSoundInstallerHost(
            request = soundRequest,
            onRequestChange = { soundRequest = it },
        )
    }
}

@Composable
private fun QueueTrackThumbnail(track: MusicTrack, size: androidx.compose.ui.unit.Dp) {
    val px = with(LocalDensity.current) { size.roundToPx() }.coerceAtLeast(64)
    val thumb = rememberSystemThumbnail(track, px)
    Box(
        modifier = Modifier.size(size).border(0.5.dp, PaperLn).clipToBounds(),
        contentAlignment = Alignment.Center,
    ) {
        if (thumb != null) {
            Image(
                bitmap = thumb,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(AppIcons.MusicNote, contentDescription = null, tint = PaperUnselected, modifier = Modifier.size(size * 0.55f))
        }
    }
}

@Composable
private fun PaperIconAction(
    icon: ImageVector,
    tint: Color,
    desc: String,
    iconSize: androidx.compose.ui.unit.Dp = 19.dp,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier.size(34.dp).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = desc, tint = tint, modifier = Modifier.size(iconSize))
    }
}

/** 播放页顶部「正在播放」点击弹出的歌单来源切换面板：切的是播放队列来源。 */
@Composable
internal fun MonariaPlaylistSwitcherPanel(
    onDismiss: () -> Unit,
    fontFamily: FontFamily,
) {
    val viewModel = rememberPaperPlaylistViewModel()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val containerHeight = LocalWindowInfo.current.containerDpSize.height

    Box(Modifier.fillMaxWidth().height(containerHeight * 0.66f), contentAlignment = Alignment.BottomCenter) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(PaperBg),
        ) {
            Box(Modifier.fillMaxWidth().height(2.dp).background(PaperFg))
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    BasicText(text = "正在播放", style = paperTextStyle(15f, PaperFg, fontFamily, FontWeight.SemiBold))
                    BasicText(text = "选择播放来源", style = paperTextStyle(11f, PaperMu, fontFamily))
                }
                PaperIconAction(icon = AppIcons.Close, tint = PaperFg, desc = "关闭") { onDismiss() }
            }
            PaperLine()
            MonariaSourceSwitchContent(
                uiState = uiState,
                onSelect = { source ->
                    viewModel.onSourceSwitchSelected(source)
                    onDismiss()
                },
                fontFamily = fontFamily,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun MonariaSourceSwitchContent(
    uiState: PlaylistSheetUiState,
    onSelect: (PlaylistSource?) -> Unit,
    fontFamily: FontFamily,
    modifier: Modifier = Modifier,
) {
    var groupType by remember { mutableStateOf<SmartPlaylistType?>(null) }
    val type = groupType
    Column(modifier = modifier.fillMaxWidth().background(PaperBg)) {
        if (type != null) {
            Row(
                modifier = Modifier.fillMaxWidth().clickable { groupType = null }.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText(text = "‹ ", style = paperTextStyle(14f, PaperFg, fontFamily, FontWeight.SemiBold))
                BasicText(
                    text = stringResource(if (type == SmartPlaylistType.ALBUM) R.string.playlist_smart_album else R.string.playlist_smart_artist),
                    style = paperTextStyle(12f, PaperFg, fontFamily, FontWeight.SemiBold),
                )
            }
            PaperLine()
            val groups = remember(uiState.library, type) {
                if (type == SmartPlaylistType.ALBUM) albumGroups(uiState.library, "未知专辑")
                else artistGroups(uiState.library, "未知歌手")
            }
            LazyColumn(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = 6.dp)) {
                items(count = groups.size, key = { groups[it].key }) { idx ->
                    val g = groups[idx]
                    SwitchSourceRow(
                        title = g.name,
                        subtitle = pluralStringResource(R.plurals.music_panel_track_count, g.trackIds.size, g.trackIds.size),
                        isCurrent = uiState.viewedKey == g.key,
                        onClick = { onSelect(PlaylistSource(g.key, g.name)) },
                        fontFamily = fontFamily,
                    )
                }
            }
            return@Column
        }

        LazyColumn(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = 6.dp)) {
            item(key = "default") {
                SwitchSourceRow(
                    title = stringResource(R.string.playlist_switch_default),
                    subtitle = pluralStringResource(R.plurals.music_panel_track_count, uiState.library.size, uiState.library.size),
                    isCurrent = uiState.viewedKey == null,
                    onClick = { onSelect(null) },
                    fontFamily = fontFamily,
                )
            }
            item(key = "recent") {
                val label = stringResource(R.string.playlist_smart_recent)
                val count = smartTrackCount(uiState.library, uiState.recentPlayedIds)
                SwitchSourceRow(
                    title = label,
                    subtitle = pluralStringResource(R.plurals.music_panel_track_count, count, count),
                    isCurrent = uiState.viewedKey == "smart:RECENT",
                    onClick = { onSelect(PlaylistSource("smart:RECENT", label)) },
                    fontFamily = fontFamily,
                )
            }
            item(key = "favorite") {
                val label = stringResource(R.string.playlist_smart_favorite)
                val count = smartTrackCount(uiState.library, uiState.likedIds)
                SwitchSourceRow(
                    title = label,
                    subtitle = pluralStringResource(R.plurals.music_panel_track_count, count, count),
                    isCurrent = uiState.viewedKey == "smart:FAVORITE",
                    onClick = { onSelect(PlaylistSource("smart:FAVORITE", label)) },
                    fontFamily = fontFamily,
                )
            }
            item(key = "albums") {
                SwitchSourceRow(
                    title = stringResource(R.string.playlist_smart_album),
                    subtitle = "按专辑浏览 ›",
                    isCurrent = false,
                    onClick = { groupType = SmartPlaylistType.ALBUM },
                    fontFamily = fontFamily,
                )
            }
            item(key = "artists") {
                SwitchSourceRow(
                    title = stringResource(R.string.playlist_smart_artist),
                    subtitle = "按歌手浏览 ›",
                    isCurrent = false,
                    onClick = { groupType = SmartPlaylistType.ARTIST },
                    fontFamily = fontFamily,
                )
            }
            item(key = "my_header") {
                BasicText(
                    text = stringResource(R.string.playlist_section_my),
                    style = paperTextStyle(11f, PaperMu, fontFamily),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
            items(count = uiState.playlists.size, key = { "pl-${uiState.playlists[it].id}" }) { idx ->
                val p = uiState.playlists[idx]
                val key = "custom:${p.id}"
                SwitchSourceRow(
                    title = p.name,
                    subtitle = pluralStringResource(R.plurals.music_panel_track_count, p.trackIds.size, p.trackIds.size),
                    isCurrent = uiState.viewedKey == key,
                    onClick = { onSelect(PlaylistSource(key, p.name)) },
                    fontFamily = fontFamily,
                )
            }
        }
    }
}

@Composable
private fun SwitchSourceRow(
    title: String,
    subtitle: String,
    isCurrent: Boolean,
    onClick: () -> Unit,
    fontFamily: FontFamily,
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            BasicText(
                text = title,
                style = paperTextStyle(14f, if (isCurrent) PaperFg else PaperFg.copy(alpha = 0.88f), fontFamily, if (isCurrent) FontWeight.SemiBold else FontWeight.Normal),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                BasicText(text = subtitle, style = paperTextStyle(10.5f, PaperMu, fontFamily), maxLines = 1)
            }
        }
        if (isCurrent) {
            BasicText(text = "✓", style = paperTextStyle(13f, PaperFg, fontFamily, FontWeight.SemiBold))
        }
    }
}

/** 纸墨统一皮肤的高级菜单：功能与原生 TrackAdvancedMenuDialog 完全一致，外观换为纸底墨框衬线列表。 */
@Composable
private fun PaperAdvancedMenuDialog(
    visible: Boolean,
    trackName: String,
    fontFamily: FontFamily,
    actionsEnabled: Boolean,
    onShare: () -> Unit,
    onSetRingtone: () -> Unit,
    onSetAlarm: () -> Unit,
    onViewSpectrum: () -> Unit,
    onEditMetadata: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, PaperFg)
                .background(PaperBg)
                .padding(horizontal = 20.dp, vertical = 16.dp),
        ) {
            BasicText(
                text = stringResource(R.string.playlist_advanced_menu_title),
                style = paperTextStyle(18f, PaperFg, fontFamily, FontWeight.Bold),
            )
            if (trackName.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                BasicText(
                    text = trackName,
                    style = paperTextStyle(11.5f, PaperMu, fontFamily),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(PaperFg))
            if (!actionsEnabled) {
                Spacer(Modifier.height(8.dp))
                BasicText(
                    text = stringResource(R.string.playlist_advanced_unavailable),
                    style = paperTextStyle(11f, PaperMu, fontFamily),
                )
            }
            PaperMenuOption(AppIcons.Share, stringResource(R.string.playlist_advanced_menu_share), actionsEnabled, fontFamily, onShare)
            PaperMenuDivider()
            PaperMenuOption(AppIcons.Notifications, stringResource(R.string.playlist_advanced_menu_ringtone), actionsEnabled, fontFamily, onSetRingtone)
            PaperMenuDivider()
            PaperMenuOption(AppIcons.Alarm, stringResource(R.string.playlist_advanced_menu_alarm), actionsEnabled, fontFamily, onSetAlarm)
            PaperMenuDivider()
            PaperMenuOption(AppIcons.Equalizer, stringResource(R.string.playlist_advanced_menu_spectrum), actionsEnabled, fontFamily, onViewSpectrum)
            PaperMenuDivider()
            PaperMenuOption(AppIcons.Edit, stringResource(R.string.playlist_advanced_menu_metadata), actionsEnabled, fontFamily, onEditMetadata)
        }
    }
}

@Composable
private fun PaperMenuOption(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    fontFamily: FontFamily,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (enabled) PaperFg else PaperUnselected,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(14.dp))
        BasicText(
            text = label,
            style = paperTextStyle(14f, if (enabled) PaperFg else PaperUnselected, fontFamily, FontWeight.Medium),
        )
    }
}

@Composable
private fun PaperMenuDivider() {
    Box(Modifier.fillMaxWidth().height(0.5.dp).background(PaperLn.copy(alpha = 0.6f)))
}
