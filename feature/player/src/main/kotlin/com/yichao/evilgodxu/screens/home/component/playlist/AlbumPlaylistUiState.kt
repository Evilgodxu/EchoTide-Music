package com.yichao.evilgodxu.screens.home.component.playlist

import androidx.compose.runtime.Immutable
import com.yichao.evilgodxu.data.music.model.MusicTrack

/** 专辑页快照：专辑名、头图曲目（正在播放那首优先）与按存档次序的曲目 */
@Immutable
internal data class AlbumPlaylistUiState(
    val title: String = "",
    val displayTrack: MusicTrack? = null,
    val trackList: TrackListUiState = TrackListUiState(),
    // 长按歌曲弹出的「编辑专辑名」目标
    val editAlbumTrack: MusicTrack? = null,
)