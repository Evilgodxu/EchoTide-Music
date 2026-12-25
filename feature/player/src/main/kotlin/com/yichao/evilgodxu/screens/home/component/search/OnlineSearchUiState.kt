package com.yichao.evilgodxu.screens.home.component.search

import androidx.compose.runtime.Immutable
import com.yichao.evilgodxu.data.music.api.MusicQuality
import com.yichao.evilgodxu.data.music.model.MusicSearchSource
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult

/** 在线搜索面板的界面快照，面板按此渲染，不感知播放状态对象 */
@Immutable
internal data class OnlineSearchUiState(
    val query: String = "",
    val source: MusicSearchSource = MusicSearchSource.NETEASE,
    val results: List<NeteaseSongSearchResult> = emptyList(),
    val history: List<String> = emptyList(),
    val isSearching: Boolean = false,
    val showResults: Boolean = false,
    val hasMoreResults: Boolean = true,
    // 音质选择对话框的待播曲目，非空即显示
    val qualityPickTrack: NeteaseSongSearchResult? = null,
    val qualityBusy: Boolean = false,
    val qualityError: String? = null,
    // 本次正在尝试的档位，加载指示挂在该行
    val pendingQuality: MusicQuality? = null,
)