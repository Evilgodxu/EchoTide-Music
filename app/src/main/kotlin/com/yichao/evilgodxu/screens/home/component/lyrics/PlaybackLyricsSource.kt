package com.yichao.evilgodxu.screens.home.component.lyrics

import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.data.music.playback.state.seekToAndPlay
import com.yichao.evilgodxu.ui.component.observeSnapshot
import kotlinx.coroutines.flow.Flow

// 播放状态里的曲目与播放态是 Compose 快照态，混音预览曲目已改 StateFlow，由 observeSnapshot 合并两种来源
internal class PlaybackLyricsSource(
    private val playbackState: MusicPlaybackState,
) : LyricsSource {

    override fun snapshot(): LyricsUiState {
        val displayTrack = playbackState.displayTrack
        val currentTrack = playbackState.currentTrack
        return LyricsUiState(
            displayTrackId = displayTrack?.id,
            hasDisplayTrack = displayTrack != null,
            lines = displayTrack?.lyricLines.orEmpty(),
            lyricCachePath = displayTrack?.lyricCachePath,
            lyricFailed = displayTrack?.lyricFailed ?: false,
            isPlaying = playbackState.isPlaying,
            isScanning = playbackState.isScanning,
            currentTrackId = currentTrack?.id,
            canTuneLyrics = currentTrack?.lyricLines?.isNotEmpty() == true,
        )
    }

    override fun observe(): Flow<LyricsUiState> =
        observeSnapshot(playbackState.stateFlow, playbackState.autoMixTrackPreview.state) { snapshot() }

    override fun seedLyricPosition(trackId: Long?): Long = playbackState.seedLyricPosition(trackId)

    override fun displayLyricPositionMs(): Long = playbackState.displayLyricPositionMs

    override fun lyricPositionMs(): Long = playbackState.lyricPositionMs

    override fun recordLyricPosition(trackId: Long?, positionMs: Long) {
        playbackState.recordLyricPosition(trackId, positionMs)
    }

    override fun requestMetadata() {
        playbackState.requestMetadata(playbackState.displayTrack)
    }

    override fun seekToLyricTime(absoluteMs: Long) {
        // 绝对时间换算到播放器坐标系
        seekToAndPlay(playbackState, playbackState.toPlayerPosition(absoluteMs))
    }

    override fun adjustLyricsOffset(stepMs: Long) {
        playbackState.adjustLyricsOffset(stepMs)
    }
}