package com.yichao.evilgodxu.data.music.playback.core

/** 时间线循环方式，只表达列表推进语义 */
internal enum class TimelineRepeatMode {
    OFF,
    ALL,
    ONE,
}

/**
 * 时间线上的一个播放项：身份、来源与裁剪范围都参与定位，任一不同即视为不同项。
 * 顺序已由队列层确定（随机模式的顺序在进入时间线前展开），时间线不再二次洗牌。
 */
internal data class TimelineEntry(
    val mediaId: String,
    val sourceKey: String,
    val clipStartMs: Long? = null,
    val clipEndMs: Long? = null,
) {
    /** 过渡参数按此键缓存：换源或改裁剪区间都必须重新准备，不能沿用同 id 的旧参数 */
    val entryKey: String
        get() = "$mediaId|$sourceKey|${clipStartMs ?: 0L}-${clipEndMs ?: -1L}"
}

/** 自然播完后的推进结果 */
internal sealed interface NaturalAdvance {
    /** 留在同一项（单曲循环）：参数不变，重新起播同一项 */
    data class Stay(val index: Int) : NaturalAdvance

    /** 进入下一项 */
    data class To(val index: Int) : NaturalAdvance

    /** 队列到头且不循环 */
    data object End : NaturalAdvance
}

/**
 * 不可变播放时间线：只做下标与循环规则推导，不持有播放器或媒体资源。
 */
internal data class PlaybackTimeline(
    val entries: List<TimelineEntry>,
    val currentIndex: Int,
    val repeatMode: TimelineRepeatMode = TimelineRepeatMode.OFF,
) {
    val current: TimelineEntry?
        get() = entries.getOrNull(currentIndex)

    /** 自然播完：单曲循环留在本项，列表循环末尾回卷，否则走完即止 */
    fun naturalAdvance(): NaturalAdvance {
        if (entries.isEmpty()) return NaturalAdvance.End
        if (repeatMode == TimelineRepeatMode.ONE) return NaturalAdvance.Stay(currentIndex)
        val next = currentIndex + 1
        if (next < entries.size) return NaturalAdvance.To(next)
        if (repeatMode == TimelineRepeatMode.ALL) return NaturalAdvance.To(0)
        return NaturalAdvance.End
    }

    /** 手动下一首：到末尾时仅列表循环可回卷，不循环则没有下一首（由调用方决定是否停在本项） */
    fun nextIndex(): Int? {
        if (entries.isEmpty()) return null
        val next = currentIndex + 1
        if (next < entries.size) return next
        return if (repeatMode == TimelineRepeatMode.ALL) 0 else null
    }

    /** 手动上一首：到开头时仅列表循环可回卷 */
    fun previousIndex(): Int? {
        if (entries.isEmpty()) return null
        if (currentIndex > 0) return (currentIndex - 1).coerceAtMost(entries.lastIndex)
        return if (repeatMode == TimelineRepeatMode.ALL) entries.lastIndex else null
    }

    fun select(index: Int): PlaybackTimeline {
        if (entries.isEmpty()) return copy(currentIndex = 0)
        return copy(currentIndex = index.coerceIn(0, entries.lastIndex))
    }

    fun withRepeatMode(mode: TimelineRepeatMode): PlaybackTimeline = copy(repeatMode = mode)

    /**
     * 替换整个队列：优先按 mediaId 跟到原当前项；原项已不在列表时按原下标钳制落点。
     * 同一 mediaId 在列表中多次出现时取首个匹配。
     */
    fun withEntries(newEntries: List<TimelineEntry>): PlaybackTimeline {
        if (newEntries.isEmpty()) return PlaybackTimeline(emptyList(), 0, repeatMode)
        val currentId = current?.mediaId
        val matched = if (currentId == null) -1 else newEntries.indexOfFirst { it.mediaId == currentId }
        val index = if (matched >= 0) matched else currentIndex.coerceIn(0, newEntries.lastIndex)
        return copy(entries = newEntries, currentIndex = index)
    }
}