package com.yichao.evilgodxu.screens.home.component.timer

import androidx.compose.runtime.snapshotFlow
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import kotlinx.coroutines.flow.Flow

// 定时状态是 Compose 快照态，借 snapshotFlow 转成数据流供 ViewModel 消费
internal class PlaybackHomeTimerSource(
    private val playbackState: MusicPlaybackState,
) : HomeTimerSource {

    override fun snapshot(): HomeTimerUiState = HomeTimerUiState(
        minutes = playbackState.timerMinutes,
        remainingMinutes = playbackState.timerRemaining,
    )

    override fun observe(): Flow<HomeTimerUiState> = snapshotFlow { snapshot() }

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