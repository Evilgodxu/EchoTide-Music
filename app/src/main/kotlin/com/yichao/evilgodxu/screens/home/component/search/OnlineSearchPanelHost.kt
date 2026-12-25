package com.yichao.evilgodxu.screens.home.component.search

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.LocalApplication
import com.yichao.evilgodxu.LocalPlaybackState

// 在线搜索 VM 接线：搜索页面板与播放页「在线搜索」入口共用同一 Activity 作用域实例
@Composable
internal fun onlineSearchViewModel(): OnlineSearchViewModel {
    val application = LocalApplication.current
    val playbackState = LocalPlaybackState.current
    return viewModel(
        factory = viewModelFactory {
            initializer {
                OnlineSearchViewModel(PlaybackOnlineSearchSource(playbackState, application))
            }
        },
    )
}

// 搜索页接线：工厂在非组合上下文执行，依赖先取出
@Composable
internal fun OnlineSearchPanelHost(modifier: Modifier = Modifier) {
    val viewModel = onlineSearchViewModel()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    OnlineSearchPanel(
        uiState = uiState,
        onQueryChange = viewModel::onQueryChange,
        onClearQuery = viewModel::onClearQuery,
        onSearch = viewModel::onSearch,
        onSourceSelect = viewModel::onSourceSelect,
        onHistoryClick = viewModel::onHistoryClick,
        onHistoryRemove = viewModel::onHistoryRemove,
        onHistoryClear = viewModel::onHistoryClear,
        onLoadMore = viewModel::onLoadMore,
        onResultClick = viewModel::onResultClick,
        onQualitySelect = viewModel::onQualitySelect,
        onQualityDismiss = viewModel::onQualityDismiss,
        modifier = modifier,
    )
}