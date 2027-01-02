package com.yichao.evilgodxu.feature.home.component.audioinfo

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yichao.evilgodxu.feature.home.component.player.VolumeScale
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 播放面板的数据出口：只读链路状态与音量读写，生产实现桥接播放状态，测试可替换为 fake */
internal interface AudioInfoSource {
    fun snapshot(): AudioInfoUiState

    fun observe(): Flow<AudioInfoUiState>

    fun readVolumeScale(): VolumeScale

    fun writeVolumeLevel(step: Int)

    /** 面板可见期间的外部音量变化信号，收到后按 [readVolumeScale] 重读 */
    fun observeVolumeChanges(): Flow<Unit>
}

/** 播放面板状态持有者：链路读数随播放状态刷新，面板可见期间音量刻度随外部调节实时重读 */
internal class AudioInfoViewModel(
    private val source: AudioInfoSource,
) : ViewModel() {

    private val volumeScale = MutableStateFlow(source.readVolumeScale())
    private var volumeJob: Job? = null

    val uiState: StateFlow<AudioInfoUiState> = combine(
        source.observe(),
        volumeScale,
    ) { state, scale ->
        state.copy(volumeScale = scale)
    }.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        source.snapshot().copy(volumeScale = volumeScale.value),
    )

    // 面板可见时重读并订阅外部音量变化，隐藏后停止监听
    fun onPanelVisibleChanged(visible: Boolean) {
        volumeJob?.cancel()
        volumeJob = null
        if (!visible) return
        refreshVolume()
        volumeJob = viewModelScope.launch {
            source.observeVolumeChanges().collect { refreshVolume() }
        }
    }

    // 系统音量或独占档位可能已在别处改过，按当前链路重读
    private fun refreshVolume() {
        volumeScale.value = source.readVolumeScale()
    }

    fun onVolumeLevelChange(step: Int) {
        val scale = volumeScale.value
        val clamped = step.coerceIn(scale.min, scale.max)
        if (clamped == scale.level) return
        source.writeVolumeLevel(clamped)
        volumeScale.value = scale.withLevel(clamped)
    }
}
