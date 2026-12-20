package com.yichao.evilgodxu.syncplayback

import android.os.Bundle
import kotlin.math.abs

// 外部会话原始元数据；extraLyric 来自 metadata/playback extras 或会话事件
internal data class RawExternalMetadata(
    val packageName: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val mediaId: String = "",
    val durationMs: Long = 0L,
    val extraLyric: String? = null,
)

internal data class ResolvedExternalMetadata(
    val title: String,
    val artist: String,
    val lyricLine: String?,
)

/**
 * 解析外部音乐应用暴露的当前歌词：
 * 1. 优先读取 extras / 会话事件里明确的歌词字段；
 * 2. 兼容部分应用在开启蓝牙/车载歌词后，把当前歌词写进 title、
 *    把“歌名-歌手”写进 artist 的动态歌词模式，避免把歌词误当歌名。
 */
internal class ExternalLyricResolver {

    private class PackageState {
        var lastRawTitle: String = ""
        var lastRawArtist: String = ""
        var lastDurationMs: Long = 0L
        var lastMediaId: String = ""
        var realTitle: String? = null
        var realArtist: String? = null
        var dynamicLyricMode: Boolean = false
    }

    private data class ArtistSplit(val title: String, val artist: String)

    private val states = HashMap<String, PackageState>()

    fun clear() {
        states.clear()
    }

    fun resolve(input: RawExternalMetadata): ResolvedExternalMetadata {
        val pkg = input.packageName
        val rawTitle = input.title.trim()
        val rawArtist = input.artist.trim()
        val album = input.album.trim()
        val state = states.getOrPut(pkg) { PackageState() }

        val previousRawTitle = state.lastRawTitle
        val previousRawArtist = state.lastRawArtist
        val previousTitle = state.realTitle?.takeIf { it.isNotBlank() }
            ?: previousRawTitle.takeIf { it.isNotBlank() }
        val previousArtist = state.realArtist?.takeIf { it.isNotBlank() }
            ?: previousRawArtist.takeIf { it.isNotBlank() }

        val hardIdentityChanged = isHardIdentityChanged(state, input)
        val separator = carLyricArtistSeparator(pkg)
        val artistSplit = separator?.let { splitArtistField(rawArtist, it) }
        val artistFieldConfirmsIdentity = artistSplit != null && (
            rawTitle.isBlank() ||
                rawTitle.equals(artistSplit.title, ignoreCase = true) ||
                album.equals(artistSplit.title, ignoreCase = true) ||
                previousTitle?.equals(artistSplit.title, ignoreCase = true) == true
            )
        val titleSplit = if (rawArtist.isBlank() && rawTitle.isNotBlank()) {
            separator?.let { splitArtistField(rawTitle, it) }
        } else {
            null
        }

        var resolvedTitle = rawTitle.ifBlank { artistSplit?.title ?: previousTitle.orEmpty() }
        var resolvedArtist = rawArtist.ifBlank { artistSplit?.artist ?: previousArtist.orEmpty() }
        var lyricLine = sanitizeExternalLyricLine(input.extraLyric)

        when {
            titleSplit != null && rawTitle != titleSplit.title -> {
                // 少数应用把“歌名 - 歌手”放在 title，artist 为空
                resolvedTitle = titleSplit.title
                resolvedArtist = titleSplit.artist
                state.dynamicLyricMode = false
                state.realTitle = resolvedTitle
                state.realArtist = resolvedArtist
            }

            artistFieldConfirmsIdentity -> {
                resolvedTitle = artistSplit.title
                resolvedArtist = artistSplit.artist
                val rawTitleIsIdentity = rawTitle.isBlank() ||
                    rawTitle.equals(resolvedTitle, ignoreCase = true) ||
                    rawTitle.equals(resolvedArtist, ignoreCase = true)
                if (rawTitleIsIdentity) {
                    state.dynamicLyricMode = false
                    state.realTitle = null
                    state.realArtist = null
                } else {
                    state.dynamicLyricMode = true
                    state.realTitle = resolvedTitle
                    state.realArtist = resolvedArtist
                    if (lyricLine == null) lyricLine = sanitizeExternalLyricLine(rawTitle)
                }
            }

            hardIdentityChanged -> {
                // 时长/媒体 ID 明显变化视为切歌；若仍处于动态歌词模式，保留解析出的真实歌名
                val wasDynamic = state.dynamicLyricMode
                if (wasDynamic && !rawTitle.equals(state.realTitle, ignoreCase = true)) {
                    // 切歌后的第一帧若仍是“歌词 + 歌名-歌手”，无法可靠还原时按普通元数据处理
                    state.dynamicLyricMode = false
                    state.realTitle = null
                    state.realArtist = null
                }
                if (!wasDynamic) {
                    resolvedTitle = rawTitle
                    resolvedArtist = rawArtist
                }
            }

            state.dynamicLyricMode -> {
                val realTitle = state.realTitle ?: previousTitle ?: rawTitle
                val realArtist = state.realArtist ?: previousArtist.orEmpty()
                val rawTitleIsIdentity = rawTitle.isBlank() ||
                    rawTitle.equals(realTitle, ignoreCase = true) ||
                    rawTitle.equals(realArtist, ignoreCase = true)
                if (rawTitleIsIdentity) {
                    // 退出动态歌词模式，恢复普通标题
                    state.dynamicLyricMode = false
                    state.realTitle = null
                    state.realArtist = null
                    resolvedTitle = rawTitle
                    resolvedArtist = rawArtist
                } else {
                    resolvedTitle = realTitle
                    resolvedArtist = realArtist
                    if (lyricLine == null) lyricLine = sanitizeExternalLyricLine(rawTitle)
                }
            }

            lyricLine == null && canEnterDynamicLyricMode(
                rawTitle, rawArtist, previousRawTitle, previousRawArtist,
                input.durationMs, state.lastDurationMs, previousTitle,
            ) -> {
                val realTitle = previousTitle ?: rawTitle
                val realArtist = previousArtist ?: rawArtist
                state.dynamicLyricMode = true
                state.realTitle = realTitle
                state.realArtist = realArtist
                resolvedTitle = realTitle
                resolvedArtist = realArtist
                lyricLine = sanitizeExternalLyricLine(rawTitle)
            }
        }

        if (lyricLine != null &&
            (lyricLine.equals(resolvedTitle, ignoreCase = true) ||
                lyricLine.equals(resolvedArtist, ignoreCase = true))
        ) {
            lyricLine = null
        }

        state.lastRawTitle = rawTitle
        state.lastRawArtist = rawArtist
        if (input.durationMs > 0L) state.lastDurationMs = input.durationMs
        if (input.mediaId.isNotBlank()) state.lastMediaId = input.mediaId

        return ResolvedExternalMetadata(
            title = resolvedTitle.ifBlank { rawTitle },
            artist = resolvedArtist,
            lyricLine = lyricLine,
        )
    }

    private fun isHardIdentityChanged(state: PackageState, input: RawExternalMetadata): Boolean {
        val durationChanged = input.durationMs > 0L &&
            state.lastDurationMs > 0L &&
            abs(input.durationMs - state.lastDurationMs) > 1_000L
        val mediaIdChanged = input.mediaId.isNotBlank() &&
            state.lastMediaId.isNotBlank() &&
            input.mediaId != state.lastMediaId
        return durationChanged || mediaIdChanged
    }

    private fun canEnterDynamicLyricMode(
        rawTitle: String,
        rawArtist: String,
        previousRawTitle: String,
        previousRawArtist: String,
        durationMs: Long,
        previousDurationMs: Long,
        previousTitle: String?,
    ): Boolean {
        if (rawTitle.isBlank() || previousRawTitle.isBlank()) return false
        if (rawTitle == previousRawTitle) return false
        if (rawArtist != previousRawArtist) return false
        val stableDuration = durationMs > 0L &&
            previousDurationMs > 0L &&
            abs(durationMs - previousDurationMs) <= 1_000L
        val artistCarriesTitle = previousTitle != null &&
            previousTitle.isNotBlank() &&
            rawArtist.contains(previousTitle, ignoreCase = true)
        return stableDuration || artistCarriesTitle
    }

    // 各主流音乐应用在车载/蓝牙歌词模式下把“歌名-歌手”写入 artist 时的分隔符
    private fun carLyricArtistSeparator(packageName: String): String? = when (packageName) {
        "com.netease.cloudmusic" -> " - "
        "com.tencent.qqmusic", "com.miui.player", "com.kugou.android", "cn.kuwo.player" -> "-"
        else -> null
    }

    private fun splitArtistField(value: String, separator: String): ArtistSplit? {
        val index = value.indexOf(separator)
        if (index <= 0) return null
        val left = value.substring(0, index).trim()
        val right = value.substring(index + separator.length).trim()
        if (left.isBlank() || right.isBlank()) return null
        return ArtistSplit(title = left, artist = right)
    }
}

// 从 Bundle 中提取明确的歌词字段；只扫描 key 名含 lyric/歌词 的项，避免误读控制文案
internal fun extractLyricLineFromBundle(bundle: Bundle?): String? {
    if (bundle == null) return null
    val keys = runCatching { bundle.keySet() }.getOrNull() ?: return null
    for (key in keys) {
        val normalized = key.lowercase()
        if (!normalized.contains("lyric") && !key.contains("歌词")) continue
        if (normalized.contains("token") || normalized.contains("enable") ||
            normalized.contains("show") || normalized.contains("style")
        ) {
            continue
        }
        val text = runCatching { bundle.getCharSequence(key) }.getOrNull()
            ?.toString()
            ?.let(::sanitizeExternalLyricLine)
        if (text != null) return text
    }
    return null
}

internal fun sanitizeExternalLyricLine(raw: String?): String? {
    if (raw.isNullOrBlank()) return null
    val firstLine = raw.lineSequence()
        .map { it.trim() }
        .firstOrNull { it.isNotEmpty() }
        ?: return null
    val stripped = firstLine
        .replace(Regex("^\\[[0-9]{1,2}:[0-9]{2}(?:[.:][0-9]{1,3})?]\\s*"), "")
        .trim()
    if (stripped.isBlank() || stripped.length > 160) return null
    return stripped
}