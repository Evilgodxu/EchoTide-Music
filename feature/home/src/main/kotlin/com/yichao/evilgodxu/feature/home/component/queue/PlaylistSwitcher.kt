package com.yichao.evilgodxu.feature.home.component.queue

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.core.common.R as CommonR
import com.yichao.evilgodxu.core.data.playlist.PlaylistSource
import com.yichao.evilgodxu.core.data.playlist.albumGroups
import com.yichao.evilgodxu.core.data.playlist.artistGroups
import com.yichao.evilgodxu.core.data.playlist.playlistCoverTrack
import com.yichao.evilgodxu.core.data.playlist.smartTrackCount
import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.core.model.Playlist
import com.yichao.evilgodxu.core.model.PlaylistGroup
import com.yichao.evilgodxu.core.model.SmartPlaylistType
import com.yichao.evilgodxu.core.ui.AppDialog
import com.yichao.evilgodxu.core.ui.AppIcons
import com.yichao.evilgodxu.core.ui.DIALOG_LIST_HEIGHT_FRACTION
import com.yichao.evilgodxu.core.ui.LIST_EDGE_FADE_BOTTOM_PADDING_DP
import com.yichao.evilgodxu.core.ui.LIST_EDGE_FADE_DIALOG_TOP_DP
import com.yichao.evilgodxu.core.ui.PlaylistArt
import com.yichao.evilgodxu.core.ui.immersiveRaisedColor
import com.yichao.evilgodxu.core.ui.verticalListEdgeFade
import com.yichao.evilgodxu.feature.home.R
import com.yichao.evilgodxu.feature.home.component.smartTypeLabel

// 歌单切换弹层：默认/系统/自定义，专辑与艺术家可分组；数据取自面板快照
@Composable
internal fun PlaylistSwitcher(
    visible: Boolean,
    uiState: PlaylistSheetUiState,
    currentKey: String?,
    onSwitch: (PlaylistSource?) -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    var showGroups by remember { mutableStateOf<SmartPlaylistType?>(null) }

    val type = showGroups
    AppDialog(
        onDismiss = onDismiss,
        title = if (type == null) stringResource(R.string.playlist_switch_title)
        else smartTypeLabel(type),
        onBack = if (type != null) ({ showGroups = null }) else null,
        // 列表自带滚动，不能与外壳嵌套
        scrollable = false,
        contentHeightFraction = DIALOG_LIST_HEIGHT_FRACTION,
    ) {
        if (type == null) {
            PlaylistSwitchList(
                playlists = uiState.playlists,
                library = uiState.library,
                likedIds = uiState.likedIds,
                recentPlayedIds = uiState.recentPlayedIds,
                currentKey = currentKey,
                onSwitch = { source ->
                    onSwitch(source)
                    onDismiss()
                },
                onOpenGroups = { showGroups = it },
            )
        } else {
            PlaylistSwitchGroups(
                type = type,
                library = uiState.library,
                albumOrders = uiState.albumOrders,
                artistOrders = uiState.artistOrders,
                currentKey = currentKey,
                onSwitch = { source ->
                    onSwitch(source)
                    onDismiss()
                },
            )
        }
    }
}

// 一级列表：默认、常听/收藏、分组入口、我的歌单
@Composable
private fun PlaylistSwitchList(
    playlists: List<Playlist>,
    library: List<MusicTrack>,
    likedIds: Set<Long>,
    recentPlayedIds: List<Long>,
    currentKey: String?,
    onSwitch: (PlaylistSource?) -> Unit,
    onOpenGroups: (SmartPlaylistType) -> Unit,
) {
    // 按 id 查表取封面，避免逐行扫全库
    val libraryById = remember(library) { library.associateBy { it.id } }
    val recentLabel = stringResource(R.string.playlist_smart_recent)
    val favoriteLabel = stringResource(R.string.playlist_smart_favorite)
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .verticalListEdgeFade(top = LIST_EDGE_FADE_DIALOG_TOP_DP),
        contentPadding = PaddingValues(
            top = LIST_EDGE_FADE_DIALOG_TOP_DP,
            bottom = LIST_EDGE_FADE_BOTTOM_PADDING_DP,
        ),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item {
            SwitchRow(
                icon = AppIcons.QueueMusic,
                title = stringResource(R.string.playlist_switch_default),
                subtitle = pluralStringResource(R.plurals.music_panel_track_count, library.size, library.size),
                isCurrent = currentKey == null,
                onClick = { onSwitch(null) },
            )
        }
        item {
            SwitchRow(
                icon = AppIcons.History,
                title = recentLabel,
                subtitle = pluralStringResource(
                    R.plurals.music_panel_track_count,
                    smartTrackCount(library, recentPlayedIds),
                    smartTrackCount(library, recentPlayedIds),
                ),
                isCurrent = currentKey == "smart:RECENT",
                onClick = {
                    onSwitch(PlaylistSource("smart:RECENT", recentLabel))
                },
            )
        }
        item {
            SwitchRow(
                icon = AppIcons.Favorite,
                title = favoriteLabel,
                subtitle = pluralStringResource(
                    R.plurals.music_panel_track_count,
                    smartTrackCount(library, likedIds),
                    smartTrackCount(library, likedIds),
                ),
                isCurrent = currentKey == "smart:FAVORITE",
                onClick = {
                    onSwitch(PlaylistSource("smart:FAVORITE", favoriteLabel))
                },
            )
        }
        item {
            SwitchRow(
                icon = AppIcons.Album,
                title = stringResource(R.string.playlist_smart_album),
                subtitle = "",
                isCurrent = false,
                showChevron = true,
                onClick = { onOpenGroups(SmartPlaylistType.ALBUM) },
            )
        }
        item {
            SwitchRow(
                icon = AppIcons.Person,
                title = stringResource(R.string.playlist_smart_artist),
                subtitle = "",
                isCurrent = false,
                showChevron = true,
                onClick = { onOpenGroups(SmartPlaylistType.ARTIST) },
            )
        }
        item {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = stringResource(R.string.playlist_section_my),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(start = 12.dp),
            )
            Spacer(modifier = Modifier.height(6.dp))
        }
        items(playlists, key = { it.id }) { playlist ->
            SwitchRow(
                icon = AppIcons.QueueMusic,
                title = playlist.name,
                subtitle = pluralStringResource(R.plurals.music_panel_track_count, playlist.trackIds.size, playlist.trackIds.size),
                isCurrent = currentKey == "custom:${playlist.id}",
                coverTrack = playlist.trackIds.firstNotNullOfOrNull { libraryById[it] },
                onClick = {
                    onSwitch(PlaylistSource("custom:${playlist.id}", playlist.name))
                },
            )
        }
    }
}

@Composable
private fun PlaylistSwitchGroups(
    type: SmartPlaylistType,
    library: List<MusicTrack>,
    albumOrders: Map<String, List<Long>>,
    artistOrders: Map<String, List<Long>>,
    currentKey: String?,
    onSwitch: (PlaylistSource?) -> Unit,
) {
    val unknownAlbum = stringResource(R.string.playlist_unknown_album)
    val unknownArtist = stringResource(CommonR.string.music_scanner_unknown_artist)
    // 分组扫描排序较重，缓存到曲库变化
    val groups: List<PlaylistGroup> = remember(library, type, unknownAlbum, unknownArtist) {
        if (type == SmartPlaylistType.ALBUM) {
            albumGroups(library, unknownAlbum)
        } else {
            artistGroups(library, unknownArtist)
        }
    }
    val libraryById = remember(library) { library.associateBy { it.id } }
    val savedOrders = if (type == SmartPlaylistType.ALBUM) albumOrders else artistOrders
    val icon: ImageVector = if (type == SmartPlaylistType.ALBUM) AppIcons.Album else AppIcons.Person
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .verticalListEdgeFade(top = LIST_EDGE_FADE_DIALOG_TOP_DP),
        contentPadding = PaddingValues(
            top = LIST_EDGE_FADE_DIALOG_TOP_DP,
            bottom = LIST_EDGE_FADE_BOTTOM_PADDING_DP,
        ),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        items(groups, key = { it.key }) { group ->
            // 按组存档曲序取首曲，别用 group.name 反查
            val orderKey = if (type == SmartPlaylistType.ALBUM) group.key else group.name
            val coverTrack = remember(group.key, group.trackIds, libraryById, savedOrders) {
                playlistCoverTrack(
                    tracksById = libraryById,
                    trackIds = group.trackIds,
                    savedTrackIds = savedOrders[orderKey].orEmpty(),
                )
            }
            SwitchRow(
                icon = icon,
                title = group.name,
                subtitle = pluralStringResource(R.plurals.music_panel_track_count, group.trackIds.size, group.trackIds.size),
                isCurrent = currentKey == group.key,
                coverTrack = coverTrack,
                onClick = { onSwitch(PlaylistSource(group.key, group.name)) },
            )
        }
    }
}

// 切换行：图标、名称、数量、箭头，当前项加粗
@Composable
private fun SwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    isCurrent: Boolean,
    onClick: () -> Unit,
    showChevron: Boolean = false,
    coverTrack: MusicTrack? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (isCurrent) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
                else Color.Transparent,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(immersiveRaisedColor()),
            contentAlignment = Alignment.Center,
        ) {
            if (coverTrack != null) {
                PlaylistArt(track = coverTrack, modifier = Modifier.fillMaxSize())
            } else {
                Icon(
                    imageVector = icon,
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
                text = title,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 12.sp,
                lineHeight = 15.sp,
                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                )
            }
        }
        // 选中只用高亮加粗，不用勾选图标
        if (showChevron) {
            Icon(
                imageVector = AppIcons.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
