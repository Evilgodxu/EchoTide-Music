package com.yichao.evilgodxu.screens.home.component.progress

import com.yichao.evilgodxu.data.music.analysis.isLosslessFormat
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.data.music.playback.state.seekToAndPlay
import com.yichao.evilgodxu.ui.component.observeSnapshot
import kotlinx.coroutines.flow.Flow

// 播放状态里的曲目仍是 Compose 快照态，进度与链路读数、混音预览曲目已改 StateFlow，由 observeSnapshot 合并
internal class PlaybackProgressSource(
    private val playbackState: MusicPlaybackState,
) : ProgressSource {

    override fun snapshot(): ProgressUiState {
        // 只展示归属当前曲目与音源的源格式
        val format = playbackState.audioSignalPathFormat
            .takeIf { playbackState.isAudioSignalPathCurrent }
        return ProgressUiState(
            displayTrackId = playbackState.displayTrack?.id,
            durationMs = playbackState.displayDurationMs,
            // 读引擎实时位置：轮询写入 currentPosition 时随之重算，未就绪时为 0
            positionMs = if (playbackState.currentPosition >= 0L) playbackState.displayPositionMs else 0L,
            seekableDurationMs = playbackState.duration,
            format = format,
            outputDevice = playbackState.outputDevice,
            isMixing = playbackState.isAutoMixing && playbackState.isPlaying,
            // 低于无损且当前曲目可升级
            canUpgradeLossless = format != null &&
                !isLosslessFormat(format) &&
                playbackState.currentTrack?.isUpgradableToLossless() == true,
        )
    }

    override fun observe(): Flow<ProgressUiState> = observeSnapshot(playbackState.stateFlow, 
        playbackState.progressState,
        playbackState.audioSignalState,
        playbackState.autoMixTrackPreview.state,
    ) { snapshot() }

    override fun seekTo(positionMs: Long) {
        seekToAndPlay(playbackState, positionMs)
        // 立刻回写，避免被旧回报钳回
        playbackState.setCurrentPosition(positionMs)
    }
}