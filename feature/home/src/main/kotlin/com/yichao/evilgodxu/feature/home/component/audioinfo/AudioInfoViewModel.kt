package com.yichao.evilgodxu.feature.home.component.audioinfo

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yichao.evilgodxu.feature.home.component.player.VolumeScale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** 播放面板的数据出口：只读链路状态与音量读写，生产实现桥接播放状态，测试可替换为 fake */
internal interface AudioInfoSource {
    fun snapshot(): AudioInfoUiState

    fun observe(): Flow<AudioInfoUiState>

    fun readVolumeScale(): VolumeScale

    fun writeVolumeLevel(step: Int)
}

/** 播放面板状态持有者：链路读数随播放状态刷新，音量刻度只在创建、打开面板与独占接管变化时重读 */
internal class AudioInfoViewModel(
    private val source: AudioInfoSource,
) : ViewModel() {

    private val volumeScale = MutableStateFlow(source.readVolumeScale())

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

    // 系统音量可能已在别处改过，打开面板或独占接管变化后重读
    fun refreshVolume() {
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
