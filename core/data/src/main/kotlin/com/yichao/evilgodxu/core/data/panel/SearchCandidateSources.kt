package com.yichao.evilgodxu.core.data.panel

import com.yichao.evilgodxu.core.data.api.coreTitleOf
import com.yichao.evilgodxu.core.data.api.stripTrailingVersionMarker
import com.yichao.evilgodxu.core.data.api.versionKindsOf
import com.yichao.evilgodxu.core.data.api.versionSearchTerms
import com.yichao.evilgodxu.core.data.proxy.ProxySourceEngine
import com.yichao.evilgodxu.core.data.proxy.ProxySourceStore
import com.yichao.evilgodxu.core.model.MusicSearchSource
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult
import java.text.Normalizer
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

// 单来源查询候选，失败返回空；自定义平台也走代理音源
private suspend fun searchSourceCandidates(
    sourceStore: ProxySourceStore,
    source: MusicSearchSource,
    query: String,
    limit: Int = CANDIDATE_QUERY_LIMIT,
): List<NeteaseSongSearchResult> =
    try {
        ProxySourceEngine.searchPlatform(sourceStore, source, query, page = 1, pageSize = limit).take(limit)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }

// 基础查询并行执行；带版本标记的曲目追加「核心歌名 + 版本词」查询，避免混音/翻唱版本被原版挤出候选池
suspend fun searchSingleSourceCandidates(
    sourceStore: ProxySourceStore,
    source: MusicSearchSource,
    title: String,
    artist: String,
): List<NeteaseSongSearchResult> {
    val queries = candidateQueries(title, artist)
    if (queries.isEmpty()) return emptyList()
    val batches = coroutineScope {
        queries.map { query -> async { searchSourceCandidates(sourceStore, source, query) } }.awaitAll()
    }
    return batches.fold(emptyList()) { merged, batch -> mergeCandidates(merged, batch) }
}

// 标题与歌手合写、仅标题；有版本标记时补一路核心歌名 + 版本词（带上歌手）
fun candidateQueries(title: String, artist: String): List<String> {
    val queries = mutableListOf<String>()
    val combined = listOf(title, artist).filter { it.isNotBlank() }.joinToString(" ")
    if (combined.isNotBlank()) queries += combined
    if (title.isNotBlank()) queries += title
    val versionTerms = versionSearchTerms(title)
    if (versionTerms.isNotEmpty()) {
        val core = coreTitleOf(title).ifBlank { title }
        queries += listOf(core, versionTerms.joinToString(" "), artist)
            .filter { it.isNotBlank() }
            .joinToString(" ")
    }
    return queries.filter { it.isNotBlank() }.distinct()
}

/** 按来源+id 去重，重复 key 会崩 LazyRow */
fun mergeCandidates(
    primary: List<NeteaseSongSearchResult>,
    secondary: List<NeteaseSongSearchResult>,
): List<NeteaseSongSearchResult> =
    (primary + secondary).distinctBy { it.source to it.id }

// 相关度排序：标题精确匹配 > 标题包含 > 版本近似；严格标题都不命中时保留宽松候选供手动挑选
fun rankTrackCandidates(
    title: String,
    artist: String,
    results: List<NeteaseSongSearchResult>,
    durationMs: Long = 0L,
): List<NeteaseSongSearchResult> {
    val scored = results.mapIndexedNotNull { index, result ->
        trackCandidateScore(title, artist, durationMs, result)?.let { score -> Triple(score, index, result) }
    }
    // 过短标题不进入宽松兜底，避免单字把整页无关结果放进来
    if (scored.isNotEmpty() || title.trim().length < MIN_CONTAIN_TITLE_LENGTH) {
        return scored
            .sortedWith(compareByDescending<Triple<Int, Int, NeteaseSongSearchResult>> { it.first }.thenBy { it.second })
            .map { it.third }
            .distinctBy { it.source to it.id }
    }
    return results.mapIndexed { index, result ->
        Triple(looseCandidateScore(title, artist, durationMs, result), index, result)
    }.sortedWith(compareByDescending<Triple<Int, Int, NeteaseSongSearchResult>> { it.first }.thenBy { it.second })
        .map { it.third }
        .distinctBy { it.source to it.id }
}

// 单条候选相关度；标题对不上返回 null，分数越高越靠前
fun trackCandidateScore(
    title: String,
    artist: String,
    durationMs: Long,
    result: NeteaseSongSearchResult,
): Int? {
    val titleScore = titleMatchScore(titleVariants(title), titleVariants(result.title)) ?: return null
    var score = titleScore
    score += versionAdjustment(title, result.title)
    score += artistAdjustment(artist, result.artist)
    score += durationAdjustment(durationMs, result.duration)
    return score
}

// 宽松候选只按歌手、时长与版本接近程度排序
private fun looseCandidateScore(
    title: String,
    artist: String,
    durationMs: Long,
    result: NeteaseSongSearchResult,
): Int {
    var score = artistAdjustment(artist, result.artist) + durationAdjustment(durationMs, result.duration)
    val wantedVersions = versionKindsOf(title)
    if (wantedVersions.isNotEmpty() && versionKindsOf(result.title).any { it in wantedVersions }) {
        score += VERSION_MATCH_BONUS
    }
    return score
}

// 目标带版本标记时同类加分、异类扣分；目标不带时仍降权带版本标记的候选
private fun versionAdjustment(targetTitle: String, resultTitle: String): Int {
    val targetVersions = versionKindsOf(targetTitle)
    val resultVersions = versionKindsOf(resultTitle)
    return when {
        targetVersions.isEmpty() -> if (resultVersions.isEmpty()) 0 else -VERSION_PENALTY
        resultVersions.any { it in targetVersions } -> VERSION_MATCH_BONUS
        else -> -VERSION_PENALTY
    }
}

// 标题在去掉括号版本后缀、拆出「歌手 - 歌名」各段后两两比较，取最高分
private fun titleMatchScore(targets: List<String>, results: List<String>): Int? {
    if (targets.isEmpty() || results.isEmpty()) return null
    var best: Int? = null
    for (target in targets) {
        for (result in results) {
            val score = singleTitleScore(target, result) ?: continue
            if (best == null || score > best) best = score
        }
    }
    return best
}

private fun singleTitleScore(target: String, result: String): Int? {
    if (target.isEmpty() || result.isEmpty()) return null
    if (result == target) return TITLE_EXACT_SCORE
    val shorter = minOf(target.length, result.length)
    val longer = maxOf(target.length, result.length)
    val contains = result.contains(target) || target.contains(result)
    if (!contains) return null
    // 过短的标题只接受精确命中，避免单字/缩写把无关曲目全放进来
    if (shorter < MIN_CONTAIN_TITLE_LENGTH) return null
    if (shorter.toFloat() / longer.toFloat() < MIN_CONTAIN_TITLE_RATIO) return null
    return TITLE_CONTAINS_SCORE - (longer - shorter) * CONTAIN_LENGTH_PENALTY
}

// 展示用标题的不同写法：原文、去括号版本、按连接符拆出的各段、去掉尾部版本词的核心标题
fun titleVariants(raw: String): List<String> {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return emptyList()
    val withoutBrackets = stripBrackets(trimmed).trim()
    val parts = mutableListOf(trimmed)
    if (withoutBrackets.isNotEmpty() && withoutBrackets != trimmed) parts += withoutBrackets
    parts.toList().forEach { text ->
        val dashParts = text.split(TITLE_DASH_PATTERN).map { it.trim() }.filter { it.isNotEmpty() }
        if (dashParts.size > 1) parts += dashParts
    }
    return parts.flatMap { part ->
        listOf(normalizeTitle(part), normalizeTitle(stripTrailingVersionMarker(part)))
    }.filter { it.isNotEmpty() }.distinct()
}

// 去括号内容：歌名后的 (Live)、（伴奏）、【剧场版】等版本/备注信息
private fun stripBrackets(raw: String): String = BRACKET_GROUP_PATTERN.replace(raw, " ").trim()

private fun artistAdjustment(targetArtist: String, resultArtist: String): Int {
    val targetTokens = artistTokens(targetArtist)
    if (targetTokens.isEmpty()) return 0
    val resultTokens = artistTokens(resultArtist)
    if (resultTokens.isEmpty()) return 0
    return if (artistTokensMatch(targetTokens, resultTokens)) ARTIST_MATCH_BONUS else -ARTIST_MISMATCH_PENALTY
}

private fun artistTokensMatch(target: List<String>, result: List<String>): Boolean =
    target.any { targetToken ->
        result.any { resultToken ->
            targetToken == resultToken ||
                (minOf(targetToken.length, resultToken.length) >= MIN_ARTIST_TOKEN_LENGTH &&
                    (targetToken.contains(resultToken) || resultToken.contains(targetToken)))
        }
    }

private fun artistTokens(artist: String): List<String> =
    artist.split(ARTIST_SPLIT_PATTERN)
        .map { normalizeTitle(it) }
        .filter { it.isNotEmpty() && it !in ARTIST_STOP_WORDS }
        .distinct()

private fun durationAdjustment(trackMs: Long, resultMs: Long): Int {
    if (trackMs <= 0L || resultMs <= 0L) return 0
    val diff = abs(trackMs - resultMs)
    return when {
        diff <= DURATION_CLOSE_MS -> DURATION_CLOSE_BONUS
        diff <= DURATION_NEAR_MS -> DURATION_NEAR_BONUS
        diff > DURATION_FAR_MS -> -DURATION_FAR_PENALTY
        else -> 0
    }
}

fun normalizeTitle(value: String): String {
    val normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase()
    return normalized.replace(NON_WORD_PATTERN, "").trim()
}

private const val CANDIDATE_QUERY_LIMIT = 20
private const val TITLE_EXACT_SCORE = 1000
private const val TITLE_CONTAINS_SCORE = 760
private const val CONTAIN_LENGTH_PENALTY = 8
private const val MIN_CONTAIN_TITLE_LENGTH = 2
private const val MIN_CONTAIN_TITLE_RATIO = 0.55f
private const val VERSION_PENALTY = 240
private const val VERSION_MATCH_BONUS = 120
private const val ARTIST_MATCH_BONUS = 60
private const val ARTIST_MISMATCH_PENALTY = 30
private const val MIN_ARTIST_TOKEN_LENGTH = 2
private const val DURATION_CLOSE_MS = 3_000L
private const val DURATION_NEAR_MS = 10_000L
private const val DURATION_FAR_MS = 60_000L
private const val DURATION_CLOSE_BONUS = 80
private const val DURATION_NEAR_BONUS = 30
private const val DURATION_FAR_PENALTY = 120

private val NON_WORD_PATTERN = Regex("[^\\p{L}\\p{N}]+")
private val BRACKET_GROUP_PATTERN = Regex("""[\(（\[【{]([^\)）\]】}]*)[\)）\]】}]""")
private val TITLE_DASH_PATTERN = Regex("""\s+[-–—]\s+""")
private val ARTIST_SPLIT_PATTERN = Regex("""[/、,，&;；\s]+|\s+(?:feat\.?|ft\.?|with|x)\s+""")
private val ARTIST_STOP_WORDS = setOf("feat", "ft", "with", "and", "x")