package com.yichao.evilgodxu.screens.home.component.playlist

import androidx.compose.runtime.Immutable
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.playlist.SmartPlaylistType

/** 系统歌单曲目页快照：解析后的曲目与常听移除确认目标 */
@Immutable
internal data class PlaylistSmartTracksUiState(
    val type: SmartPlaylistType = SmartPlaylistType.RECENT,
    val trackList: TrackListUiState = TrackListUiState(),
    val removeTarget: MusicTrack? = null,
)