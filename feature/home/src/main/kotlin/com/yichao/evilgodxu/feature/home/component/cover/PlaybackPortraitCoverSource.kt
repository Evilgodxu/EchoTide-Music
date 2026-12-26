package com.yichao.evilgodxu.feature.home.component.cover

import android.content.Context
import com.yichao.evilgodxu.core.data.metadata.CoverExporter
import com.yichao.evilgodxu.core.data.metadata.loadRecentCovers
import com.yichao.evilgodxu.core.data.panel.applyCoverCandidate
import com.yichao.evilgodxu.core.data.panel.applyLocalCover
import com.yichao.evilgodxu.core.data.panel.searchCoverCandidates
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.model.MusicSearchSource
import com.yichao.evilgodxu.core.model.RecentCover
import com.yichao.evilgodxu.core.ui.observeSnapshot
import kotlinx.coroutines.flow.Flow

// 播放状态里的封面字段是 Compose 快照态，混音预览曲目已改 StateFlow，由 observeSnapshot 合并两种来源
internal class PlaybackPortraitCoverSource(
    private val playbackState: MusicPlaybackState,
    private val context: Context,
) : PortraitCoverSource {

    override fun snapshot(): PortraitCoverUiState = PortraitCoverUiState(
        displayTrack = playbackState.displayTrack,
        displayTrackSwitchKind = playbackState.displayTrackSwitchKind,
        currentTrack = playbackState.currentTrack,
        source = playbackState.coverRefreshSource,
        searching = playbackState.isCoverSearching,
        candidates = playbackState.coverCandidates,
        localCandidates = playbackState.localCoverCandidates,
    )

    override fun observe(): Flow<PortraitCoverUiState> = observeSnapshot(playbackState.stateFlow, 
        playbackState.searchPanelState,
        playbackState.autoMixTrackPreview.state,
    ) { snapshot() }

    override fun setSource(source: MusicSearchSource) {
        playbackState.setCoverRefreshSource(source)
    }

    override suspend fun searchCandidates(source: MusicSearchSource) {
        val track = playbackState.currentTrack ?: return
        searchCoverCandidates(playbackState, track, source)
    }

    override suspend fun applyCandidate(candidateId: Long): Boolean {
        val track = playbackState.currentTrack ?: return false
        val candidate = playbackState.coverCandidates.firstOrNull { it.id == candidateId } ?: return false
        return applyCoverCandidate(context, playbackState, track, candidate)
    }

    override fun clearCandidates() {
        playbackState.setCoverCandidates(emptyList())
    }

    override suspend fun loadLocalCovers() {
        playbackState.setLocalCoverCandidates(loadRecentCovers(context))
    }

    override fun clearLocalCovers() {
        playbackState.setLocalCoverCandidates(emptyList())
    }

    override suspend fun applyLocalCover(cover: RecentCover): Boolean {
        val track = playbackState.currentTrack ?: return false
        return applyLocalCover(context, playbackState, track, cover)
    }

    override suspend fun exportCover(): CoverExporter.Result {
        val track = playbackState.currentTrack ?: return CoverExporter.Result.Failed
        return CoverExporter.export(context, track)
    }
}
