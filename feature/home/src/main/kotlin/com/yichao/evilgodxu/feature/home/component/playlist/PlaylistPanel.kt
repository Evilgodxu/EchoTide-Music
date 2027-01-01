package com.yichao.evilgodxu.feature.home.component.playlist

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.core.data.metadata.MetadataEnricher
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.playlist.AlbumOrderStore
import com.yichao.evilgodxu.core.data.playlist.ArtistOrderStore
import com.yichao.evilgodxu.core.data.playlist.FavoriteOrderStore
import com.yichao.evilgodxu.core.data.playlist.PlaylistStore
import com.yichao.evilgodxu.core.data.proxy.ProxySourceStore
import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.core.model.Playlist
import com.yichao.evilgodxu.core.model.PlaylistGroup
import com.yichao.evilgodxu.core.model.SmartPlaylistType
import com.yichao.evilgodxu.core.ui.AppIcons
import com.yichao.evilgodxu.core.ui.CoverPrefetch
import com.yichao.evilgodxu.core.ui.ExpandDirection
import com.yichao.evilgodxu.core.ui.ExpandPicker
import com.yichao.evilgodxu.core.ui.LIST_EDGE_FADE_BOTTOM_PADDING_DP
import com.yichao.evilgodxu.core.ui.LIST_EDGE_FADE_TOP_DP
import com.yichao.evilgodxu.core.ui.LocalIsTopLayer
import com.yichao.evilgodxu.core.ui.PlaylistArt
import com.yichao.evilgodxu.core.ui.pageDissolveTransform
import com.yichao.evilgodxu.core.ui.swipeBack
import com.yichao.evilgodxu.core.ui.swipeForward
import com.yichao.evilgodxu.core.ui.theme.AppShape
import com.yichao.evilgodxu.core.ui.verticalListEdgeFade
import com.yichao.evilgodxu.feature.home.R
import com.yichao.evilgodxu.feature.home.component.smartTypeLabel

// 歌单面板：逐级下钻
// 页面栈、总览数据与三个歌单管理弹窗都来自 ViewModel；此处只渲染与转发
@Composable
internal fun PlaylistPanel(
    visible: Boolean,
    uiState: PlaylistPanelUiState,
    // 标题栏高度，非歌手页内容下移
    topInset: Dp,
    // 总览页继续左滑进入设置页
    onOpenSettings: () -> Unit,
    onOpenSmart: (SmartPlaylistType) -> Unit,
    onOpenCustom: (Playlist) -> Unit,
    // 分组页点分组进入分组曲目页
    onOpenGroup: (SmartPlaylistType, PlaylistGroup) -> Unit,
    // 歌手页点专辑进入专辑页
    onOpenAlbum: (PlaylistGroup) -> Unit,
    // 返回键、右滑与歌手页右滑共用同一出口
    onBack: () -> Unit,
    onCreateClick: () -> Unit,
    onRenameClick: (Playlist) -> Unit,
    onDeleteClick: (Playlist) -> Unit,
    onCreateConfirm: (String) -> Unit,
    onCreateDismiss: () -> Unit,
    onRenameConfirm: (String) -> Unit,
    onRenameDismiss: () -> Unit,
    onDeleteConfirm: () -> Unit,
    onDeleteDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    playbackState: MusicPlaybackState,
    playlistStore: PlaylistStore,
    artistOrderStore: ArtistOrderStore,
    albumOrderStore: AlbumOrderStore,
    favoriteOrderStore: FavoriteOrderStore,
    proxySourceStore: ProxySourceStore,
    metadataEnricher: MetadataEnricher,
) {
    PlaylistStackedPanel(
        visible = visible,
        uiState = uiState,
        topInset = topInset,
        onOpenSettings = onOpenSettings,
        onOpenSmart = onOpenSmart,
        onOpenCustom = onOpenCustom,
        onOpenGroup = onOpenGroup,
        onOpenAlbum = onOpenAlbum,
        onBack = onBack,
        onCreateClick = onCreateClick,
        onRenameClick = onRenameClick,
        onDeleteClick = onDeleteClick,
        modifier = modifier,
        playbackState = playbackState,
        playlistStore = playlistStore,
        artistOrderStore = artistOrderStore,
        albumOrderStore = albumOrderStore,
        favoriteOrderStore = favoriteOrderStore,
        proxySourceStore = proxySourceStore,
        metadataEnricher = metadataEnricher,
    )
    CreatePlaylistDialog(
        visible = uiState.createVisible,
        // 创建后直接进入，便于添加歌曲
        onConfirm = onCreateConfirm,
        onDismiss = onCreateDismiss,
    )
    RenamePlaylistDialog(
        playlist = uiState.renameTarget,
        onConfirm = onRenameConfirm,
        onDismiss = onRenameDismiss,
    )
    DeletePlaylistDialog(
        playlist = uiState.deleteTarget,
        onConfirm = onDeleteConfirm,
        onDismiss = onDeleteDismiss,
    )
}

// 窄屏歌单面板：标题栏 + 页面栈逐级下钻。
// 歌手与专辑页自带整屏骨架，标题栏让位。
@Composable
private fun PlaylistStackedPanel(
    visible: Boolean,
    uiState: PlaylistPanelUiState,
    topInset: Dp,
    onOpenSettings: () -> Unit,
    onOpenSmart: (SmartPlaylistType) -> Unit,
    onOpenCustom: (Playlist) -> Unit,
    onOpenGroup: (SmartPlaylistType, PlaylistGroup) -> Unit,
    onOpenAlbum: (PlaylistGroup) -> Unit,
    onBack: () -> Unit,
    onCreateClick: () -> Unit,
    onRenameClick: (Playlist) -> Unit,
    onDeleteClick: (Playlist) -> Unit,
    modifier: Modifier = Modifier,
    playbackState: MusicPlaybackState,
    playlistStore: PlaylistStore,
    artistOrderStore: ArtistOrderStore,
    albumOrderStore: AlbumOrderStore,
    favoriteOrderStore: FavoriteOrderStore,
    proxySourceStore: ProxySourceStore,
    metadataEnricher: MetadataEnricher,
) {
    val pages = uiState.pages
    // 返回键逐级回退；被压住时让出
    BackHandler(enabled = LocalIsTopLayer.current && visible && pages.size > 1, onBack = onBack)
    // 右滑回退与返回键同出口，有上级才生效
    val backSwipe = Modifier.swipeBack(enabled = { visible && pages.size > 1 }, onBack = onBack)
    // 只在总览层生效，下钻层的左滑归内容
    val forwardSwipe = Modifier.swipeForward(
        enabled = { visible && pages.size == 1 },
        onForward = onOpenSettings,
    )

    // 下钻与回退一律原地叠化，与切歌同一套过渡
    AnimatedContent(
        targetState = pages,
        transitionSpec = {
            // 复位栈发生在面板滑出之后，看不见，不必再播一层
            if (uiState.stackResetting) {
                EnterTransition.None togetherWith ExitTransition.None
            } else {
                pageDissolveTransform()
            }
        },
        modifier = modifier.fillMaxSize(),
        label = "playlist_page",
    ) { stack ->
        val page = stack.last()
        // 歌手/专辑页：非空即在场，标题栏让位、不套内边距
        val immersiveGroup = page.immersiveGroupPage
        if (immersiveGroup != null) {
            // 自带整屏骨架，头图铺到标题栏后方，不套顶部内边距
            if (immersiveGroup.type == SmartPlaylistType.ARTIST) {
                ArtistPlaylistPageHost(
                    group = immersiveGroup.group,
                    onOpenAlbum = onOpenAlbum,
                    // 「歌曲」标签右滑与返回键同出口
                    onSwipeBack = onBack,
                    playbackState = playbackState,
                    artistOrderStore = artistOrderStore,
                    metadataEnricher = metadataEnricher,
                )
            } else {
                AlbumPlaylistPageHost(
                    group = immersiveGroup.group,
                    // 歌曲标签已无分页去向，右滑回退
                    onSwipeBack = onBack,
                    playbackState = playbackState,
                    albumOrderStore = albumOrderStore,
                    proxySourceStore = proxySourceStore,
                    metadataEnricher = metadataEnricher,
                )
            }
        } else {
            // 透明全屏，透出首页沉浸背景
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = topInset)
                    .then(backSwipe)
                    .then(forwardSwipe),
            ) {
                // 总览没有页面标题，不渲染空标题行占位
                if (page !is PlaylistPanelPage.Overview) {
                    PanelHeader(title = page.title())
                }
                when (page) {
                    is PlaylistPanelPage.Overview -> PlaylistOverview(
                        uiState = uiState,
                        onOpenSmart = onOpenSmart,
                        onOpenCustom = onOpenCustom,
                        onCreatePlaylist = onCreateClick,
                        onRename = onRenameClick,
                        onDelete = onDeleteClick,
                    )
                    is PlaylistPanelPage.Groups -> PlaylistGroupsPageHost(
                        type = page.type,
                        onOpenGroup = { group -> onOpenGroup(page.type, group) },
                        playbackState = playbackState,
                        artistOrderStore = artistOrderStore,
                        albumOrderStore = albumOrderStore,
                    )
                    is PlaylistPanelPage.SmartTracks -> PlaylistSmartTracksPageHost(
                        type = page.type,
                        playbackState = playbackState,
                        favoriteOrderStore = favoriteOrderStore,
                        metadataEnricher = metadataEnricher,
                    )
                    is PlaylistPanelPage.Tracks -> PlaylistTracksPageHost(
                        playlist = page.playlist,
                        playbackState = playbackState,
                        playlistStore = playlistStore,
                        metadataEnricher = metadataEnricher,
                    )
                    // 分组页已由上方分支接管，此处仅穷举
                    is PlaylistPanelPage.GroupTracks -> Unit
                }
            }
        }
    }
}

@Composable
private fun PlaylistPanelPage.title(): String = when (this) {
    is PlaylistPanelPage.Overview -> ""
    is PlaylistPanelPage.Groups -> smartTypeLabel(type)
    is PlaylistPanelPage.SmartTracks -> smartTypeLabel(type)
    is PlaylistPanelPage.Tracks -> playlist.name
    is PlaylistPanelPage.GroupTracks -> group.name
}

// 面板顶部栏只显示标题，返回交给右滑与返回键
@Composable
private fun PanelHeader(title: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            color = Color.White,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

// 总览页：系统卡片 + 我的歌单 + 新建入口
@Composable
private fun PlaylistOverview(
    uiState: PlaylistPanelUiState,
    onOpenSmart: (SmartPlaylistType) -> Unit,
    onOpenCustom: (Playlist) -> Unit,
    onCreatePlaylist: () -> Unit,
    onRename: (Playlist) -> Unit,
    onDelete: (Playlist) -> Unit,
) {
    val counts = uiState.counts
    val listState = rememberLazyListState()
    // 封面取首曲并预取；下标须扣掉头部项
    CoverPrefetch(listState) { index ->
        uiState.playlists.getOrNull(index - OVERVIEW_HEADER_ITEM_COUNT)?.coverTrack
    }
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
        item {
            SectionLabel(text = stringResource(R.string.playlist_section_smart))
            Spacer(modifier = Modifier.height(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SmartPlaylistCard(
                        type = SmartPlaylistType.RECENT,
                        countText = pluralStringResource(R.plurals.music_panel_track_count, counts.recent, counts.recent),
                        onClick = { onOpenSmart(SmartPlaylistType.RECENT) },
                        modifier = Modifier.weight(1f),
                    )
                    SmartPlaylistCard(
                        type = SmartPlaylistType.FAVORITE,
                        countText = pluralStringResource(R.plurals.music_panel_track_count, counts.favorite, counts.favorite),
                        onClick = { onOpenSmart(SmartPlaylistType.FAVORITE) },
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SmartPlaylistCard(
                        type = SmartPlaylistType.ALBUM,
                        countText = pluralStringResource(R.plurals.playlist_album_count, counts.album, counts.album),
                        onClick = { onOpenSmart(SmartPlaylistType.ALBUM) },
                        modifier = Modifier.weight(1f),
                        coverTrack = uiState.firstAlbumCover,
                    )
                    SmartPlaylistCard(
                        type = SmartPlaylistType.ARTIST,
                        countText = pluralStringResource(R.plurals.playlist_artist_count, counts.artist, counts.artist),
                        onClick = { onOpenSmart(SmartPlaylistType.ARTIST) },
                        modifier = Modifier.weight(1f),
                        coverTrack = uiState.firstArtistCover,
                    )
                }
            }
        }
        item {
            Spacer(modifier = Modifier.height(12.dp))
            SectionLabel(text = stringResource(R.string.playlist_section_my))
            Spacer(modifier = Modifier.height(6.dp))
        }
        item {
            Spacer(modifier = Modifier.height(8.dp))
            CreatePlaylistRow(onClick = onCreatePlaylist)
            Spacer(modifier = Modifier.height(8.dp))
        }
        items(uiState.playlists, key = { it.playlist.id }) { row ->
            PlaylistListRow(
                playlist = row.playlist,
                count = row.count,
                coverTrack = row.coverTrack,
                onClick = { onOpenCustom(row.playlist) },
                onRename = { onRename(row.playlist) },
                onDelete = { onDelete(row.playlist) },
            )
        }
        item {
            Spacer(modifier = Modifier.height(14.dp))
        }
    }
}

// 分节标题
@Composable
internal fun SectionLabel(text: String) {
    Text(
        text = text,
        color = Color.White,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
    )
}

// 系统卡片：白色描边圆角 + 白色图标文字
@Composable
private fun SmartPlaylistCard(
    type: SmartPlaylistType,
    countText: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    coverTrack: MusicTrack? = null,
) {
    Column(
        modifier = modifier
            .clip(AppShape.Container)
            .border(
                width = 1.dp,
                color = Color.White.copy(alpha = 0.45f),
                shape = AppShape.Container,
            )
            .clickable(onClick = onClick)
            .padding(14.dp),
    ) {
        if (coverTrack != null) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(AppShape.Micro)
            ) {
                PlaylistArt(track = coverTrack, modifier = Modifier.fillMaxSize())
            }
        } else {
            Icon(
                imageVector = smartTypeIcon(type),
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = smartTypeLabel(type),
            color = Color.White,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = countText,
            color = Color.White.copy(alpha = 0.6f),
            fontSize = 11.sp,
        )
    }
}

// 自定义歌单行的操作项：重命名 / 删除
internal enum class PlaylistRowAction(val labelRes: Int) {
    Rename(R.string.playlist_rename),
    Delete(R.string.playlist_delete),
}

// 歌单行：封面/图标 + 主次文字
@Composable
internal fun PlaylistListRow(
    playlist: Playlist,
    count: Int,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    coverTrack: MusicTrack? = null,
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
                    imageVector = AppIcons.QueueMusic,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            // 行高须显式给出，否则沿用 24sp 撑出空档
            Text(
                text = playlist.name,
                color = Color.White,
                fontSize = 12.sp,
                lineHeight = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = pluralStringResource(R.plurals.music_panel_track_count, count, count),
                color = Color.White.copy(alpha = 0.6f),
                fontSize = 10.sp,
                lineHeight = 12.sp,
            )
        }
        ExpandPicker(
            options = PlaylistRowAction.entries,
            selected = null,
            expandDirection = ExpandDirection.Down,
            // 面板靠右缘，菜单右对齐避免溢出屏幕
            horizontalAlignment = Alignment.End,
            trigger = {
                Box(
                    modifier = Modifier.size(40.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = AppIcons.MoreVert,
                        contentDescription = stringResource(R.string.playlist_more),
                        tint = Color.White,
                    )
                }
            },
            itemContent = { action, _ ->
                Text(
                    text = stringResource(action.labelRes),
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 13.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                )
            },
            onItemClick = { action ->
                when (action) {
                    PlaylistRowAction.Rename -> onRename()
                    PlaylistRowAction.Delete -> onDelete()
                }
            },
        )
    }
}

// 新建入口：白色描边圆角卡片
@Composable
internal fun CreatePlaylistRow(
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AppShape.Option)
            .border(
                width = 1.dp,
                color = Color.White.copy(alpha = 0.45f),
                shape = AppShape.Option,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Text(
            text = stringResource(R.string.playlist_create),
            color = Color.White,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

// 歌单类型图标
internal fun smartTypeIcon(type: SmartPlaylistType): ImageVector = when (type) {
    SmartPlaylistType.RECENT -> AppIcons.History
    SmartPlaylistType.FAVORITE -> AppIcons.Favorite
    SmartPlaylistType.ALBUM -> AppIcons.Album
    SmartPlaylistType.ARTIST -> AppIcons.Person
}

// 歌单行前头部项数（3 项），新增头部项须同步
private const val OVERVIEW_HEADER_ITEM_COUNT = 3
