package com.yichao.evilgodxu.screens.home.component.playlist

import androidx.compose.runtime.Immutable
import com.yichao.evilgodxu.data.music.model.MusicTrack

/** 自定义歌单页快照：解析后的曲目、加歌候选与两个弹窗目标 */
@Immutable
internal data class PlaylistTracksUiState(
    val playlistId: Long = 0L,
    val playlistName: String = "",
    val trackList: TrackListUiState = TrackListUiState(),
    // 加歌候选：曲库全集与歌单已有 id，用于勾选去重
    val libraryTracks: List<MusicTrack> = emptyList(),
    val existingTrackIds: Set<Long> = emptySet(),
    val pickerVisible: Boolean = false,
    val removeTarget: MusicTrack? = null,
)