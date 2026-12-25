package com.yichao.evilgodxu.screens.home.component.analysis

import android.content.Context
import com.yichao.evilgodxu.feature.player.R
import com.yichao.evilgodxu.core.data.R as DataR
import com.yichao.evilgodxu.data.music.playback.format.trackFormatCategory
import com.yichao.evilgodxu.data.music.model.MusicTrack
import kotlin.math.roundToInt

// 单格式统计；key 为标识，name 为展示名
internal data class FormatStat(
    val key: String,
    val name: String,
    val count: Int,
    val percent: Float,
)

// 格式歌单来源 key：刷新后据此重建歌单
internal fun formatSourceKey(key: String): String = "smart:FORMAT:$key"

// 按扩展名归类，取前 5 种，其余并入「其他」
internal fun analyzeLibraryFormats(context: Context, tracks: List<MusicTrack>): List<FormatStat> {
    val counts = linkedMapOf<String, Int>()
    tracks.forEach { track ->
        val key = trackFormatCategory(context, track)
        counts[key] = (counts[key] ?: 0) + 1
    }
    val total = counts.values.sum()
    if (total == 0) return emptyList()
    val sorted = counts.entries.sortedByDescending { it.value }
    val result = sorted.take(5).associate { it.key to it.value }.toMutableMap()
    val restCount = sorted.drop(5).sumOf { it.value }
    val otherName = context.getString(DataR.string.library_analysis_other)
    if (restCount > 0 && otherName !in result) {
        result[otherName] = restCount
    }
    return result.map { (name, count) ->
        // 占比保留一位小数
        FormatStat(name, name, count, (count * 1000f / total).roundToInt() / 10f)
    }
}