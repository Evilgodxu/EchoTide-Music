package com.yichao.evilgodxu.screens.home.component.queue

import androidx.compose.runtime.Immutable
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.playback.queue.PlaylistSortField
import com.yichao.evilgodxu.data.playlist.Playlist
import com.yichao.evilgodxu.data.playlist.PlaylistSource

/** 播放列表面板的界面快照：展示曲目、队列过滤与歌单切换弹层所需数据 */
@Immutable
internal data class PlaylistSheetUiState(
    // true 显示播放队列，false 显示浏览的歌单来源
    val followsQueue: Boolean = true,
    val viewedSource: PlaylistSource? = null,
    // 副标题显示的当前来源标识与名称
    val viewedKey: String? = null,
    val viewedName: String? = null,
    // 展示曲目：跟随队列取队列，浏览态按来源解析，不动播放器
    val tracks: List<MusicTrack> = emptyList(),
    // 全量库，归属弹窗与歌单切换用
    val library: List<MusicTrack> = emptyList(),
    val isScanning: Boolean = false,
    val currentTrackId: Long? = null,
    val playlistSortField: PlaylistSortField = PlaylistSortField.DEFAULT,
    val playlistSortDescending: Boolean = false,
    // 插队队列中的曲目 id，行内「下一首」高亮用
    val queuedIds: Set<Long> = emptySet(),
    // 浏览的歌单是否仍有效；读盘与扫描期间由判定方跳过
    val viewSourceValid: Boolean = true,
    // 歌单切换弹层：自定义歌单、常听/收藏与分组曲序
    val playlists: List<Playlist> = emptyList(),
    val playlistStoreLoaded: Boolean = false,
    val likedIds: Set<Long> = emptySet(),
    val recentPlayedIds: List<Long> = emptyList(),
    val albumOrders: Map<String, List<Long>> = emptyMap(),
    val artistOrders: Map<String, List<Long>> = emptyMap(),
)