package com.yichao.evilgodxu.screens.home.component.shell

import androidx.compose.runtime.snapshotFlow
import com.yichao.evilgodxu.data.music.metadata.CoverBackgroundColors
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.ui.component.CoverFlowFrameStore
import kotlinx.coroutines.flow.Flow

// 播放状态里的展示曲目是 Compose 快照态，借 snapshotFlow 转成数据流供 ViewModel 消费
internal class PlaybackHomeBackdropSource(
    private val playbackState: MusicPlaybackState,
) : HomeBackdropSource {

    override fun snapshot(): HomeBackdropUiState = HomeBackdropUiState(
        displayTrack = playbackState.displayTrack,
    )

    override fun observe(): Flow<HomeBackdropUiState> = snapshotFlow { snapshot() }

    override fun startFramePrecompute() {
        CoverFlowFrameStore.start(playbackState)
    }

    override fun saveExtractedColors(audioUri: String, colors: CoverBackgroundColors) {
        playbackState.backgroundColors.saveFor(audioUri, colors)
    }
}