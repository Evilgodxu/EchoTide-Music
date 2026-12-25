package com.yichao.evilgodxu.screens.home.component.search

import android.content.Context
import com.yichao.evilgodxu.feature.player.R
import com.yichao.evilgodxu.core.data.R as DataR
import com.yichao.evilgodxu.data.music.api.MusicQuality
import com.yichao.evilgodxu.data.music.model.MusicSearchSource
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.data.music.panel.loadMoreSearchResults
import com.yichao.evilgodxu.data.music.panel.performSearch
import com.yichao.evilgodxu.data.music.panel.playSearchResultWithQuality
import com.yichao.evilgodxu.data.music.panel.tryPlayLocalMatch
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.ui.common.observeSnapshot
import kotlinx.coroutines.flow.Flow

// 播放状态里的搜索字段是 Compose 快照态，搜索历史已改 StateFlow，由 observeSnapshot 合并两种来源
internal class PlaybackOnlineSearchSource(
    private val playbackState: MusicPlaybackState,
    private val context: Context,
) : OnlineSearchSource {

    override fun snapshot(): OnlineSearchUiState = OnlineSearchUiState(
        query = playbackState.searchQuery,
        source = playbackState.searchSource,
        results = playbackState.searchResults,
        history = playbackState.searchHistory,
        isSearching = playbackState.isSearching,
        showResults = playbackState.showSearchResults,
        hasMoreResults = playbackState.hasMoreSearchResults,
        qualityPickTrack = playbackState.qualityPickTrack,
        qualityBusy = playbackState.qualityBusy,
        qualityError = playbackState.qualityError,
    )

    override fun observe(): Flow<OnlineSearchUiState> =
        observeSnapshot(playbackState.stateFlow, playbackState.searchPanelState, playbackState.searchHistoryState) { snapshot() }

    override fun setQuery(query: String) {
        playbackState.setSearchQuery(query)
    }

    override fun setSearchResultsVisible(visible: Boolean) {
        playbackState.setSearchResultsVisible(visible)
    }

    override fun setSource(source: MusicSearchSource) {
        playbackState.setSearchSource(source)
    }

    override fun removeHistory(query: String) {
        playbackState.removeSearchHistory(query)
    }

    override fun clearHistory() {
        playbackState.clearSearchHistory()
    }

    override fun showQualityDialog(track: NeteaseSongSearchResult) {
        playbackState.qualityPickTrack = track
        playbackState.qualityBusy = false
        playbackState.qualityError = null
    }

    override fun clearQualityDialog() {
        playbackState.qualityPickTrack = null
        playbackState.qualityError = null
    }

    override fun setQualityBusy(busy: Boolean) {
        playbackState.qualityBusy = busy
    }

    override fun setQualityError(message: String?) {
        playbackState.qualityError = message
    }

    override suspend fun search() {
        performSearch(playbackState, context)
    }

    override suspend fun loadMore() {
        loadMoreSearchResults(playbackState, context)
    }

    override suspend fun tryPlayLocal(result: NeteaseSongSearchResult): Boolean =
        tryPlayLocalMatch(result, playbackState, context, playbackState.playbackScope)

    override suspend fun playWithQuality(result: NeteaseSongSearchResult, quality: MusicQuality): Boolean =
        playSearchResultWithQuality(result, quality, playbackState, context)

    override val qualityFailedMessage: String
        get() = context.getString(DataR.string.music_panel_quality_failed)
}