package com.yichao.evilgodxu.feature.home.component.player.landscape

import android.content.Context
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.playback.state.playTrackAt
import com.yichao.evilgodxu.core.ui.observeSnapshot
import kotlinx.coroutines.flow.Flow

// 播放状态里的曲目与队列是 Compose 快照态，由 observeSnapshot 合并成 StateFlow
internal class PlaybackLandscapePlayerSource(
    private val playbackState: MusicPlaybackState,
    private val context: Context,
) : LandscapePlayerSource {

    override fun snapshot(): LandscapePlayerUiState = LandscapePlayerUiState(
        displayTrack = playbackState.currentTrack,
        displayTrackSwitchKind = playbackState.lastSwitchKind,
        playlist = playbackState.playlist,
        currentIndex = playbackState.currentIndex.coerceAtLeast(0),
    )

    override fun observe(): Flow<LandscapePlayerUiState> =
        observeSnapshot(playbackState.stateFlow) { snapshot() }

    override suspend fun playTrack(index: Int) {
        playTrackAt(context, playbackState, index)
    }
}
