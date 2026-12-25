package com.yichao.evilgodxu.screens.home.component.dialog

import android.content.Context
import com.yichao.evilgodxu.feature.player.R
import com.yichao.evilgodxu.data.music.model.MusicSearchSource
import com.yichao.evilgodxu.data.music.panel.applyLyricsCandidate
import com.yichao.evilgodxu.data.music.panel.searchLyricsCandidates
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.ui.common.observeSnapshot
import kotlinx.coroutines.flow.Flow

// 当前曲仍是 Compose 快照态，歌词刷新字段已改 StateFlow，由 observeSnapshot 合并两种来源
internal class PlaybackLyricsRefreshSource(
    private val playbackState: MusicPlaybackState,
    private val context: Context,
) : LyricsRefreshSource {

    override fun snapshot(): LyricsRefreshUiState = LyricsRefreshUiState(
        currentTrackId = playbackState.currentTrack?.id,
        source = playbackState.lyricsRefreshSource,
        isSearching = playbackState.isLyricsSearching || playbackState.isLyricsRefreshing,
        candidates = playbackState.lyricsCandidates,
        features = playbackState.lyricsCandidateFeatures,
        error = playbackState.lyricsRefreshError,
    )

    override fun observe(): Flow<LyricsRefreshUiState> =
        observeSnapshot(playbackState.stateFlow, playbackState.searchPanelState) { snapshot() }

    override fun setSource(source: MusicSearchSource) {
        playbackState.setLyricsRefreshSource(source)
    }

    override suspend fun searchCandidates(source: MusicSearchSource) {
        val track = playbackState.currentTrack ?: return
        searchLyricsCandidates(playbackState, track, source)
    }

    override suspend fun applyCandidate(candidateId: Long): Boolean {
        val track = playbackState.currentTrack ?: return false
        val candidate = playbackState.lyricsCandidates.firstOrNull { it.id == candidateId } ?: return false
        return applyLyricsCandidate(context, playbackState, track, candidate)
    }

    override fun clearCandidates() {
        playbackState.setLyricsCandidates(emptyList())
    }

    override fun setError(message: String?) {
        playbackState.setLyricsRefreshError(message)
    }

    override val applyFailedMessage: String
        get() = context.getString(R.string.music_panel_lyrics_refresh_failed)
}