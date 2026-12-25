package com.yichao.evilgodxu.screens.home.expanded.player

import android.content.Context
import androidx.compose.runtime.snapshotFlow
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.data.music.playback.state.playTrackAt
import kotlinx.coroutines.flow.Flow

// 播放状态里的曲目与队列是 Compose 快照态，借 snapshotFlow 转成数据流供 ViewModel 消费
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

    override fun observe(): Flow<LandscapePlayerUiState> = snapshotFlow { snapshot() }

    override suspend fun playTrack(index: Int) {
        playTrackAt(context, playbackState, index)
    }
}