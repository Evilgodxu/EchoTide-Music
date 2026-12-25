package com.yichao.evilgodxu.screens.home.component.playlist

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import com.yichao.evilgodxu.theme.AppShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.data.music.metadata.MetadataEnricher
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.playlist.PlaylistGroup
import com.yichao.evilgodxu.data.playlist.PlaylistSource
import com.yichao.evilgodxu.data.playlist.SmartPlaylistType
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.data.music.playback.queue.switchToPlaylistQueue
import com.yichao.evilgodxu.R
import com.yichao.evilgodxu.ui.component.CoverPrefetch
import com.yichao.evilgodxu.ui.component.LIST_EDGE_FADE_BOTTOM_PADDING_DP
import com.yichao.evilgodxu.ui.component.LIST_EDGE_FADE_TOP_DP
import com.yichao.evilgodxu.ui.component.verticalListEdgeFade
import com.yichao.evilgodxu.ui.icons.AppIcons
import com.yichao.evilgodxu.ui.component.PlaylistArt
import com.yichao.evilgodxu.ui.component.RemoveTrackDialog
import com.yichao.evilgodxu.ui.component.SEARCH_BAR_BORDER_ALPHA
import com.yichao.evilgodxu.ui.component.SEARCH_BAR_FILL_ALPHA
import com.yichao.evilgodxu.ui.component.SearchInputBar

// 专辑/歌手分组页：分组与封面由 ViewModel 提供，关键词只过滤展示
@Composable
internal fun PlaylistGroupsPage(
    uiState: PlaylistGroupsUiState,
    onOpenGroup: (PlaylistGroup) -> Unit,
) {
    val groups = uiState.groups
    val type = uiState.type
    val icon: ImageVector = if (type == SmartPlaylistType.ALBUM) AppIcons.Album else AppIcons.Person
    // 列表内搜索关键词：仅过滤展示，不改变曲库
    var searchQuery by remember { mutableStateOf("") }
    // 按名称过滤，命中歌手/专辑即保留
    val visibleGroups = remember(groups, searchQuery) {
        if (searchQuery.isBlank()) {
            groups
        } else {
            groups.filter { it.name.contains(searchQuery, ignoreCase = true) }
        }
    }
    if (groups.isEmpty()) {
        EmptyHint(text = stringResource(R.string.playlist_empty))
    } else {
        val keyboardController = LocalSoftwareKeyboardController.current
        val listState = rememberLazyListState()
        // 封面预取，进入视口不闪占位符
        CoverPrefetch(listState) { index ->
            visibleGroups.getOrNull(index)?.let { uiState.covers[it.key] }
        }
        // 底部 inset 取 ime ∪ 导航栏，键盘只压缩列表
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
        ) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (searchQuery.isNotBlank() && visibleGroups.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = stringResource(
                                if (type == SmartPlaylistType.ALBUM) R.string.playlist_search_no_album_results
                                else R.string.playlist_search_no_artist_results
                            ),
                            color = Color.White.copy(alpha = 0.6f),
                            fontSize = 12.sp,
                        )
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 12.dp)
                            .verticalListEdgeFade(),
                        contentPadding = PaddingValues(
                            top = LIST_EDGE_FADE_TOP_DP,
                            bottom = LIST_EDGE_FADE_BOTTOM_PADDING_DP,
                        ),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        items(visibleGroups, key = { it.key }) { group ->
                            PlaylistGroupRow(
                                group = group,
                                // 与自定义歌单同口径，取当前首曲封面
                                coverTrack = uiState.covers[group.key],
                                fallbackIcon = icon,
                                onClick = {
                                    keyboardController?.hide()
                                    onOpenGroup(group)
                                },
                            )
                        }
                    }
                }
            }
            // 搜索框常驻列表下方，不遮挡末项；深色背景下统一白色系
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
            ) {
                SearchInputBar(
                    placeholder = stringResource(
                        if (type == SmartPlaylistType.ALBUM) R.string.playlist_search_album_placeholder
                        else R.string.playlist_search_artist_placeholder
                    ),
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    onFocusChanged = {},
                    fillColor = Color.White.copy(alpha = SEARCH_BAR_FILL_ALPHA),
                    borderColor = Color.White.copy(alpha = SEARCH_BAR_BORDER_ALPHA),
                    textColor = Color.White,
                    hintColor = Color.White.copy(alpha = 0.6f),
                )
            }
        }
    }
}

// 分组行：封面 + 名称 + 数量 + 箭头；无曲目回落图标
@Composable
internal fun PlaylistGroupRow(
    group: PlaylistGroup,
    coverTrack: MusicTrack?,
    fallbackIcon: ImageVector,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AppShape.Option)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(AppShape.Micro)
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            if (coverTrack != null) {
                PlaylistArt(track = coverTrack, modifier = Modifier.fillMaxSize())
            } else {
                Icon(
                    imageVector = fallbackIcon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = group.name,
                color = Color.White,
                fontSize = 12.sp,
                lineHeight = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = pluralStringResource(R.plurals.music_panel_track_count, group.trackIds.size, group.trackIds.size),
                color = Color.White.copy(alpha = 0.6f),
                fontSize = 10.sp,
                lineHeight = 12.sp,
            )
        }
        Icon(
            imageVector = AppIcons.KeyboardArrowRight,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(20.dp),
        )
    }
}

// 自定义歌单页：曲目列表 + 加歌与移除弹窗，状态与动作全部来自 ViewModel
@Composable
internal fun PlaylistTracksPage(
    uiState: PlaylistTracksUiState,
    onAddSongsClick: () -> Unit,
    onPickerConfirm: (List<Long>) -> Unit,
    onPickerDismiss: () -> Unit,
    onTrackLongClick: (MusicTrack) -> Unit,
    onRemoveConfirm: (MusicTrack) -> Unit,
    onRemoveDismiss: () -> Unit,
    onPlayAll: () -> Unit,
    onTrackClick: (MusicTrack) -> Unit,
    onFavoriteClick: (Long) -> Unit,
    onReorder: (List<MusicTrack>) -> Unit,
) {
    TracksContent(
        trackList = uiState.trackList,
        trailingAction = {
            // 用紧凑点击区，避免 IconButton 撑高操作栏
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(AppShape.Option)
                    .clickable(onClick = onAddSongsClick),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = AppIcons.PostAdd,
                    contentDescription = stringResource(R.string.playlist_add_songs),
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
            }
        },
        onPlayAll = onPlayAll,
        onTrackClick = onTrackClick,
        onFavoriteClick = onFavoriteClick,
        onTrackLongClick = onTrackLongClick,
        onReorder = onReorder,
    )
    AddSongsPicker(
        visible = uiState.pickerVisible,
        playlistName = uiState.playlistName,
        candidateTracks = uiState.libraryTracks,
        existingIds = uiState.existingTrackIds,
        onConfirm = onPickerConfirm,
        onDismiss = onPickerDismiss,
    )
    RemoveTrackDialog(
        track = uiState.removeTarget,
        onConfirm = onRemoveConfirm,
        onDismiss = onRemoveDismiss,
    )
}

// 系统歌单曲目页：收藏可重排，常听长按移除
@Composable
internal fun PlaylistSmartTracksPage(
    uiState: PlaylistSmartTracksUiState,
    onTrackLongClick: (MusicTrack) -> Unit,
    onRemoveConfirm: (MusicTrack) -> Unit,
    onRemoveDismiss: () -> Unit,
    onPlayAll: () -> Unit,
    onTrackClick: (MusicTrack) -> Unit,
    onFavoriteClick: (Long) -> Unit,
    onReorder: (List<MusicTrack>) -> Unit,
) {
    // 收藏可拖拽并落盘；常听跟随时间线，不可拖拽
    val reorderEnabled = uiState.type == SmartPlaylistType.FAVORITE
    TracksContent(
        trackList = uiState.trackList,
        trailingAction = {},
        onPlayAll = onPlayAll,
        onTrackClick = onTrackClick,
        onFavoriteClick = onFavoriteClick,
        onTrackLongClick = onTrackLongClick,
        reorderEnabled = reorderEnabled,
        onReorder = if (reorderEnabled) onReorder else null,
    )
    RemoveTrackDialog(
        track = uiState.removeTarget,
        onConfirm = onRemoveConfirm,
        onDismiss = onRemoveDismiss,
    )
}

// 曲目页主体：播放全部 + 操作栏 + 可拖拽列表。
// 不可重排时不挂手柄，否则下次解析回滚
@Composable
internal fun TracksContent(
    trackList: TrackListUiState,
    trailingAction: @Composable () -> Unit,
    onPlayAll: () -> Unit,
    onTrackClick: (MusicTrack) -> Unit,
    onFavoriteClick: (Long) -> Unit,
    onTrackLongClick: (MusicTrack) -> Unit,
    reorderEnabled: Boolean = true,
    onReorder: ((List<MusicTrack>) -> Unit)? = null,
) {
    val listState = rememberLazyListState()
    // 本地可排序列表，数据源变化时重置
    var orderedTracks by remember(trackList.tracks) { mutableStateOf(trackList.tracks) }
    // 封面预取，进入视口不闪占位符
    CoverPrefetch(listState) { index -> orderedTracks.getOrNull(index) }
    // 拖拽项跟手，其余 animateItem 让位
    val reorderableState = rememberReorderableLazyListState(listState) { from, to ->
        val list = orderedTracks.toMutableList()
        val moved = list.removeAt(from)
        list.add(to, moved)
        orderedTracks = list
        onReorder?.invoke(list)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = onPlayAll,
                enabled = orderedTracks.isNotEmpty(),
            ) {
                Icon(
                    imageVector = AppIcons.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.playlist_play_all),
                    color = Color.White,
                    fontWeight = FontWeight.Medium,
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            trailingAction()
            Text(
                text = pluralStringResource(R.plurals.music_panel_track_count, orderedTracks.size, orderedTracks.size),
                color = Color.White.copy(alpha = 0.6f),
                fontSize = 10.sp,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
        if (orderedTracks.isEmpty()) {
            EmptyHint(text = stringResource(R.string.playlist_empty))
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .verticalListEdgeFade(),
                contentPadding = PaddingValues(
                    top = LIST_EDGE_FADE_TOP_DP,
                    bottom = LIST_EDGE_FADE_BOTTOM_PADDING_DP,
                ),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                itemsIndexed(orderedTracks, key = { _, track -> track.audioUri }) { _, track ->
                    val isActive = track.id == trackList.activeTrackId
                    ReorderableItem(reorderableState, key = track.audioUri) { isDragging ->
                        PlaylistTrackRow(
                            track = track,
                            isActive = isActive,
                            isPlaying = isActive && trackList.isPlaying,
                            isLiked = track.id in trackList.likedIds,
                            isDragging = isDragging,
                            onClick = { onTrackClick(track) },
                            onLongClick = { onTrackLongClick(track) },
                            onFavoriteClick = { onFavoriteClick(track.id) },
                            dragHandleModifier = if (reorderEnabled) {
                                Modifier.longPressDraggableHandle(reorderableState, track.audioUri)
                            } else {
                                null
                            },
                        )
                    }
                }
            }
        }
    }
}

// 空态提示：居中一行浅色文字
@Composable
internal fun EmptyHint(text: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text = text,
            color = Color.White.copy(alpha = 0.6f),
            fontSize = 12.sp,
        )
    }
}

// 设队列过滤并切入指定曲目；供尚未收进 ViewModel 的歌手/专辑页复用
internal fun playQueue(
    context: android.content.Context,
    state: MusicPlaybackState,
    metadataEnricher: MetadataEnricher,
    tracks: List<MusicTrack>,
    startIndex: Int,
    source: PlaylistSource?,
) {
    if (tracks.isEmpty()) return
    val startTrackId = tracks[startIndex.coerceIn(0, tracks.lastIndex)].id
    switchToPlaylistQueue(
        context = context,
        state = state,
        tracks = tracks,
        source = source,
        metadataEnricher = metadataEnricher,
        startTrackId = startTrackId,
        autoPlay = true,
    )
}