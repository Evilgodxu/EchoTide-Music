package com.yichao.evilgodxu.feature.home.component.playlist

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.proxy.ProxySourceStore
import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.core.permission.ensureTrackFileWritable
import com.yichao.evilgodxu.core.ui.DialogCard
import com.yichao.evilgodxu.core.ui.R as UiR
import com.yichao.evilgodxu.core.ui.autoFocusOnShow
import com.yichao.evilgodxu.core.ui.swipeBack
import com.yichao.evilgodxu.core.ui.theme.AppShape
import com.yichao.evilgodxu.feature.home.R
import com.yichao.evilgodxu.feature.home.component.SongImmersiveBackground
import com.yichao.evilgodxu.feature.home.component.permission.rememberAllFilesAccessRequest
import com.yichao.evilgodxu.feature.home.component.playlist.info.AlbumInfoHost
import kotlinx.coroutines.launch

// 两个视角：只换下方内容，头图与标签恒在
private enum class AlbumTab(@StringRes val labelRes: Int) {
    SONGS(R.string.playlist_tab_songs),
    INFO(R.string.playlist_tab_info),
}

/**
 * 专辑页：与歌手页共用骨架，同源背景、头图与标签
 * 以 albumId 认身份；曲序＝曲库套存档，拖拽即写档
 * 标题栏恒隐藏，返回键与「歌曲」右滑退出；数据与动作全部来自 ViewModel
 */
@Composable
internal fun AlbumPlaylistPage(
    uiState: AlbumPlaylistUiState,
    // 歌曲为首标签，右滑转为回退一级
    onSwipeBack: () -> Unit,
    onPlayAll: () -> Unit,
    onTrackClick: (MusicTrack) -> Unit,
    onFavoriteClick: (Long) -> Unit,
    onReorder: (List<MusicTrack>) -> Unit,
    onEditAlbumRequest: (MusicTrack) -> Unit,
    onEditAlbumConfirm: (MusicTrack, String) -> Unit,
    onEditAlbumDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    playbackState: MusicPlaybackState,
    proxySourceStore: ProxySourceStore,
) {
    val scope = rememberCoroutineScope()
    // 标签分页由系统结算拖动与吸附
    val tabPagerState = rememberPagerState { AlbumTab.entries.size }
    // 歌曲标签归位时才接管右滑；信息页右滑归分页
    val backSwipeEnabled = {
        tabPagerState.currentPage == AlbumTab.SONGS.ordinal && !tabPagerState.isScrollInProgress
    }
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            // 分页占横滑，本手势须在 Initial 判定
            .swipeBack(
                enabled = backSwipeEnabled,
                pass = PointerEventPass.Initial,
                onBack = onSwipeBack,
            ),
    ) {
        val headerHeight = immersiveHeaderHeight(maxWidth = maxWidth, maxHeight = maxHeight)
        // 整屏沉浸背景，与头图同源
        SongImmersiveBackground(track = uiState.displayTrack, modifier = Modifier.fillMaxSize())
        Column(modifier = Modifier.fillMaxSize()) {
            ImmersiveGroupHeader(
                track = uiState.displayTrack,
                title = uiState.title,
                subtitle = albumHeaderSubtitle(uiState.trackList.tracks),
                height = headerHeight,
            )
            ImmersiveTabBar(
                labels = AlbumTab.entries.map { stringResource(it.labelRes) },
                selectedIndex = tabPagerState.currentPage,
                onSelect = { tab -> scope.launch { tabPagerState.animateScrollToPage(tab) } },
            )
            HorizontalPager(
                state = tabPagerState,
                modifier = Modifier.fillMaxWidth().weight(1f),
                // 两页常驻，保留滚动位置
                beyondViewportPageCount = AlbumTab.entries.size,
                key = { AlbumTab.entries[it] },
            ) { index ->
                when (AlbumTab.entries[index]) {
                    AlbumTab.SONGS -> AlbumSongsContent(
                        trackList = uiState.trackList,
                        onPlayAll = onPlayAll,
                        onTrackClick = onTrackClick,
                        onFavoriteClick = onFavoriteClick,
                        onReorder = onReorder,
                        onEditAlbumRequest = onEditAlbumRequest,
                    )
                    AlbumTab.INFO -> AlbumInfoHost(
                        track = uiState.displayTrack,
                        // 不可见时不读文件；两页常驻合成树
                        visible = tabPagerState.currentPage == AlbumTab.INFO.ordinal,
                        playbackState = playbackState,
                        proxySourceStore = proxySourceStore,
                    )
                }
            }
        }
    }
    EditAlbumDialog(
        track = uiState.editAlbumTrack,
        onConfirm = onEditAlbumConfirm,
        onDismiss = onEditAlbumDismiss,
    )
}

// 副标题＝首曲歌手 + 曲目数；无署名只留数量
@Composable
private fun albumHeaderSubtitle(tracks: List<MusicTrack>): String {
    val artist = tracks.firstOrNull()?.artist?.takeIf { it.isNotBlank() }
    return if (artist == null) {
        pluralStringResource(R.plurals.music_panel_track_count, tracks.size, tracks.size)
    } else {
        pluralStringResource(R.plurals.playlist_album_header_summary, tracks.size, artist, tracks.size)
    }
}

// 曲目列表：长按改专辑名（权限在界面侧确认），拖拽写档走回调
@Composable
internal fun AlbumSongsContent(
    trackList: TrackListUiState,
    onPlayAll: () -> Unit,
    onTrackClick: (MusicTrack) -> Unit,
    onFavoriteClick: (Long) -> Unit,
    onReorder: (List<MusicTrack>) -> Unit,
    onEditAlbumRequest: (MusicTrack) -> Unit,
) {
    val requestAllFilesAccess = rememberAllFilesAccessRequest()
    TracksContent(
        trackList = trackList,
        trailingAction = {},
        onPlayAll = onPlayAll,
        onTrackClick = onTrackClick,
        onFavoriteClick = onFavoriteClick,
        // 写文件需权限，无权限先申请再弹框
        onTrackLongClick = { track ->
            if (ensureTrackFileWritable(requestAllFilesAccess)) onEditAlbumRequest(track)
        },
        onReorder = onReorder,
    )
}

// 专辑视图长按歌曲：编辑该歌曲的专辑元数据
@Composable
private fun EditAlbumDialog(
    track: MusicTrack?,
    onConfirm: (MusicTrack, String) -> Unit,
    onDismiss: () -> Unit,
) {
    if (track == null) return
    DialogCard(onDismiss = onDismiss) {
        var value by remember(track.id) { mutableStateOf(track.albumName) }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.playlist_edit_album_title),
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .autoFocusOnShow(),
            )
            Spacer(modifier = Modifier.height(16.dp))
            Row(
                modifier = Modifier.widthIn(max = 200.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    modifier = Modifier.weight(1f),
                    shape = AppShape.Control,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
                    onClick = onDismiss,
                ) {
                    Text(
                        text = stringResource(UiR.string.music_panel_rename_cancel),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(vertical = 10.dp),
                    )
                }
                Surface(
                    modifier = Modifier.weight(1f),
                    shape = AppShape.Control,
                    color = MaterialTheme.colorScheme.primary,
                    onClick = {
                        val trimmed = value.trim()
                        if (trimmed.isNotEmpty()) onConfirm(track, trimmed)
                    },
                ) {
                    Text(
                        text = stringResource(UiR.string.music_panel_rename_confirm),
                        color = MaterialTheme.colorScheme.onPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(vertical = 10.dp),
                    )
                }
            }
        }
    }
}
