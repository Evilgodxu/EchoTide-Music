package com.yichao.evilgodxu.feature.home

import com.yichao.evilgodxu.core.model.LyricLine
import com.yichao.evilgodxu.core.model.LyricReading
import com.yichao.evilgodxu.core.model.LyricWord
import com.yichao.evilgodxu.feature.home.component.player.LyricChunkTiming
import com.yichao.evilgodxu.feature.home.component.player.lyricReadingChunkTimings
import org.junit.Assert.assertEquals
import org.junit.Test

/** 读音词块的时间换算：由主歌词时间派生，读音不落盘时间 */
class LyricReadingChunkTimingTest {

    @Test
    fun `有逐字时按字位置切出词块区间`() {
        val text = "冷たい闇の中で"
        val words = text.mapIndexed { index, ch ->
            LyricWord(startMs = 1000L + index * 200L, durationMs = 200L, text = ch.toString())
        }
        val line = LyricLine(
            timeMs = 1000L,
            text = text,
            words = words,
            readings = listOf(
                LyricReading("冷たい", "tsumetai"),
                LyricReading("闇の", "yami no"),
                LyricReading("中で", "naka de"),
            ),
        )
        val chunks = listOf(
            LyricReading("冷たい", "tsumetai"),
            LyricReading("闇の", "yami no"),
            LyricReading("中で", "naka de"),
        )
        assertEquals(
            listOf(
                LyricChunkTiming(1000L, 1600L),
                LyricChunkTiming(1600L, 2000L),
                LyricChunkTiming(2000L, 2400L),
            ),
            lyricReadingChunkTimings(line, chunks, nextTimeMs = 2600L),
        )
    }

    @Test
    fun `无逐字时按整行进度平分`() {
        val line = LyricLine(timeMs = 0L, text = "月落窗前")
        val chunks = listOf(LyricReading("月落", "yue luo"), LyricReading("窗前", "chuang qian"))
        assertEquals(
            listOf(
                LyricChunkTiming(0L, 1800L),
                LyricChunkTiming(1800L, 3600L),
            ),
            lyricReadingChunkTimings(line, chunks, nextTimeMs = 4000L),
        )
    }

    @Test
    fun `词块字数与正文长度不一致时沿用整行平分`() {
        val line = LyricLine(timeMs = 0L, text = "月落窗前")
        val chunks = listOf(LyricReading("月落", "yue luo"), LyricReading("窗前之", "chuang qian zhi"))
        val timings = lyricReadingChunkTimings(line, chunks, nextTimeMs = 4000L)
        assertEquals(2, timings.size)
        assertEquals(0L, timings.first().startMs)
        assertEquals(3600L, timings.last().endMs)
    }
}