package com.yichao.evilgodxu.feature.home.component.progress

import com.yichao.evilgodxu.core.audio.analysis.isLosslessFormat
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.playback.state.seekToAndPlay
import com.yichao.evilgodxu.core.ui.observeSnapshot
import kotlinx.coroutines.flow.Flow

// 播放状态里的进度与链路读数走 StateFlow，曲目字段是 Compose 快照态，由 observeSnapshot 合并
internal class PlaybackProgressSource(
    private val playbackState: MusicPlaybackState,
) : ProgressSource {

    override fun snapshot(): ProgressUiState {
        // 只展示归属当前曲目与音源的源格式
        val format = playbackState.audioSignalPathFormat
            .takeIf { playbackState.isAudioSignalPathCurrent }
        return ProgressUiState(
            displayTrackId = playbackState.currentTrack?.id,
            durationMs = playbackState.currentTrack?.duration?.takeIf { it > 0L } ?: playbackState.duration,
            // 读引擎实时位置：轮询写入 currentPosition 时随之重算，未就绪时为 0
            positionMs = if (playbackState.currentPosition >= 0L) playbackState.lyricPositionMs else 0L,
            seekableDurationMs = playbackState.duration,
            format = format,
            outputDevice = playbackState.outputDevice,
            // 低于无损且当前曲目可升级
            canUpgradeLossless = format != null &&
                !isLosslessFormat(format) &&
                playbackState.currentTrack?.isUpgradableToLossless() == true,
        )
    }

    override fun observe(): Flow<ProgressUiState> = observeSnapshot(
        playbackState.stateFlow,
        playbackState.progressState,
        playbackState.audioSignalState,
    ) { snapshot() }

    override fun seekTo(positionMs: Long) {
        seekToAndPlay(playbackState, positionMs)
        // 立刻回写，避免被旧回报钳回
        playbackState.setCurrentPosition(positionMs)
    }
}
