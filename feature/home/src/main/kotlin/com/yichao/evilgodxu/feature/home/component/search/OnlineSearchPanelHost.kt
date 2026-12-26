package com.yichao.evilgodxu.feature.home.component.search

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.feature.home.LocalHomeDependencies

// 在线搜索 VM 接线：搜索页面板与播放页「在线搜索」入口共用同一 Activity 作用域实例
@Composable
internal fun onlineSearchViewModel(): OnlineSearchViewModel {
    val appContext = LocalContext.current.applicationContext
    val playbackState = LocalHomeDependencies.current.playbackState
    return viewModel(
        factory = viewModelFactory {
            initializer {
                OnlineSearchViewModel(PlaybackOnlineSearchSource(playbackState, appContext))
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
