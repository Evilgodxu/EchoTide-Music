package com.yichao.evilgodxu.feature.home.component.search

import androidx.compose.runtime.Composable
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.feature.home.LocalHomeDependencies

// 首页搜索页生命周期接线：工厂在非组合上下文执行，依赖先取出
@Composable
internal fun homeSearchPageViewModel(): SearchPageViewModel {
    val playbackState = LocalHomeDependencies.current.playbackState
    return viewModel(
        factory = viewModelFactory {
            initializer {
                SearchPageViewModel(PlaybackSearchPageSource(playbackState))
            }
        },
    )
}
