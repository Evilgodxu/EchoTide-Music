package com.yichao.evilgodxu.screens.home.component.playlist

import androidx.compose.runtime.Immutable
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.playlist.PlaylistGroup
import com.yichao.evilgodxu.data.playlist.SmartPlaylistType

/** 专辑/歌手分组页快照：分组与逐组封面（无曲目时为 null） */
@Immutable
internal data class PlaylistGroupsUiState(
    val type: SmartPlaylistType = SmartPlaylistType.ALBUM,
    val groups: List<PlaylistGroup> = emptyList(),
    val covers: Map<String, MusicTrack?> = emptyMap(),
)