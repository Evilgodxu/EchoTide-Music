package com.yichao.evilgodxu.feature.home.component.playlist

import androidx.compose.runtime.Immutable
import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.core.model.SmartPlaylistType

/** 系统歌单曲目页快照：解析后的曲目与常听移除确认目标 */
@Immutable
internal data class PlaylistSmartTracksUiState(
    val type: SmartPlaylistType = SmartPlaylistType.RECENT,
    val trackList: TrackListUiState = TrackListUiState(),
    val removeTarget: MusicTrack? = null,
)
