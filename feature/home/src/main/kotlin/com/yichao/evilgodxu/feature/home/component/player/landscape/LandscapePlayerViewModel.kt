package com.yichao.evilgodxu.feature.home.component.player.landscape

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 横屏播放页的数据出口：生产实现桥接播放状态，测试可替换为 fake */
internal interface LandscapePlayerSource {
    fun snapshot(): LandscapePlayerUiState

    fun observe(): Flow<LandscapePlayerUiState>

    // 轮播选中第 index 首并起播
    suspend fun playTrack(index: Int)
}

/** 横屏播放页状态持有者：快照桥接与轮播选曲转发 */
internal class LandscapePlayerViewModel(
    private val source: LandscapePlayerSource,
) : ViewModel() {

    val uiState: StateFlow<LandscapePlayerUiState> = source.observe()
        .stateIn(viewModelScope, SharingStarted.Eagerly, source.snapshot())

    fun onCarouselTrackSelected(index: Int) {
        viewModelScope.launch { source.playTrack(index) }
    }
}
