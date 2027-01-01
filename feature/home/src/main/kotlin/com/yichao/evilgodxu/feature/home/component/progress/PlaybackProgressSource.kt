package com.yichao.evilgodxu.feature.home.component.progress

import com.yichao.evilgodxu.core.audio.analysis.isLosslessFormat
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.playback.state.TrackDownloadProgress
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
        val losslessUpgrade = playbackState.downloadProgress.losslessUpgrade.value.active
        val formatTask = resolveTrackFormatTask(
            trackId = playbackState.currentTrack?.id,
            losslessUpgrade = losslessUpgrade,
            onlineCache = playbackState.downloadProgress.onlineCache.value,
        )
        return ProgressUiState(
            displayTrackId = playbackState.currentTrack?.id,
            durationMs = playbackState.currentTrack?.duration?.takeIf { it > 0L } ?: playbackState.duration,
            // 读引擎实时位置：轮询写入 currentPosition 时随之重算，未就绪时为 0
            positionMs = if (playbackState.currentPosition >= 0L) playbackState.lyricPositionMs else 0L,
            seekableDurationMs = playbackState.duration,
            format = format,
            outputDevice = playbackState.outputDevice,
            formatTask = formatTask,
            losslessUpgradeFailureSeq = playbackState.downloadProgress.losslessUpgrade.value.failureSeq,
            // 低于无损且当前曲目可升级；升级中（含切到其他曲目）不重复发起
            canUpgradeLossless = losslessUpgrade == null &&
                formatTask == null &&
                format != null &&
                !isLosslessFormat(format) &&
                playbackState.currentTrack?.isUpgradableToLossless() == true,
        )
    }

    override fun observe(): Flow<ProgressUiState> = observeSnapshot(
        playbackState.stateFlow,
        playbackState.progressState,
        playbackState.audioSignalState,
        playbackState.downloadProgress.losslessUpgrade,
        playbackState.downloadProgress.onlineCache,
    ) { snapshot() }

    override fun seekTo(positionMs: Long) {
        seekToAndPlay(playbackState, positionMs)
        // 立刻回写，避免被旧回报钳回
        playbackState.setCurrentPosition(positionMs)
    }
}

// 音频信息条任务进度归属当前展示曲目：无损升级优先于在线缓存；缓存进度可为 null，须用 containsKey 判存在
internal fun resolveTrackFormatTask(
    trackId: Long?,
    losslessUpgrade: TrackDownloadProgress?,
    onlineCache: Map<Long, Float?>,
): TrackFormatTaskProgress? {
    if (trackId == null) return null
    if (losslessUpgrade?.trackId == trackId) {
        return TrackFormatTaskProgress(TrackFormatTaskKind.LosslessUpgrade, losslessUpgrade.progress)
    }
    if (onlineCache.containsKey(trackId)) {
        return TrackFormatTaskProgress(TrackFormatTaskKind.OnlineCache, onlineCache[trackId])
    }
    return null
}
