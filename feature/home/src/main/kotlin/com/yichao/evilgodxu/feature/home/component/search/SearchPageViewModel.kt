package com.yichao.evilgodxu.feature.home.component.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/** 首页搜索页的数据出口：生产实现桥接播放状态，测试可替换为 fake */
internal interface SearchPageSource {
    fun snapshot(): SearchPageUiState

    fun observe(): Flow<SearchPageUiState>

    // 清空关键词与结果
    fun clearSearchResults()

    fun setSearchResultsVisible(visible: Boolean)

    fun clearError()

    fun clearReturnToPlayerRequest()
}

/** 首页搜索页状态持有者：返回键分流、离开清理与回播放器请求 */
internal class SearchPageViewModel(
    private val source: SearchPageSource,
) : ViewModel() {

    val uiState: StateFlow<SearchPageUiState> = source.observe()
        .stateIn(viewModelScope, SharingStarted.Eagerly, source.snapshot())

    // 返回键：有搜索内容先清空并留在搜索页（返回 true）；否则清掉残留结果与错误，交由调用方离开（返回 false）
    fun onBack(): Boolean {
        return if (source.snapshot().hasSearchContent) {
            source.clearSearchResults()
            source.clearError()
            true
        } else {
            source.setSearchResultsVisible(false)
            source.clearError()
            false
        }
    }

    // 离开搜索页（翻到其它页）：收起结果与错误提示
    fun onPageLeft() {
        source.setSearchResultsVisible(false)
        source.clearError()
    }

    // 起播成功后的回播放器请求：消费一次并复位
    fun onReturnToPlayerRequested() {
        if (!source.snapshot().returnToPlayerRequested) return
        source.clearReturnToPlayerRequest()
    }
}
