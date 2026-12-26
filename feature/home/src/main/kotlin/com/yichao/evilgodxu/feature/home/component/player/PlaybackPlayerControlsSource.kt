package com.yichao.evilgodxu.feature.home.component.player

import android.content.Context
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.playback.state.playTrackAt
import com.yichao.evilgodxu.core.data.playback.state.togglePlayPause
import com.yichao.evilgodxu.core.model.PlayMode
import com.yichao.evilgodxu.core.model.TrackSwitchKind
import com.yichao.evilgodxu.core.ui.observeSnapshot
import kotlinx.coroutines.flow.Flow

// 播放状态里的模式与播放态是 Compose 快照态，改以状态流通知，经 observeSnapshot 转成数据流供 ViewModel 消费
internal class PlaybackPlayerControlsSource(
    private val playbackState: MusicPlaybackState,
    private val context: Context,
) : PlayerControlsSource {

    override fun snapshot(): PlayerControlsUiState = PlayerControlsUiState(
        playMode = playbackState.playMode,
        isPlaying = playbackState.isPlaying,
        hasPlaylist = playbackState.playlist.isNotEmpty(),
    )

    override fun observe(): Flow<PlayerControlsUiState> = observeSnapshot(playbackState.stateFlow) { snapshot() }

    override fun togglePlayPause() {
        togglePlayPause(playbackState)
    }

    override fun selectPlayMode(mode: PlayMode) {
        playbackState.selectPlayMode(mode)
    }

    override suspend fun playPrevious() {
        val prev = playbackState.previousIndex()
        if (prev >= 0) {
            playTrackAt(context, playbackState, prev, switchKind = TrackSwitchKind.Previous)
        }
    }

    override suspend fun playNext() {
        val next = playbackState.nextIndex()
        if (next >= 0) {
            playTrackAt(context, playbackState, next, switchKind = TrackSwitchKind.Next)
        }
    }
}
