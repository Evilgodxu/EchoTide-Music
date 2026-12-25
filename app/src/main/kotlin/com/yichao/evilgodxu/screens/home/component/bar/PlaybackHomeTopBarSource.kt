package com.yichao.evilgodxu.screens.home.component.bar

import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.ui.component.observeSnapshot
import kotlinx.coroutines.flow.Flow

// 播放状态里的当前曲目与收藏集合是 Compose 快照态，改以状态流通知，经 observeSnapshot 转成数据流供 ViewModel 消费
internal class PlaybackHomeTopBarSource(
    private val playbackState: MusicPlaybackState,
) : HomeTopBarSource {

    override fun snapshot(): HomeTopBarUiState {
        val track = playbackState.currentTrack
        return HomeTopBarUiState(
            title = track?.title,
            artist = track?.artist.orEmpty(),
            isLiked = track != null && track.id in playbackState.likedIds,
            favoriteEnabled = track != null,
        )
    }

    override fun observe(): Flow<HomeTopBarUiState> = observeSnapshot(playbackState.stateFlow) { snapshot() }

    override fun toggleFavorite() {
        val track = playbackState.currentTrack ?: return
        playbackState.toggleFavorite(track.id)
    }
}