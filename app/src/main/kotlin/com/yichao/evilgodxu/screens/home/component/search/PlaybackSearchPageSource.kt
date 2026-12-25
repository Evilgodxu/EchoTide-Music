package com.yichao.evilgodxu.screens.home.component.search

import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.ui.component.observeSnapshot
import kotlinx.coroutines.flow.Flow

// 搜索面板已改 StateFlow，经 observeSnapshot 转成数据流供 ViewModel 消费
internal class PlaybackSearchPageSource(
    private val playbackState: MusicPlaybackState,
) : SearchPageSource {

    override fun snapshot(): SearchPageUiState = SearchPageUiState(
        hasSearchContent = playbackState.searchQuery.isNotBlank() ||
            playbackState.searchResults.isNotEmpty() ||
            playbackState.showSearchResults,
        returnToPlayerRequested = playbackState.returnToPlayerRequested,
    )

    override fun observe(): Flow<SearchPageUiState> =
        observeSnapshot(playbackState.stateFlow, playbackState.searchPanelState) { snapshot() }

    override fun clearSearchResults() {
        playbackState.searchPanel.clearSearchResults()
    }

    override fun setSearchResultsVisible(visible: Boolean) {
        playbackState.setSearchResultsVisible(visible)
    }

    override fun clearError() {
        playbackState.setErrorMsg(null)
    }

    override fun clearReturnToPlayerRequest() {
        playbackState.returnToPlayerRequested = false
    }
}