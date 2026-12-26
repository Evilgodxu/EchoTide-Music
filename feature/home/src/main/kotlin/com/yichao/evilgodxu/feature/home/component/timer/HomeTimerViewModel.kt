package com.yichao.evilgodxu.feature.home.component.timer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yichao.evilgodxu.feature.home.component.audioinfo.timerSwitchEffect
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** 定时关闭的数据出口：生产实现桥接播放状态，测试可替换为 fake */
internal interface HomeTimerSource {
    fun snapshot(): HomeTimerUiState

    fun observe(): Flow<HomeTimerUiState>

    fun setMinutes(minutes: Int)

    fun start(minutes: Int)

    fun stop()
}

/** 首页定时关闭状态持有者：对话框交互与倒计时动作 */
internal class HomeTimerViewModel(
    private val source: HomeTimerSource,
) : ViewModel() {

    // 对话框显隐是纯交互态，与播放侧的配置分钟数和剩余时间合并
    private val dialogVisible = MutableStateFlow(false)

    val uiState: StateFlow<HomeTimerUiState> = combine(source.observe(), dialogVisible) { snapshot, visible ->
        snapshot.copy(dialogVisible = visible)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, source.snapshot())

    fun onDialogOpen() {
        dialogVisible.value = true
    }

    fun onDialogDismiss() {
        dialogVisible.value = false
    }

    fun onMinutesChange(minutes: Int) {
        source.setMinutes(minutes)
    }

    fun onConfirm() {
        // 先取当前配置分钟数再启动，启动后剩余时间才开始倒计时
        val minutes = source.snapshot().minutes
        source.start(minutes)
        dialogVisible.value = false
    }

    fun onStopTimer() {
        source.stop()
    }

    // 播放面板的定时开关：开启弹配置对话框，关闭直接重置倒计时并收起对话框
    fun onSwitchChange(enabled: Boolean) {
        val effect = timerSwitchEffect(enabled)
        if (effect.stopTimer) source.stop()
        dialogVisible.value = effect.showDialog
    }
}
