package com.yichao.evilgodxu.feature.home.component.progress

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** 进度条与音频信息条的数据出口：生产实现桥接播放状态，测试可替换为 fake */
internal interface ProgressSource {
    fun snapshot(): ProgressUiState

    fun observe(): Flow<ProgressUiState>

    // 按播放器坐标定位并起播
    fun seekTo(positionMs: Long)
}

/** 进度条状态持有者：展示快照、拖动跳转与无损升级请求 */
internal class ProgressViewModel(
    private val source: ProgressSource,
) : ViewModel() {

    // 无损升级对话框由页面持有，这里只发一次性请求
    private val upgradeRequest = MutableStateFlow(false)

    val uiState: StateFlow<ProgressUiState> = combine(source.observe(), upgradeRequest) { state, requested ->
        state.copy(losslessUpgradeRequested = requested)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, source.snapshot())

    // 点击格式条：仅在曲目可升级时发出请求，其余情况只当普通点击
    fun onFormatClick() {
        if (source.snapshot().canUpgradeLossless) upgradeRequest.value = true
    }

    fun onLosslessUpgradeHandled() {
        upgradeRequest.value = false
    }

    // 松手跳转：比例换算为播放器坐标后定位，未知总时长时不跳
    fun onSeek(fraction: Float) {
        val state = source.snapshot()
        if (state.seekableDurationMs <= 0L) return
        val target = (fraction * state.seekableDurationMs).toLong()
            .coerceIn(0L, state.seekableDurationMs)
        source.seekTo(target)
    }
}
