package com.yichao.evilgodxu.data.music.panel

import com.yichao.evilgodxu.data.music.model.LyricLine
import com.yichao.evilgodxu.data.music.model.LyricReading
import com.yichao.evilgodxu.data.music.model.LyricWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 歌词候选能力标签与跨候选补全 */
class LyricsCandidateCompletionTest {

    private fun line(
        timeMs: Long,
        text: String,
        translation: String? = null,
        reading: String? = null,
        words: List<LyricWord> = emptyList(),
        readings: List<LyricReading> = emptyList(),
    ) = LyricLine(timeMs, text, words, translation, reading, readings)

    @Test
    fun `逐字行级译文注音识别`() {
        val wordLine = listOf(
            line(1000, "こんにちは", words = listOf(LyricWord(1000, 500, "こん"), LyricWord(1500, 500, "にちは"))),
        )
        val plain = listOf(line(1000, "hello"))
        val translated = listOf(line(1000, "hello", translation = "你好"))
        val read = listOf(line(1000, "こんにちは", reading = "konnichiwa"))

        assertTrue(wordLine.candidateLyricsFeatures().let { it.hasWordTiming && !it.hasTranslation && !it.hasReading })
        assertFalse(plain.candidateLyricsFeatures().hasWordTiming)
        assertTrue(translated.candidateLyricsFeatures().hasTranslation)
        assertTrue(read.candidateLyricsFeatures().hasReading)
        assertFalse(plain.candidateLyricsFeatures().hasTranslation)
        assertFalse(plain.candidateLyricsFeatures().hasReading)
    }

    @Test
    fun `合并候选歌词时译文与注音互相补齐`() {
        val primary = listOf(
            line(1000, "hello", words = listOf(LyricWord(1000, 400, "hello"))),
            line(3000, "world", words = listOf(LyricWord(3000, 400, "world"))),
        )
        val secondary = listOf(
            line(1000, "hello", translation = "你好", reading = "hallo"),
            line(3000, "world", translation = "世界", reading = "welt"),
        )
        val merged = checkNotNull(mergeCandidateLyrics(primary, secondary))
        assertEquals(2, merged.size)
        assertTrue(merged.all { it.translation != null && it.reading != null })
        // 正文保持主候选的逐字时间轴
        assertTrue(merged.all { it.words.isNotEmpty() })
    }

    @Test
    fun `只补缺失译文不覆盖已有译文`() {
        val lines = listOf(
            line(1000, "hello", translation = "嗨"),
            line(3000, "world"),
        )
        val source = listOf(
            line(1000, "hello", translation = "你好"),
            line(3000, "world", translation = "世界"),
        )
        val inherited = com.yichao.evilgodxu.data.music.api.inheritTranslations(lines, source)
        assertEquals("嗨", inherited[0].translation)
        assertEquals("世界", inherited[1].translation)
    }

    @Test
    fun `注音按时间补齐且已有注音不覆盖`() {
        val lines = listOf(
            line(1000, "こんにちは", reading = "konnichiwa"),
            line(3000, "さようなら"),
            line(5000, "ありがとう"),
        )
        val source = listOf(
            line(1000, "こんにちは", reading = "other"),
            line(3000, "さようなら", reading = "sayounara"),
            line(5000, "ありがとう", readings = listOf(LyricReading("ありがとう", "arigatou"))),
        )
        val inherited = com.yichao.evilgodxu.data.music.api.inheritReadings(lines, source)
        assertEquals("konnichiwa", inherited[0].reading)
        assertEquals("sayounara", inherited[1].reading)
        assertEquals(listOf(LyricReading("ありがとう", "arigatou")), inherited[2].readings)
    }

    @Test
    fun `补全来源支持歌手部分匹配`() {
        val selected = com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult(
            id = 1, title = "晴天", artist = "周杰伦", coverUrl = null,
        )
        val richerArtist = selected.copy(id = 2, artist = "周杰伦、费玉清")
        val liveVersion = selected.copy(id = 3, title = "晴天 (Live)")
        val otherArtist = selected.copy(id = 4, artist = "某个翻唱歌手")
        assertTrue(sameSongIdentity(selected.title, selected.artist, richerArtist))
        assertTrue(sameSongIdentity(selected.title, selected.artist, liveVersion))
        assertFalse(sameSongIdentity(selected.title, selected.artist, otherArtist))
    }

    @Test
    fun `补全来源保持候选列表从左到右的相关度顺序`() {
        val selected = com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult(
            id = 1, title = "晴天", artist = "周杰伦", coverUrl = null,
        )
        val firstMatched = selected.copy(id = 2)
        val otherArtist = selected.copy(id = 3, artist = "翻唱歌手")
        val secondMatched = selected.copy(id = 4, artist = "周杰伦、费玉清")
        val order = supplementSourceOrder(
            selected,
            listOf(otherArtist, firstMatched, selected, secondMatched),
        )
        assertEquals(listOf(2L, 4L), order.map { it.id })
    }
}