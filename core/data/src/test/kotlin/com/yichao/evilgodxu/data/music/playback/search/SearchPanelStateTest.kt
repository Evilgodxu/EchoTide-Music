package com.yichao.evilgodxu.data.music.playback.search
import com.yichao.evilgodxu.data.music.api.MusicQuality
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 搜索结果起播后的收尾：清结果、关音质框、请求回播放页 */
class SearchPanelStateTest {

    private fun song(id: Long) = NeteaseSongSearchResult(
        id = id,
        title = "曲目$id",
        artist = "歌手",
        coverUrl = null,
    )

    @Test
    fun `字段写入变化才推进状态流，相同值不重复通知`() {
        val state = SearchPanelState()
        val initial = state.state.value

        state.searchQuery = "晴天"
        val afterWrite = state.state.value
        assertEquals(initial + 1, afterWrite)

        state.searchQuery = "晴天"
        assertEquals(afterWrite, state.state.value)
    }

    @Test
    fun `在线起播就绪后清空搜索结果并请求回播放页`() {
        val state = SearchPanelState()
        state.searchQuery = "晴天"
        state.searchResults = listOf(song(1L))
        state.showSearchResults = true
        state.closeSearchResultsOnReady = true
        state.pendingQualityPlayTrackId = 1L
        state.qualityPickTrack = song(1L)
        state.qualityBusy = true

        state.onPlaybackReady()

        assertTrue(state.returnToPlayerRequested)
        assertTrue(state.searchResults.isEmpty())
        assertFalse(state.showSearchResults)
        assertEquals("", state.searchQuery)
        assertNull(state.qualityPickTrack)
        assertFalse(state.qualityBusy)
    }

    @Test
    fun `非在线起播的就绪不请求回播放页`() {
        val state = SearchPanelState()
        state.searchQuery = "晴天"
        state.showSearchResults = true

        state.onPlaybackReady()

        assertFalse(state.returnToPlayerRequested)
        assertTrue(state.showSearchResults)
    }

    @Test
    fun `播放中断撤销待生效的回页请求`() {
        val state = SearchPanelState()
        state.closeSearchResultsOnReady = true
        state.pendingSearchResults = listOf(song(2L))
        state.returnToPlayerRequested = true

        state.onPlaybackAborted()

        assertFalse(state.returnToPlayerRequested)
        assertFalse(state.closeSearchResultsOnReady)
        assertTrue(state.pendingSearchResults.isEmpty())
    }

    @Test
    fun `试播就绪后清空续档上下文`() {
        val state = SearchPanelState()
        state.qualityPickTrack = song(1L)
        state.pendingQualityPlayTrackId = 1L
        state.qualityAttempt = OnlineQualityAttempt(song(1L), listOf(MusicQuality.HIGH))

        state.onPlaybackReady()

        assertNull(state.qualityAttempt)
    }

    @Test
    fun `搜索上下文复位清空查询、结果与分页缓冲`() {
        val state = SearchPanelState()
        state.searchQuery = "晴天"
        state.searchResults = listOf(song(1L))
        state.searchPending = listOf(song(2L))
        state.searchPendingFull = true
        state.showSearchResults = true

        state.clearSearchResults()

        assertEquals("", state.searchQuery)
        assertTrue(state.searchResults.isEmpty())
        assertTrue(state.searchPending.isEmpty())
        assertFalse(state.searchPendingFull)
        assertFalse(state.showSearchResults)
    }

    @Test
    fun `播放中断同时清空待内嵌的封面与歌词任务`() {
        val state = SearchPanelState()
        state.qualityAttempt = OnlineQualityAttempt(song(1L), listOf(MusicQuality.HIGH))
        state.qualityCoverJob = CompletableDeferred()
        state.qualityLyricsJob = CompletableDeferred()

        state.onPlaybackAborted()

        assertNull(state.qualityAttempt)
        assertNull(state.qualityCoverJob)
        assertNull(state.qualityLyricsJob)
    }

    @Test
    fun `试播失败清空续档上下文并保留对话框`() {
        val state = SearchPanelState()
        state.qualityPickTrack = song(1L)
        state.pendingQualityPlayTrackId = 1L
        state.qualityAttempt = OnlineQualityAttempt(song(1L), listOf(MusicQuality.HIGH))

        val failedTrackId = state.onPlaybackFailed("音质不可用")

        assertEquals(1L, failedTrackId)
        assertNull(state.qualityAttempt)
        assertEquals("音质不可用", state.qualityError)
        assertEquals(song(1L), state.qualityPickTrack)
    }
}
