package com.yichao.evilgodxu.core.model

import kotlin.math.roundToLong

// 滚动过渡 400ms，点亮须先完成
const val LYRIC_SCROLL_TRANSITION_MS = 400

// 末行没有下一行时的时长兜底
const val LYRIC_LAST_LINE_FALLBACK_MS = 3_000L

// 无时长时末字按平均字时长的 1.2 倍估收尾
private const val LYRIC_LAST_UNIT_DURATION_FACTOR = 1.2f

// 行尾提前量：取末字收尾与滚动前的较小者
fun lyricEndLeadMs(line: LyricLine, nextTimeMs: Long): Long {
    val lineDuration = (nextTimeMs - line.timeMs).coerceAtLeast(1L)
    // 行短于两倍过渡时长时余量至多占半行
    val scrollLeadMs = minOf(LYRIC_SCROLL_TRANSITION_MS.toLong(), lineDuration / 2)
    val fillEndMs = minOf(lyricNaturalEndMs(line, nextTimeMs), nextTimeMs - scrollLeadMs)
    // 提前量恒小于行时长，点亮时长仍为正
    return (nextTimeMs - fillEndMs).coerceIn(0L, lineDuration - 1L)
}

// 末字自然收尾：有时长用源终点，否则按平均字时长估
private fun lyricNaturalEndMs(line: LyricLine, nextTimeMs: Long): Long {
    val words = line.words
    if (words.isEmpty()) return nextTimeMs
    val lastWord = words.last()
    if (lastWord.durationMs > 0L) return lastWord.startMs + lastWord.durationMs
    val lastChars = lastWord.text.length.coerceAtLeast(1)
    val leadingChars = words.sumOf { it.text.length } - lastChars
    val avgCharMs = if (leadingChars > 0) {
        (lastWord.startMs - line.timeMs).toFloat() / leadingChars
    } else {
        // 整行只有一个词时按整行均分
        (nextTimeMs - line.timeMs).toFloat() / lastChars
    }
    return lastWord.startMs +
        (lastChars * avgCharMs * LYRIC_LAST_UNIT_DURATION_FACTOR).roundToLong()
}

// 词终点：优先用词时长，否则用下一词起点，末词用行起点
// tailLeadMs 把末词终点提前，使其在切行前亮完
fun lyricWordEnds(
    words: List<LyricWord>,
    nextTimeMs: Long,
    tailLeadMs: Long = 0L,
): List<Long> {
    val ends = words.mapIndexed { index, word ->
        if (word.durationMs > 0) {
            word.startMs + word.durationMs
        } else {
            words.getOrNull(index + 1)?.startMs ?: nextTimeMs
        }
    }
    val lastIndex = ends.lastIndex
    if (tailLeadMs <= 0L || lastIndex < 0) return ends
    val leadEnd = nextTimeMs - tailLeadMs
    // 短词贴近行尾时保持原终点，不硬挤提前量
    return if (ends[lastIndex] > leadEnd && leadEnd > words[lastIndex].startMs) {
        ends.toMutableList().also { it[lastIndex] = leadEnd }
    } else {
        ends
    }
}

// 整行已点亮字符占比，按词内时长折算
fun lyricWordFillFraction(
    words: List<LyricWord>,
    wordEnds: List<Long>,
    positionMs: Long,
): Float {
    val totalChars = words.sumOf { it.text.length }
    if (totalChars <= 0) return 0f
    var filledChars = 0f
    words.forEachIndexed { index, word ->
        val start = word.startMs
        // 至少 1ms 区间，零时长词不除零
        val end = wordEnds[index].coerceAtLeast(start + 1)
        val charCount = word.text.length
        filledChars += when {
            positionMs >= end -> charCount.toFloat()
            positionMs >= start -> (positionMs - start).toFloat() / (end - start) * charCount
            else -> 0f
        }
    }
    return (filledChars / totalChars).coerceIn(0f, 1f)
}
