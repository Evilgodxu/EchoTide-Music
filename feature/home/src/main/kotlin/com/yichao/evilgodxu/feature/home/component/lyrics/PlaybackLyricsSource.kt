package com.yichao.evilgodxu.feature.home.component.lyrics

import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.playback.state.seekToAndPlay
import com.yichao.evilgodxu.core.ui.observeSnapshot
import kotlinx.coroutines.flow.Flow

// 播放状态里的曲目与播放态是 Compose 快照态，由 observeSnapshot 合并成 StateFlow
internal class PlaybackLyricsSource(
    private val playbackState: MusicPlaybackState,
) : LyricsSource {

    override fun snapshot(): LyricsUiState {
        val track = playbackState.currentTrack
        return LyricsUiState(
            displayTrackId = track?.id,
            hasDisplayTrack = track != null,
            lines = track?.lyricLines.orEmpty(),
            lyricCachePath = track?.lyricCachePath,
            lyricFailed = track?.lyricFailed ?: false,
            isPlaying = playbackState.isPlaying,
            isScanning = playbackState.isScanning,
            currentTrackId = track?.id,
            canTuneLyrics = track?.lyricLines?.isNotEmpty() == true,
        )
    }

    override fun observe(): Flow<LyricsUiState> =
        observeSnapshot(playbackState.stateFlow) { snapshot() }

    override fun seedLyricPosition(trackId: Long?): Long = playbackState.seedLyricPosition(trackId)

    override fun displayLyricPositionMs(): Long = playbackState.lyricPositionMs

    override fun lyricPositionMs(): Long = playbackState.lyricPositionMs

    override fun recordLyricPosition(trackId: Long?, positionMs: Long) {
        playbackState.recordLyricPosition(trackId, positionMs)
    }

    override fun requestMetadata() {
        playbackState.requestMetadata(playbackState.currentTrack)
    }

    override fun seekToLyricTime(absoluteMs: Long) {
        // 绝对时间换算到播放器坐标系
        seekToAndPlay(playbackState, playbackState.toPlayerPosition(absoluteMs))
    }

    override fun adjustLyricsOffset(stepMs: Long) {
        playbackState.adjustLyricsOffset(stepMs)
    }
}
