package com.yichao.evilgodxu.feature.home.component.timer

import androidx.compose.runtime.Composable
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState

// 首页计时接线：定时对话框、标题栏剩余时间与播放面板开关共用同一 Activity 作用域实例
@Composable
internal fun homeTimerViewModel(playbackState: MusicPlaybackState): HomeTimerViewModel {
    return viewModel(
        factory = viewModelFactory {
            initializer {
                HomeTimerViewModel(PlaybackHomeTimerSource(playbackState))
            }
        },
    )
}
