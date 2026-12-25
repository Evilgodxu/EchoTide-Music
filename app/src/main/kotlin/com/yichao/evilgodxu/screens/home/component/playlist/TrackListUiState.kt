package com.yichao.evilgodxu.screens.home.component.playlist

import androidx.compose.runtime.Immutable
import com.yichao.evilgodxu.data.music.model.MusicTrack

/** 曲目列表页共用的渲染快照：本页曲目与逐行高亮所需的播放态 */
@Immutable
internal data class TrackListUiState(
    val tracks: List<MusicTrack> = emptyList(),
    val activeTrackId: Long? = null,
    val isPlaying: Boolean = false,
    val likedIds: Set<Long> = emptySet(),
)