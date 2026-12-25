package com.yichao.evilgodxu.screens.home.component.shell

import com.yichao.evilgodxu.data.music.metadata.CoverBackgroundColors
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.ui.component.CoverFlowFrameRequest
import com.yichao.evilgodxu.ui.component.CoverFlowFrameStore
import com.yichao.evilgodxu.ui.common.observeSnapshot
import kotlinx.coroutines.flow.Flow

// 播放状态里的展示曲目是 Compose 快照态，混音预览曲目已改 StateFlow，由 observeSnapshot 合并两种来源
internal class PlaybackHomeBackdropSource(
    private val playbackState: MusicPlaybackState,
) : HomeBackdropSource {

    override fun snapshot(): HomeBackdropUiState = HomeBackdropUiState(
        displayTrack = playbackState.displayTrack,
    )

    override fun observe(): Flow<HomeBackdropUiState> =
        observeSnapshot(playbackState.stateFlow, playbackState.autoMixTrackPreview.state) { snapshot() }

    override fun startFramePrecompute() {
        CoverFlowFrameStore.start(
            density = playbackState.appContext.resources.displayMetrics.density,
            updates = observeSnapshot(playbackState.stateFlow, playbackState.coverRevisionFlow) {
                CoverFlowFrameRequest(playbackState.currentTrack, playbackState.coverRevision)
            },
        )
    }

    override fun saveExtractedColors(audioUri: String, colors: CoverBackgroundColors) {
        playbackState.backgroundColors.saveFor(audioUri, colors)
    }
}