package com.yichao.evilgodxu.screens.home.component.playlist

import androidx.compose.runtime.Immutable
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.playlist.PlaylistGroup

/** 歌手页快照：歌手名、按存档次序的曲目（头图与列表同源）、专辑分组与查表索引 */
@Immutable
internal data class ArtistPlaylistUiState(
    val title: String = "",
    val headerTrack: MusicTrack? = null,
    val trackList: TrackListUiState = TrackListUiState(),
    // 专辑按曲库顺序分组，封面不随歌曲排序变
    val albums: List<PlaylistGroup> = emptyList(),
    val libraryById: Map<Long, MusicTrack> = emptyMap(),
)