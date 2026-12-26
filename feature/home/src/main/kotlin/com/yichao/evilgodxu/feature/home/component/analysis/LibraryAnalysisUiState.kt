package com.yichao.evilgodxu.feature.home.component.analysis

import androidx.compose.runtime.Immutable

/** 曲库分析面板的界面快照：全量格式统计与当前过滤来源 */
@Immutable
internal data class LibraryAnalysisUiState(
    val stats: List<FormatStat> = emptyList(),
    // 当前队列过滤来源的 key，用于标出所属格式
    val currentKey: String? = null,
)
