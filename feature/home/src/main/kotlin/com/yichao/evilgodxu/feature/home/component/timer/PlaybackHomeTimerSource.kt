package com.yichao.evilgodxu.feature.home.component.timer

import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.ui.observeSnapshot
import kotlinx.coroutines.flow.Flow

// 定时读数已由数据层状态流承载，经 observeSnapshot 转成数据流供 ViewModel 消费
internal class PlaybackHomeTimerSource(
    private val playbackState: MusicPlaybackState,
) : HomeTimerSource {

    override fun snapshot(): HomeTimerUiState = HomeTimerUiState(
        minutes = playbackState.timerMinutes,
        remainingMinutes = playbackState.timerRemaining,
    )

    override fun observe(): Flow<HomeTimerUiState> =
        observeSnapshot(playbackState.stateFlow, playbackState.sleepTimerState) { snapshot() }

    override fun setMinutes(minutes: Int) {
        playbackState.setTimerMinutes(minutes)
    }

    override fun start(minutes: Int) {
        playbackState.startTimer(minutes)
    }

    override fun stop() {
        playbackState.stopTimer()
    }
}
