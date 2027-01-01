package com.yichao.evilgodxu.core.data.panel

import com.yichao.evilgodxu.core.data.api.fetchPlatformLyrics
import com.yichao.evilgodxu.core.data.api.hasAnyReading
import com.yichao.evilgodxu.core.data.api.hasAnyTranslation
import com.yichao.evilgodxu.core.data.api.inheritReadings
import com.yichao.evilgodxu.core.data.api.inheritTranslations
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.proxy.ProxySourceEngine
import com.yichao.evilgodxu.core.model.LyricLine
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** 歌词候选的附加能力：逐字/行级、译文、注音 */
data class LyricsCandidateFeatures(
    val hasWordTiming: Boolean = false,
    val hasTranslation: Boolean = false,
    val hasReading: Boolean = false,
)

fun candidateLyricsKey(candidate: NeteaseSongSearchResult): String =
    "${candidate.source.key}:${candidate.id}"

fun List<LyricLine>.candidateLyricsFeatures(): LyricsCandidateFeatures =
    LyricsCandidateFeatures(
        hasWordTiming = any { it.words.isNotEmpty() },
        hasTranslation = hasAnyTranslation(),
        hasReading = hasAnyReading(),
    )

// 候选歌词短时缓存：探测标签与确认写入共用一次结果，避免重复请求
object CandidateLyricsCache {
    private const val TTL_MS = 3 * 60 * 1000L
    private const val MAX_ENTRIES = 64

    private data class Entry(val lines: List<LyricLine>, val expiresAt: Long)

    private val entries = LinkedHashMap<String, Entry>(16, 0.75f, true)

    @Synchronized
    fun get(key: String, now: Long = System.currentTimeMillis()): List<LyricLine>? {
        val entry = entries[key] ?: return null
        if (entry.expiresAt <= now) {
            entries.remove(key)
            return null
        }
        return entry.lines
    }

    @Synchronized
    fun put(key: String, lines: List<LyricLine>, now: Long = System.currentTimeMillis()) {
        entries[key] = Entry(lines, now + TTL_MS)
        while (entries.size > MAX_ENTRIES) {
            val eldest = entries.keys.firstOrNull() ?: break
            entries.remove(eldest)
        }
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }
}

// 取候选歌词：代理优先，平台补齐译文/注音；结果进缓存供标签与写入复用
suspend fun fetchCandidateLyrics(
    playbackState: MusicPlaybackState,
    candidate: NeteaseSongSearchResult,
): List<LyricLine>? {
    val key = candidateLyricsKey(candidate)
    CandidateLyricsCache.get(key)?.let { return it }
    val proxyLines = ProxySourceEngine.lyricLines(playbackState.proxySourceStore, candidate)
        ?.takeIf { it.isNotEmpty() }
    val needsPlatform = proxyLines == null || !proxyLines.hasAnyTranslation() || !proxyLines.hasAnyReading()
    val platformLines = if (needsPlatform) {
        try {
            fetchPlatformLyrics(candidate).takeIf { it.isNotEmpty() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    } else {
        null
    }
    val merged = mergeCandidateLyrics(proxyLines, platformLines)
    if (!merged.isNullOrEmpty()) CandidateLyricsCache.put(key, merged)
    return merged
}

// 合并代理与平台歌词：正文以代理为准，译文与注音互相补齐
fun mergeCandidateLyrics(
    primary: List<LyricLine>?,
    secondary: List<LyricLine>?,
): List<LyricLine>? = when {
    primary == null -> secondary
    secondary == null -> primary
    else -> inheritReadings(inheritTranslations(primary, secondary), secondary)
}

// 后台探测候选歌词能力，随结果到达逐个刷新标签；令牌变化即视为过期搜索
suspend fun probeLyricsCandidates(
    playbackState: MusicPlaybackState,
    candidates: List<NeteaseSongSearchResult>,
    token: Int,
) = coroutineScope {
    val semaphore = Semaphore(PROBE_CONCURRENCY)
    candidates.map { candidate ->
        async(Dispatchers.IO) {
            semaphore.withPermit {
                val active = withContext(Dispatchers.Main) { playbackState.lyricsCandidateProbeToken == token }
                if (!active) return@withPermit
                val lines = try {
                    fetchCandidateLyrics(playbackState, candidate)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                } ?: return@withPermit
                val features = lines.candidateLyricsFeatures()
                withContext(Dispatchers.Main) {
                    if (playbackState.lyricsCandidateProbeToken == token) {
                        playbackState.lyricsCandidateFeatures = playbackState.lyricsCandidateFeatures +
                            (candidateLyricsKey(candidate) to features)
                    }
                }
            }
        }
    }.awaitAll()
}

private const val PROBE_CONCURRENCY = 3