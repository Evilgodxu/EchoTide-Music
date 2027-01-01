package com.yichao.evilgodxu.core.data.panel

import com.yichao.evilgodxu.core.common.CrashLogManager
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.proxy.ProxySourceEngine
import com.yichao.evilgodxu.core.model.MusicSearchSource
import com.yichao.evilgodxu.core.model.MusicTrack
import kotlinx.coroutines.CancellationException

// 无损升级候选：代理音源优先，失败回退内置搜索
suspend fun searchLosslessUpgradeCandidates(
    playbackState: MusicPlaybackState,
    track: MusicTrack,
    source: MusicSearchSource,
) {
    playbackState.isLosslessUpgradeSearching = true
    playbackState.losslessUpgradeCandidates = emptyList()
    playbackState.losslessUpgradeError = null
    try {
        val keyword = listOf(track.title, track.artist).filter { it.isNotBlank() }.joinToString(" ")
        val proxyResults = try {
            ProxySourceEngine.search(playbackState.proxySourceStore, source, keyword, page = 1, pageSize = 30)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val candidates = if (proxyResults.isNullOrEmpty()) {
            searchSingleSourceCandidates(playbackState.proxySourceStore, source, track.title, track.artist)
        } else proxyResults
        playbackState.losslessUpgradeCandidates = rankTrackCandidates(
            track.title,
            track.artist,
            candidates,
            track.duration,
        ).take(30)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        CrashLogManager.logException("LosslessUpgradeSearch", "搜索无损升级候选失败: 歌曲=${track.title}", e)
        playbackState.losslessUpgradeCandidates = emptyList()
    } finally {
        playbackState.isLosslessUpgradeSearching = false
    }
}
