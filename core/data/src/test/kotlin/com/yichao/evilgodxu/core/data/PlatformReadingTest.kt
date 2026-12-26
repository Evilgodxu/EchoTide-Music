package com.yichao.evilgodxu.core.data

import com.yichao.evilgodxu.core.data.api.QQMusicApi
import com.yichao.evilgodxu.core.data.api.inheritTranslations
import com.yichao.evilgodxu.core.data.api.mergeQrcRomanization
import com.yichao.evilgodxu.core.data.api.mergeReadings
import com.yichao.evilgodxu.core.data.api.parseKrcText
import com.yichao.evilgodxu.core.data.api.parseLrcText
import com.yichao.evilgodxu.core.data.api.parseQrcText
import com.yichao.evilgodxu.core.model.LyricLine
import com.yichao.evilgodxu.core.model.LyricReading
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 平台读音来源：网易云整行罗马音、QQ QRC 罗马音、酷狗 KRC 音译 */
class PlatformReadingTest {

    // 整行读音（网易云 romalrc / yromalrc，QQ 兜底 LRC）

    @Test
    fun `整行读音按时间戳并入并忽略等于原文的内容`() {
        val lines = parseLrcText("[00:01.00]君が居ないから\n[00:05.00]Hello")
        val roma = parseLrcText("[00:01.08]kimi ga inai kara\n[00:05.00]Hello")
        val merged = mergeReadings(lines, roma)
        assertEquals("kimi ga inai kara", merged[0].reading)
        assertTrue(merged[0].readings.isEmpty())
        assertNull(merged[1].reading)
    }

    @Test
    fun `整行读音超出容差不配对`() {
        val lines = parseLrcText("[00:01.00]one\n[00:05.00]two")
        val roma = parseLrcText("[00:01.20]一")
        val merged = mergeReadings(lines, roma)
        assertEquals("一", merged[0].reading)
        assertNull(merged[1].reading)
    }

    @Test
    fun `已有读音的行不被平台整行读音覆盖`() {
        val line = LyricLine(1_000L, "君が居ないから", reading = "kimi ga inai kara")
        val roma = parseLrcText("[00:01.00]other")
        assertEquals(listOf(line), mergeReadings(listOf(line), roma))
    }

    // QQ QRC 罗马音

    @Test
    fun `QQ 罗马音按主歌词字时间切成词块`() {
        val main = parseQrcText("[1547,1152]夢(1547,377)な(1924,223)ら(2147,165)ば(2312,387)")
        val roma = parseQrcText("[1547,1151]yu (1547,223)me (1771,152)na (1924,223)ra (2147,164)ba (2312,386)")
        val line = mergeQrcRomanization(main, roma).single()
        assertEquals(
            listOf(
                LyricReading("夢", "yu me"),
                LyricReading("な", "na"),
                LyricReading("ら", "ra"),
                LyricReading("ば", "ba"),
            ),
            line.readings,
        )
        assertNull(line.reading)
    }

    @Test
    fun `QQ 罗马音时间对不上时退化为整行读音`() {
        val main = parseQrcText("[0,1000]夢(0,500)な(500,500)")
        val roma = parseQrcText("[0,1000]yu (5000,100)me (5200,100)")
        val line = mergeQrcRomanization(main, roma).single()
        assertTrue(line.readings.isEmpty())
        assertEquals("yu me", line.reading)
    }

    @Test
    fun `QQ 罗马音按行时间容差配对`() {
        val main = parseQrcText("[1547,1152]夢(1547,377)な(1924,223)")
        val roma = parseQrcText("[1580,1151]yu (1547,223)me (1771,152)na (1924,223)")
        val line = mergeQrcRomanization(main, roma).single()
        assertEquals(listOf(LyricReading("夢", "yu me"), LyricReading("な", "na")), line.readings)
    }

    // 酷狗 KRC 音译

    @Test
    fun `KRC 音译与译文一起按行对齐成词块读音`() {
        val language = """{"content":[""" +
            """{"type":0,"lyricContent":[["yu me ","na ","ra ","ba "]]},""" +
            """{"type":1,"lyricContent":[["若是梦"]]}""" +
            """],"version":1}"""
        val encoded = Base64.getEncoder().encodeToString(language.toByteArray(Charsets.UTF_8))
        val line = parseKrcText(
            "[language:$encoded]\n[1134,1246]<0,328,0>夢<328,272,0>な<600,168,0>ら<768,312,0>ば",
        ).single()
        assertEquals("若是梦", line.translation)
        assertEquals(
            listOf(
                LyricReading("夢", "yu me"),
                LyricReading("な", "na"),
                LyricReading("ら", "ra"),
                LyricReading("ば", "ba"),
            ),
            line.readings,
        )
        assertNull(line.reading)
    }

    @Test
    fun `KRC 音译数量对不上时退化为整行读音`() {
        val language = """{"content":[{"type":0,"lyricContent":[["yu me ","na ","ra "]]}],"version":1}"""
        val encoded = Base64.getEncoder().encodeToString(language.toByteArray(Charsets.UTF_8))
        val line = parseKrcText("[language:$encoded]\n[0,1000]<0,500,0>夢<500,500,0>な").single()
        assertTrue(line.readings.isEmpty())
        assertEquals("yu me na ra", line.reading)
    }

    @Test
    fun `KRC 音译等于原文的词块被丢弃`() {
        val language = """{"content":[{"type":0,"lyricContent":[["Lemon ","yu me "]]}],"version":1}"""
        val encoded = Base64.getEncoder().encodeToString(language.toByteArray(Charsets.UTF_8))
        val line = parseKrcText("[language:$encoded]\n[0,1000]<0,500,0>Lemon<500,500,0>夢").single()
        assertEquals(listOf(LyricReading("夢", "yu me")), line.readings)
    }

    @Test
    fun `KRC 零偏移译文行不占用语言数组下标`() {
        val language = """{"content":[{"type":1,"lyricContent":[["若是梦"],["或许多好"]]}],"version":1}"""
        val encoded = Base64.getEncoder().encodeToString(language.toByteArray(Charsets.UTF_8))
        val lines = parseKrcText(
            "[language:$encoded]\n" +
                "[0,0]<0,0,0>若是梦\n" +
                "[1134,1246]<0,328,0>夢<328,272,0>な\n" +
                "[0,0]<0,0,0>或许多好\n" +
                "[2380,4002]<0,304,0>ど<304,352,0>れ",
        )
        assertEquals(listOf("若是梦", "或许多好"), lines.filter { it.words.isNotEmpty() }.map { it.translation })
    }

    // QQ PlayLyricInfo 的 trans/roma 字段双格式

    @Test
    fun `QQ 译文 base64 LRC 可解析`() {
        val lrc = "[ti:Lemon]\n[00:01.13]若是梦\n[00:02.38]那该有多好"
        val encoded = Base64.getEncoder().encodeToString(lrc.toByteArray(Charsets.UTF_8))
        val lines = QQMusicApi.parseQqExtraLyric(encoded)
        assertEquals(listOf("若是梦", "那该有多好"), lines.map { it.text })
    }

    @Test
    fun `QQ 译文 QRC 密文与明文 XML 都可解析`() {
        val xml = "<LyricInfo><Lyric_1 LyricType=\"1\" LyricContent=\"[1000,500]若是梦\"/></LyricInfo>"
        assertEquals(listOf("若是梦"), QQMusicApi.parseQqExtraLyric(xml).map { it.text })
    }

    // 译文优先保留

    @Test
    fun `缺译文行从另一份歌词继承且不覆盖已有译文`() {
        val fresh = parseLrcText("[00:01.00]君が居ないから\n[00:05.00]Hello")
        val previous = listOf(
            LyricLine(1_000L, "君が居ないから", translation = "你不在身边"),
            LyricLine(5_000L, "Hello", translation = "你好"),
        )
        val inherited = inheritTranslations(fresh, previous)
        assertEquals(listOf("你不在身边", "你好"), inherited.map { it.translation })

        val partially = fresh.mapIndexed { index, line ->
            if (index == 0) line.copy(translation = "新译文") else line
        }
        val kept = inheritTranslations(partially, previous)
        assertEquals(listOf("新译文", "你好"), kept.map { it.translation })
    }
}