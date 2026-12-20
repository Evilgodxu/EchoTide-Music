package com.yichao.evilgodxu.syncplayback

import com.yichao.evilgodxu.data.music.api.MusicQuality
import com.yichao.evilgodxu.data.music.api.adaptiveCandidates
import com.yichao.evilgodxu.data.music.api.firstPlayableUrl
import com.yichao.evilgodxu.data.music.model.MusicSearchSource
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.data.music.panel.resolvePlayUrlByQuality
import com.yichao.evilgodxu.data.music.panel.searchSingleSourceCandidates
import com.yichao.evilgodxu.data.music.proxy.ProxySourceStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

// 单源搜索上限，避免某个平台慢拖住整次接管
private const val SYNC_SEARCH_TIMEOUT_MS = 6_000L

/**
 * 自有在线搜索：当前搜索源优先，同时并发查内置平台，合并后按同一套打分取最佳候选。
 */
internal suspend fun searchOnlineSyncMatch(
    proxySourceStore: ProxySourceStore,
    preferredSource: MusicSearchSource,
    query: SyncMatchQuery,
): NeteaseSongSearchResult? = coroutineScope {
    if (!query.isUsable) return@coroutineScope null
    val sources = (listOf(preferredSource) + MusicSearchSource.BUILT_IN).distinctBy { it.key }
    val candidates = sources.map { source ->
        async(Dispatchers.IO) {
            try {
                withTimeoutOrNull(SYNC_SEARCH_TIMEOUT_MS) {
                    searchSingleSourceCandidates(proxySourceStore, source, query.title, query.artist)
                } ?: emptyList()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                emptyList()
            }
        }
    }.awaitAll().flatten()
    rankOnlineSyncCandidates(candidates, query)
}

// 取可播放直链：优先无损档（Hi-Res 后回退无损），再逐档降级
internal suspend fun resolveSyncPlayUrl(
    proxySourceStore: ProxySourceStore,
    target: NeteaseSongSearchResult,
): String? = MusicQuality.LOSSLESS.adaptiveCandidates().firstPlayableUrl { quality ->
    resolvePlayUrlByQuality(proxySourceStore, target, quality)
}?.url