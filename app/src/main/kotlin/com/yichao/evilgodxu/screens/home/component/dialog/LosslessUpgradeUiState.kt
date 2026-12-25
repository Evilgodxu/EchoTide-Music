package com.yichao.evilgodxu.screens.home.component.dialog

import androidx.compose.runtime.Immutable
import com.yichao.evilgodxu.data.music.model.MusicSearchSource
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult

/** 无损升级对话框的界面快照：当前曲目、候选、进度与选中项 */
@Immutable
internal data class LosslessUpgradeUiState(
    // 当前播放曲目，空表示无可升级对象
    val trackId: Long? = null,
    val source: MusicSearchSource = MusicSearchSource.NETEASE,
    val isSearching: Boolean = false,
    val busy: Boolean = false,
    val candidates: List<NeteaseSongSearchResult> = emptyList(),
    val error: String? = null,
    // 选中的候选 id，升级确认以此为准
    val selectedCandidateId: Long? = null,
    // 一次性关闭请求，界面消费后经 onDismissHandled 复位
    val dismissRequested: Boolean = false,
)