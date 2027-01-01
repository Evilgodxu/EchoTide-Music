package com.yichao.evilgodxu.core.data.panel

import android.content.Context
import com.yichao.evilgodxu.core.common.CrashLogManager
import com.yichao.evilgodxu.core.data.api.OnlineSearchPage
import com.yichao.evilgodxu.core.data.api.builtInSourceOf
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.proxy.ProxySourceEngine
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// 每页 20 条，滑到底再加载
private const val SEARCH_PAGE_SIZE = 20

// 代理一次拉 60 条，本地分页
private const val PROXY_FETCH_COUNT = 60

private const val MAX_PROXY_COVER_FILL = 8

// 单次加载更多最多连续翻过的空页数，避免被过滤空的页导致提前终止
private const val MAX_EMPTY_PAGE_FETCHES = 2

suspend fun performSearch(
    playbackState: MusicPlaybackState,
    context: Context,
) {
    val query = playbackState.searchQuery.trim()
    if (query.isBlank()) return
    // 取消旧搜索，避免过期响应覆盖
    playbackState.searchJob?.cancel()
    playbackState.searchLoadJob?.cancel()
    playbackState.searchJob = currentCoroutineContext()[Job] ?: return
    playbackState.isSearching = true
    playbackState.searchResults = emptyList()
    playbackState.searchPending = emptyList()
    playbackState.searchPendingFull = false
    playbackState.errorMsg = null
    // 重置分页状态，从第一页开始
    playbackState.searchPage = 0
    playbackState.hasMoreSearchResults = true
    playbackState.isLoadingMore = false
    // 切到结果视图，加载指示器可见
    playbackState.showSearchResults = true
    try {
        // 代理一次拉全量，本地按页切分
        val proxyResults = ProxySourceEngine.search(
            playbackState.proxySourceStore,
            playbackState.searchSource,
            query,
            page = 1,
            pageSize = PROXY_FETCH_COUNT,
        )
        if (proxyResults != null) {
            // 按 source+id 去重，防止列表 key 冲突
            val deduped = proxyResults.distinctBy { it.source to it.id }
            playbackState.searchResults = deduped.take(SEARCH_PAGE_SIZE)
            playbackState.searchPending = deduped.drop(SEARCH_PAGE_SIZE)
            playbackState.searchPendingFull = proxyResults.size >= PROXY_FETCH_COUNT
            playbackState.hasMoreSearchResults =
                playbackState.searchPending.isNotEmpty() || playbackState.searchPendingFull
        } else {
            // 内置平台按页请求；自定义平台仅靠代理
            val page = builtInSourceOf(playbackState.searchSource)
                ?.let {
                    try {
                        it.searchPage(query, 1, SEARCH_PAGE_SIZE)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                }
            playbackState.searchResults = page?.items.orEmpty().distinctBy { it.source to it.id }
            playbackState.hasMoreSearchResults = page?.hasMore ?: false
        }
        playbackState.searchPage = 1
        if (playbackState.searchResults.isNotEmpty()) playbackState.addSearchHistory(query)
        playbackState.showSearchResults = true
        // 代理封面逐条换取，后台渐进补齐
        if (playbackState.searchResults.isNotEmpty()) fillProxySearchCovers(playbackState, context)
    } catch (e: CancellationException) {
        // 退出搜索的取消，向上传递
        throw e
    } catch (e: Exception) {
        CrashLogManager.logException("OnlineSearch", "搜索歌曲失败", e)
        playbackState.searchResults = emptyList()
    } finally {
        // 仅当前协程复位，避免旧协程清掉新状态
        if (playbackState.searchJob == currentCoroutineContext()[Job]) {
            playbackState.isSearching = false
        }
    }
}

// 分页取结果：代理优先，失败回退内置
private suspend fun fetchSearchPage(
    playbackState: MusicPlaybackState,
    context: Context,
    query: String,
    page: Int,
): OnlineSearchPage {
    val proxyResults = ProxySourceEngine.search(
        playbackState.proxySourceStore,
        playbackState.searchSource,
        query,
        page = page,
        pageSize = SEARCH_PAGE_SIZE,
    )
    if (proxyResults != null) {
        return OnlineSearchPage(
            items = proxyResults.distinctBy { it.source to it.id },
            hasMore = proxyResults.size >= SEARCH_PAGE_SIZE,
        )
    }
    val builtInPage = builtInSourceOf(playbackState.searchSource)
        ?.let {
            try {
                it.searchPage(query, page, SEARCH_PAGE_SIZE)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
    return OnlineSearchPage(
        items = builtInPage?.items.orEmpty().distinctBy { it.source to it.id },
        hasMore = builtInPage?.hasMore ?: false,
    )
}

// 加载下一页：先消费代理缓冲，再请求
suspend fun loadMoreSearchResults(
    playbackState: MusicPlaybackState,
    context: Context,
) {
    if (playbackState.isLoadingMore || playbackState.isSearching || !playbackState.hasMoreSearchResults) return
    if (playbackState.searchResults.isEmpty()) return
    // 消费本地缓冲，避免重复请求
    if (playbackState.searchPending.isNotEmpty()) {
        // 追加前按 source+id 去重
        val existingKeys = playbackState.searchResults.map { it.source to it.id }.toMutableSet()
        val batch = playbackState.searchPending.take(SEARCH_PAGE_SIZE).filter { item ->
            existingKeys.add(item.source to item.id)
        }
        playbackState.searchResults = playbackState.searchResults + batch
        playbackState.searchPending = playbackState.searchPending.drop(SEARCH_PAGE_SIZE)
        playbackState.searchPage++
        playbackState.hasMoreSearchResults =
            playbackState.searchPending.isNotEmpty() || playbackState.searchPendingFull
        if (batch.isNotEmpty()) fillProxySearchCovers(playbackState, context)
        return
    }
    val query = playbackState.searchQuery.trim()
    if (query.isBlank()) return
    playbackState.searchLoadJob = currentCoroutineContext()[Job] ?: return
    playbackState.isLoadingMore = true
    try {
        val existingKeys = playbackState.searchResults.map { it.source to it.id }.toMutableSet()
        var nextPage = playbackState.searchPage + 1
        var pageHasMore = false
        var newItems = emptyList<NeteaseSongSearchResult>()
        var attempts = 0
        // 当页被过滤光时继续追下一页，直到拿到新增条目或平台没有更多
        while (attempts < MAX_EMPTY_PAGE_FETCHES) {
            val pageResult = fetchSearchPage(playbackState, context, query, page = nextPage)
            // 新搜索已取代则丢弃本页
            if (playbackState.searchLoadJob != currentCoroutineContext()[Job]) return
            pageHasMore = pageResult.hasMore
            newItems = pageResult.items.filter { existingKeys.add(it.source to it.id) }
            nextPage++
            attempts++
            if (newItems.isNotEmpty() || !pageHasMore) break
        }
        if (newItems.isEmpty()) {
            // 无新增条目即视为加载完毕
            playbackState.hasMoreSearchResults = false
            return
        }
        playbackState.searchResults = playbackState.searchResults + newItems
        playbackState.searchPage = nextPage - 1
        playbackState.hasMoreSearchResults = pageHasMore
        // 代理封面逐条换取，后台渐进补齐
        fillProxySearchCovers(playbackState, context)
    } catch (e: CancellationException) {
        // 新搜索导致的取消，向上传递
        throw e
    } catch (e: Exception) {
        CrashLogManager.logException("OnlineSearch", "加载更多搜索结果失败", e)
    } finally {
        playbackState.isLoadingMore = false
        playbackState.searchLoadJob = null
    }
}

// 串行补齐前 N 条封面，控制调用频率
private fun fillProxySearchCovers(playbackState: MusicPlaybackState, context: Context) {
    val pending = playbackState.searchResults
        .filter { it.coverUrl.isNullOrBlank() && !it.coverId.isNullOrBlank() }
        .take(MAX_PROXY_COVER_FILL)
    if (pending.isEmpty()) return
    playbackState.playbackScope.launch {
        pending.forEach { result ->
            val url = ProxySourceEngine.coverUrl(playbackState.proxySourceStore, result) ?: return@forEach
            withContext(Dispatchers.Main) {
                val index = playbackState.searchResults.indexOfFirst { it.id == result.id }
                if (index >= 0) {
                    val list = playbackState.searchResults.toMutableList()
                    list[index] = result.copy(coverUrl = url)
                    playbackState.searchResults = list
                }
            }
        }
    }
}
