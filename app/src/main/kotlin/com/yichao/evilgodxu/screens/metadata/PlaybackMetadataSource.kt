package com.yichao.evilgodxu.screens.metadata

import android.content.Context
import com.yichao.evilgodxu.data.music.model.MusicSearchSource
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.data.music.panel.applyCoverCandidate as applyCoverInPanel
import com.yichao.evilgodxu.data.music.panel.searchCoverCandidates as searchCoverInPanel
import com.yichao.evilgodxu.data.music.panel.searchMetadataCandidates as searchMetadataInPanel
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.ui.component.observeSnapshot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

// 播放状态里的曲库仍是 Compose 快照态，候选字段已改 StateFlow，由 observeSnapshot 合并两种来源
internal class PlaybackMetadataSource(
    private val playbackState: MusicPlaybackState,
    private val context: Context,
    private val trackId: Long,
) : MetadataSource {

    override fun snapshot(): MetadataPlaybackSnapshot = MetadataPlaybackSnapshot(
        targetTrack = track(),
        isCoverSearching = playbackState.isCoverSearching,
        coverCandidates = playbackState.coverCandidates,
        coverRefreshSource = playbackState.coverRefreshSource,
        isMetadataFillSearching = playbackState.isMetadataFillSearching,
        metadataFillCandidates = playbackState.metadataFillCandidates,
        metadataFillSource = playbackState.metadataFillSource,
    )

    override fun observe(): Flow<MetadataPlaybackSnapshot> =
        observeSnapshot(playbackState.stateFlow, playbackState.searchPanelState) { snapshot() }

    override fun track(): MusicTrack? =
        playbackState.playlist.firstOrNull { it.id == trackId }
            ?: playbackState.libraryTracks.firstOrNull { it.id == trackId }

    override fun allTracks(): List<MusicTrack> = playbackState.playlist + playbackState.libraryTracks

    override fun setCoverRefreshSource(source: MusicSearchSource) {
        playbackState.setCoverRefreshSource(source)
    }

    override fun setCoverCandidates(candidates: List<NeteaseSongSearchResult>) {
        playbackState.setCoverCandidates(candidates)
    }

    override fun setMetadataFillSource(source: MusicSearchSource) {
        playbackState.metadataFillSource = source
    }

    override fun setMetadataFillCandidates(candidates: List<NeteaseSongSearchResult>) {
        playbackState.metadataFillCandidates = candidates
    }

    override suspend fun searchCoverCandidates(track: MusicTrack, source: MusicSearchSource) {
        searchCoverInPanel(playbackState, track, source)
    }

    override suspend fun applyCoverCandidate(track: MusicTrack, candidate: NeteaseSongSearchResult): Boolean =
        applyCoverInPanel(context, playbackState, track, candidate)

    override suspend fun searchMetadataCandidates(track: MusicTrack, source: MusicSearchSource) {
        searchMetadataInPanel(playbackState, track, source)
    }

    override suspend fun onTrackWritten(track: MusicTrack, coverChanged: Boolean) {
        playbackState.updateTrack(track)
        if (coverChanged) playbackState.coverCache.bumpCoverRevision()
    }

    override fun launchInPlaybackScope(block: suspend () -> Unit) {
        playbackState.playbackScope.launch { block() }
    }
}