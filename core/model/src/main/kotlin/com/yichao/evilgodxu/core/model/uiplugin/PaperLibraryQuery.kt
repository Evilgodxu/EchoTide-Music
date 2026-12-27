package com.yichao.evilgodxu.core.model.uiplugin

import com.yichao.evilgodxu.core.model.MusicTrack

private val LOSSLESS_FORMATS = setOf(
    "FLAC", "ALAC", "WAV", "APE", "AIFF", "AIF", "DSD", "DSF", "DFF", "TAK", "WV",
)

/**
 * 插件音质徽标展示档位文案（标准/较高/极高/无损/Hi-Res），未知编码返回空串由布局保留占位。
 */
fun paperQualityBadge(format: String?, sampleRate: Int?, bitDepth: Int?, bitrate: Int?): String {
    val f = format?.trim()?.uppercase().orEmpty().removePrefix(".")
    if (f.isEmpty()) return ""
    if (f in LOSSLESS_FORMATS || f.startsWith("PCM") || f.startsWith("WAV")) {
        val hiRes = (bitDepth != null && bitDepth >= 24) || (sampleRate != null && sampleRate >= 96000)
        return if (hiRes) "Hi-Res" else "无损"
    }
    val bps = when {
        bitrate == null || bitrate <= 0 -> null
        bitrate < 10_000 -> bitrate * 1000L
        else -> bitrate.toLong()
    }
    return when {
        bps == null -> "标准"
        bps >= 300_000L -> "极高"
        bps >= 180_000L -> "较高"
        else -> "标准"
    }
}

fun paperTrackSortLabel(sortKey: String): String = when (sortKey) {
    "title" -> "标题"
    "artist" -> "歌手"
    "album" -> "专辑"
    "duration" -> "时长"
    else -> "默认"
}

/** 全部曲目页的关键词过滤与排序；default 保留来源原曲序（排序方向只对非 default 字段生效）。 */
fun filterAndSortPaperTracks(
    tracks: List<MusicTrack>,
    query: String,
    sortKey: String,
    sortDescending: Boolean,
): List<MusicTrack> {
    val q = query.trim()
    val filtered = if (q.isEmpty()) {
        tracks
    } else {
        tracks.filter {
            it.title.contains(q, ignoreCase = true) ||
                it.artist.contains(q, ignoreCase = true) ||
                it.albumName.contains(q, ignoreCase = true)
        }
    }
    val base: Comparator<MusicTrack> = when (sortKey) {
        "title" -> compareBy { it.title.lowercase() }
        "artist" -> compareBy({ it.artist.lowercase() }, { it.title.lowercase() })
        "album" -> compareBy({ it.albumName.lowercase() }, { it.title.lowercase() })
        "duration" -> compareBy { it.duration }
        else -> return filtered
    }
    return filtered.sortedWith(if (sortDescending) base.reversed() else base)
}
