package com.yichao.evilgodxu.screens.home.component.dialog

import androidx.compose.runtime.Immutable
import com.yichao.evilgodxu.data.music.model.MusicSearchSource
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.data.music.panel.LyricsCandidateFeatures

/** 歌词刷新对话框的界面快照：当前曲目、候选、能力标签与本次选择 */
@Immutable
internal data class LyricsRefreshUiState(
    // 当前播放曲目，空则对话框不显示
    val currentTrackId: Long? = null,
    val source: MusicSearchSource = MusicSearchSource.NETEASE,
    val isSearching: Boolean = false,
    val candidates: List<NeteaseSongSearchResult> = emptyList(),
    // 候选歌词能力标签，按「来源:id」索引
    val features: Map<String, LyricsCandidateFeatures> = emptyMap(),
    val error: String? = null,
    // 对话框显隐与本次刷新的目标曲目
    val visible: Boolean = false,
    val targetTrackId: Long? = null,
    // 选中的候选 id，确认应用以此为准
    val selectedCandidateId: Long? = null,
)