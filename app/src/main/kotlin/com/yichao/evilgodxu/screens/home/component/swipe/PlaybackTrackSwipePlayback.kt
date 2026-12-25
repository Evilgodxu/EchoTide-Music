package com.yichao.evilgodxu.screens.home.component.swipe

import android.content.Context
import com.yichao.evilgodxu.data.music.playback.TrackSwitchKind
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.data.music.playback.state.playTrackAt

// 纵向切歌手势的播放侧适配：相邻曲目索引与起播转发给播放状态
internal class PlaybackTrackSwipePlayback(
    private val playbackState: MusicPlaybackState,
    private val context: Context,
) : TrackSwipePlayback {

    override fun nextIndex(): Int = playbackState.nextIndex()

    override fun previousIndex(): Int = playbackState.previousIndex()

    override suspend fun play(index: Int, next: Boolean) {
        playTrackAt(
            context,
            playbackState,
            index,
            switchKind = if (next) TrackSwitchKind.Next else TrackSwitchKind.Previous,
        )
    }
}