package com.yichao.evilgodxu.screens.home.component.queue

import androidx.compose.runtime.Immutable
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.playlist.Playlist

// 归属行：歌单本体、是否已含当前曲目、曲目数与首曲封面
@Immutable
internal data class TrackPlaylistMembership(
    val playlist: Playlist,
    val isMember: Boolean,
    val count: Int,
    val coverTrack: MusicTrack?,
)

/** 歌单归属弹窗快照：当前曲目所在的自定义歌单列表 */
@Immutable
internal data class TrackPlaylistDialogUiState(
    val playlists: List<TrackPlaylistMembership> = emptyList(),
)