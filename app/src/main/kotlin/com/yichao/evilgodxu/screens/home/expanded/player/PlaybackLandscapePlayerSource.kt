package com.yichao.evilgodxu.screens.home.expanded.player

import android.content.Context
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.data.music.playback.state.playTrackAt
import com.yichao.evilgodxu.ui.component.observeSnapshot
import kotlinx.coroutines.flow.Flow

// 播放状态里的曲目与队列是 Compose 快照态，混音预览曲目已改 StateFlow，由 observeSnapshot 合并两种来源
internal class PlaybackLandscapePlayerSource(
    private val playbackState: MusicPlaybackState,
    private val context: Context,
) : LandscapePlayerSource {

    override fun snapshot(): LandscapePlayerUiState = LandscapePlayerUiState(
        displayTrack = playbackState.displayTrack,
        displayTrackSwitchKind = playbackState.displayTrackSwitchKind,
        playlist = playbackState.playlist,
        currentIndex = playbackState.currentIndex.coerceAtLeast(0),
    )

    override fun observe(): Flow<LandscapePlayerUiState> =
        observeSnapshot(playbackState.stateFlow, playbackState.autoMixTrackPreview.state) { snapshot() }

    override suspend fun playTrack(index: Int) {
        playTrackAt(context, playbackState, index)
    }
}