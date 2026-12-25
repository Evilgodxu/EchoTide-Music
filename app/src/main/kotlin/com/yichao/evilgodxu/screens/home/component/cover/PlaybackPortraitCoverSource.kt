package com.yichao.evilgodxu.screens.home.component.cover

import android.content.Context
import com.yichao.evilgodxu.data.music.metadata.CoverExporter
import com.yichao.evilgodxu.data.music.model.MusicSearchSource
import com.yichao.evilgodxu.data.music.model.RecentCover
import com.yichao.evilgodxu.data.music.panel.applyCoverCandidate
import com.yichao.evilgodxu.data.music.panel.applyLocalCover
import com.yichao.evilgodxu.data.music.panel.searchCoverCandidates
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.ui.component.observeSnapshot
import com.yichao.evilgodxu.ui.component.player.loadRecentCovers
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