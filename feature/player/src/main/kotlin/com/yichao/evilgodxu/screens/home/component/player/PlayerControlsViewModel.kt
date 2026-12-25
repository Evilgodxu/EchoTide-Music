package com.yichao.evilgodxu.screens.home.component.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yichao.evilgodxu.data.music.model.PlayMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 底部控制栏的数据出口：生产实现桥接播放状态，测试可替换为 fake */
internal interface PlayerControlsSource {
    fun snapshot(): PlayerControlsUiState

    fun observe(): Flow<PlayerControlsUiState>

    fun togglePlayPause()

    fun selectPlayMode(mode: PlayMode)

    // 切到上一曲/下一曲；无可用目标时由实现忽略
    suspend fun playPrevious()

    suspend fun playNext()
}

/** 底部控制栏状态持有者：快照桥接与按钮动作转发 */
internal class PlayerControlsViewModel(
    private val source: PlayerControlsSource,
) : ViewModel() {

    val uiState: StateFlow<PlayerControlsUiState> = source.observe()
        .stateIn(viewModelScope, SharingStarted.Eagerly, source.snapshot())

    fun onPlayPauseClick() {
        source.togglePlayPause()
    }

    fun onPlayModeSelect(mode: PlayMode) {
        source.selectPlayMode(mode)
    }

    fun onPreviousClick() {
        viewModelScope.launch { source.playPrevious() }
    }

    fun onNextClick() {
        viewModelScope.launch { source.playNext() }
    }
}