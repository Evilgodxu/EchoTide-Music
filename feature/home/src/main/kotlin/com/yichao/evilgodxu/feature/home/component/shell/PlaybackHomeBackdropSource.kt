package com.yichao.evilgodxu.feature.home.component.shell

import com.yichao.evilgodxu.core.data.metadata.CoverBackgroundColors
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.ui.observeSnapshot
import com.yichao.evilgodxu.feature.home.component.CoverFlowFrameRequest
import com.yichao.evilgodxu.feature.home.component.CoverFlowFrameStore
import kotlinx.coroutines.flow.Flow

// 播放状态里的曲目是 Compose 快照态，由 observeSnapshot 合并成 StateFlow
internal class PlaybackHomeBackdropSource(
    private val playbackState: MusicPlaybackState,
) : HomeBackdropSource {

    override fun snapshot(): HomeBackdropUiState = HomeBackdropUiState(
        displayTrack = playbackState.currentTrack,
    )

    override fun observe(): Flow<HomeBackdropUiState> =
        observeSnapshot(playbackState.stateFlow) { snapshot() }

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
