package com.yichao.evilgodxu.feature.home.component.shell

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yichao.evilgodxu.core.data.metadata.CoverBackgroundColors
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/** 首页背景的数据出口：生产实现桥接播放状态，测试可替换为 fake */
internal interface HomeBackdropSource {
    fun snapshot(): HomeBackdropUiState

    fun observe(): Flow<HomeBackdropUiState>

    // 首页首次组合调用一次：观察切歌并代为现算背景帧
    fun startFramePrecompute()

    // 背景自行算出取色后回写，供下次冷启动首帧直接铺色
    fun saveExtractedColors(audioUri: String, colors: CoverBackgroundColors)
}

/** 首页沉浸背景状态持有者：展示曲目与背景取色回写 */
internal class HomeBackdropViewModel(
    private val source: HomeBackdropSource,
) : ViewModel() {

    val uiState: StateFlow<HomeBackdropUiState> = source.observe()
        .stateIn(viewModelScope, SharingStarted.Eagerly, source.snapshot())

    fun onStart() {
        source.startFramePrecompute()
    }

    fun onExtractedColors(audioUri: String, colors: CoverBackgroundColors) {
        source.saveExtractedColors(audioUri, colors)
    }
}
