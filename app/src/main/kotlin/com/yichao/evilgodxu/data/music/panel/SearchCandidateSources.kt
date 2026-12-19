package com.yichao.evilgodxu.data.music.panel

import com.yichao.evilgodxu.data.music.model.MusicSearchSource
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.data.music.proxy.ProxySourceEngine
import com.yichao.evilgodxu.data.music.proxy.ProxySourceStore
import java.text.Normalizer
import kotlin.math.abs

// 单来源查询候选，失败返回空；自定义平台也走代理音源
private suspend fun searchSourceCandidates(
    sourceStore: ProxySourceStore,
    source: MusicSearchSource,
    query: String,
    limit: Int = 10,
): List<NeteaseSongSearchResult> =
    runCatching { ProxySourceEngine.searchPlatform(sourceStore, source, query, page = 1, pageSize = limit).take(limit) }
        .getOrDefault(emptyList())

// 标题与歌手各取前 10，合并去重
internal suspend fun searchSingleSourceCandidates(
    sourceStore: ProxySourceStore,
    source: MusicSearchSource,
    title: String,
    artist: String,
): List<NeteaseSongSearchResult> {
    val combined = listOf(title, artist).filter { it.isNotBlank() }.joinToString(" ")
    val occupied = if (combined.isBlank()) emptyList() else searchSourceCandidates(sourceStore, source, combined)
    val titleOnly = if (title.isBlank()) emptyList() else searchSourceCandidates(sourceStore, source, title)
    return mergeCandidates(occupied, titleOnly)
}

/** 按来源+id 去重，重复 key 会崩 LazyRow */
internal fun mergeCandidates(
    primary: List<NeteaseSongSearchResult>,
    secondary: List<NeteaseSongSearchResult>,
): List<NeteaseSongSearchResult> =
    (primary + secondary).distinctBy { it.source to it.id }

// 相关度排序并丢弃标题对不上的条目：标题精确匹配 > 标题包含 > 版本近似
internal fun rankTrackCandidates(
    title: String,
    artist: String,
    results: List<NeteaseSongSearchResult>,
    durationMs: Long = 0L,
): List<NeteaseSongSearchResult> {
    val scored = results.mapIndexedNotNull { index, result ->
        trackCandidateScore(title, artist, durationMs, result)?.let { score -> Triple(score, index, result) }
    }
    return scored
        .sortedWith(compareByDescending<Triple<Int, Int, NeteaseSongSearchResult>> { it.first }.thenBy { it.second })
        .map { it.third }
        .distinctBy { it.source to it.id }
}

// 单条候选相关度；标题对不上返回 null，分数越高越靠前
internal fun trackCandidateScore(
    title: String,
    artist: String,
    durationMs: Long,
    result: NeteaseSongSearchResult,
): Int? {
    val titleScore = titleMatchScore(titleVariants(title), titleVariants(result.title)) ?: return null
    var score = titleScore
    val targetHasVersion = hasVersionMarker(title)
    val resultHasVersion = hasVersionMarker(result.title)
    if (resultHasVersion && !targetHasVersion) score -= VERSION_PENALTY
    if (targetHasVersion && !resultHasVersion) score -= VERSION_PENALTY / 2
    score += artistAdjustment(artist, result.artist)
    score += durationAdjustment(durationMs, result.duration)
    return score
}

// 候选与原曲是否同一首：标题匹配且歌手部分一致（本地单个歌手可对上候选的多歌手），任一方缺歌手时按可判定部分处理
internal fun sameSongIdentity(
    referenceTitle: String,
    referenceArtist: String,
    candidate: NeteaseSongSearchResult,
): Boolean {
    if (!titleMatchesTrack(referenceTitle, candidate.title)) return false
    val referenceTokens = artistTokens(referenceArtist)
    if (referenceTokens.isEmpty()) return true
    val candidateTokens = artistTokens(candidate.artist)
    if (candidateTokens.isEmpty()) return false
    return artistTokensMatch(referenceTokens, candidateTokens)
}

internal fun titleMatchesTrack(targetTitle: String, candidateTitle: String): Boolean =
    titleMatchScore(titleVariants(targetTitle), titleVariants(candidateTitle)) != null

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

// 展示用标题的不同写法：原文、去括号版本、按连接符拆出的各段，统一归一化
internal fun titleVariants(raw: String): List<String> {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return emptyList()
    val withoutBrackets = stripBrackets(trimmed).trim()
    val parts = mutableListOf(trimmed)
    if (withoutBrackets.isNotEmpty() && withoutBrackets != trimmed) parts += withoutBrackets
    parts.toList().forEach { text ->
        val dashParts = text.split(TITLE_DASH_PATTERN).map { it.trim() }.filter { it.isNotEmpty() }
        if (dashParts.size > 1) parts += dashParts
    }
    return parts.map { normalizeTitle(it) }.filter { it.isNotEmpty() }.distinct()
}

// 去括号内容：歌名后的 (Live)、（伴奏）、【剧场版】等版本/备注信息
private fun stripBrackets(raw: String): String = BRACKET_GROUP_PATTERN.replace(raw, " ").trim()

// 版本标记只看括号内或连接符后的附注，避免把 Live Forever 这类正标题误判成现场版
private fun hasVersionMarker(title: String): Boolean {
    val suffixText = buildString {
        BRACKET_GROUP_PATTERN.findAll(title).forEach { append(it.groupValues[1]).append(' ') }
        TITLE_DASH_PATTERN.find(title)?.let { match ->
            append(match.value.replace(Regex("^\\s*[-–—]\\s*"), ""))
        }
    }.lowercase()
    if (suffixText.isBlank()) return false
    return CJK_VERSION_MARKERS.any { suffixText.contains(it) } ||
        LATIN_VERSION_MARKER_PATTERN.containsMatchIn(suffixText)
}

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

internal fun normalizeTitle(value: String): String {
    val normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase()
    return normalized.replace(NON_WORD_PATTERN, "").trim()
}

private const val TITLE_EXACT_SCORE = 1000
private const val TITLE_CONTAINS_SCORE = 760
private const val CONTAIN_LENGTH_PENALTY = 8
private const val MIN_CONTAIN_TITLE_LENGTH = 2
private const val MIN_CONTAIN_TITLE_RATIO = 0.55f
private const val VERSION_PENALTY = 240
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

private val CJK_VERSION_MARKERS = listOf(
    "深情版", "女声版", "男声版", "童声", "翻唱", "现场", "弹唱", "伴奏",
    "演唱会", "钢琴", "吉他", "纯音乐", "dj版", "live版", "重唱", "片段", "纯享",
)

private val LATIN_VERSION_MARKER_PATTERN =
    Regex("""\b(live|remix|cover|acoustic|instrumental|karaoke|sped\s*up|slowed|nightcore|8d|dj|version|ver\.?|edit)\b""")