package com.yichao.evilgodxu.feature.home.component.playlist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/** 分组页数据出口：分组与封面由存储派生，生产实现桥接播放状态与顺序存档 */
internal interface PlaylistGroupsSource {
    fun snapshot(): PlaylistGroupsUiState

    fun observe(): Flow<PlaylistGroupsUiState>
}

/** 分组页状态持有者：只做快照桥接，分组与封面都在源里派生 */
internal class PlaylistGroupsViewModel(
    source: PlaylistGroupsSource,
) : ViewModel() {

    val uiState: StateFlow<PlaylistGroupsUiState> = source.observe()
        .stateIn(viewModelScope, SharingStarted.Eagerly, source.snapshot())
}
