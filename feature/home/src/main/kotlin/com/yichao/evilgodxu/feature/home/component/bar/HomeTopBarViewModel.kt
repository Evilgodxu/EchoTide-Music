package com.yichao.evilgodxu.feature.home.component.bar

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/** 首页标题栏的数据出口：生产实现桥接播放状态，测试可替换为 fake */
internal interface HomeTopBarSource {
    fun snapshot(): HomeTopBarUiState

    fun observe(): Flow<HomeTopBarUiState>

    // 切换当前曲目的收藏态；无曲目时由实现忽略
    fun toggleFavorite()
}

/** 首页标题栏状态持有者：曲目信息与收藏动作转发 */
internal class HomeTopBarViewModel(
    private val source: HomeTopBarSource,
) : ViewModel() {

    val uiState: StateFlow<HomeTopBarUiState> = source.observe()
        .stateIn(viewModelScope, SharingStarted.Eagerly, source.snapshot())

    fun onToggleFavorite() {
        source.toggleFavorite()
    }
}
