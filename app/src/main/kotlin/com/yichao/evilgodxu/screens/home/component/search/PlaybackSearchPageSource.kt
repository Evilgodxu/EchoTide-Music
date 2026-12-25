package com.yichao.evilgodxu.screens.home.component.search

import androidx.compose.runtime.snapshotFlow
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import kotlinx.coroutines.flow.Flow

// 播放状态里的搜索页字段是 Compose 快照态，借 snapshotFlow 转成数据流供 ViewModel 消费
internal class PlaybackSearchPageSource(
    private val playbackState: MusicPlaybackState,
) : SearchPageSource {

    override fun snapshot(): SearchPageUiState = SearchPageUiState(
        hasSearchContent = playbackState.searchQuery.isNotBlank() ||
            playbackState.searchResults.isNotEmpty() ||
            playbackState.showSearchResults,
        returnToPlayerRequested = playbackState.returnToPlayerRequested,
    )

    override fun observe(): Flow<SearchPageUiState> = snapshotFlow { snapshot() }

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