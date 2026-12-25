package com.yichao.evilgodxu.data.music.panel

import com.yichao.evilgodxu.data.music.model.MusicSearchSource
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.data.music.proxy.ProxySourceEngine
import com.yichao.evilgodxu.log.CrashLogManager

// 无损升级候选：代理音源优先，失败回退内置搜索
internal suspend fun searchLosslessUpgradeCandidates(
    playbackState: MusicPlaybackState,
    track: MusicTrack,
    source: MusicSearchSource,
) {
    playbackState.isLosslessUpgradeSearching = true
    playbackState.losslessUpgradeCandidates = emptyList()
    playbackState.losslessUpgradeError = null
    try {
        val keyword = listOf(track.title, track.artist).filter { it.isNotBlank() }.joinToString(" ")
        val proxyResults = runCatching {
            ProxySourceEngine.search(playbackState.proxySourceStore, source, keyword, page = 1, pageSize = 30)
        }.getOrNull()
        val candidates = if (proxyResults.isNullOrEmpty()) {
            searchSingleSourceCandidates(playbackState.proxySourceStore, source, track.title, track.artist)
        } else proxyResults
        playbackState.losslessUpgradeCandidates = rankTrackCandidates(
            track.title,
            track.artist,
            candidates,
            track.duration,
        ).take(30)
    } catch (e: Exception) {
        CrashLogManager.logException("LosslessUpgradeSearch", "搜索无损升级候选失败: 歌曲=${track.title}", e)
        playbackState.losslessUpgradeCandidates = emptyList()
    } finally {
        playbackState.isLosslessUpgradeSearching = false
    }
}
