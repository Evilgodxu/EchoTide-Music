package com.yichao.evilgodxu.feature.home.component.search

import androidx.compose.runtime.Immutable

/** 首页搜索页的生命周期快照：返回键分流与回播放器请求 */
@Immutable
internal data class SearchPageUiState(
    // 搜索页是否有内容：有关键词、有结果或结果可见
    val hasSearchContent: Boolean = false,
    // 起播成功后请求回到播放器，消费一次即复位
    val returnToPlayerRequested: Boolean = false,
)
