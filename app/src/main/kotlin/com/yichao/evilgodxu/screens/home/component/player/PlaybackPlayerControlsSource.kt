package com.yichao.evilgodxu.screens.home.component.player

import android.content.Context
import androidx.compose.runtime.snapshotFlow
import com.yichao.evilgodxu.data.music.model.PlayMode
import com.yichao.evilgodxu.data.music.playback.TrackSwitchKind
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.data.music.playback.state.playTrackAt
import com.yichao.evilgodxu.data.music.playback.state.togglePlayPause
import com.yichao.evilgodxu.ui.component.selectPlayMode
import kotlinx.coroutines.flow.Flow

// 播放状态里的模式与播放态是 Compose 快照态，借 snapshotFlow 转成数据流供 ViewModel 消费
internal class PlaybackPlayerControlsSource(
    private val playbackState: MusicPlaybackState,
    private val context: Context,
) : PlayerControlsSource {

    override fun snapshot(): PlayerControlsUiState = PlayerControlsUiState(
        playMode = playbackState.playMode,
        isPlaying = playbackState.isPlaying,
        hasPlaylist = playbackState.playlist.isNotEmpty(),
    )

    override fun observe(): Flow<PlayerControlsUiState> = snapshotFlow { snapshot() }

    override fun togglePlayPause() {
        togglePlayPause(playbackState)
    }

    override fun selectPlayMode(mode: PlayMode) {
        selectPlayMode(playbackState, mode)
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