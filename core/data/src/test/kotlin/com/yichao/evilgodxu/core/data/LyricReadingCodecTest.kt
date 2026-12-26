package com.yichao.evilgodxu.core.data

import com.yichao.evilgodxu.core.data.api.encodeReadingBlock
import com.yichao.evilgodxu.core.data.api.normalizedReading
import com.yichao.evilgodxu.core.data.api.parseReadingBlock
import com.yichao.evilgodxu.core.data.api.parseWordTimedLrcText
import com.yichao.evilgodxu.core.data.api.readingDisplayChunks
import com.yichao.evilgodxu.core.data.api.readingEditorDraft
import com.yichao.evilgodxu.core.data.api.reconcileReading
import com.yichao.evilgodxu.core.data.metadata.MusicMetadataCache
import com.yichao.evilgodxu.core.model.LyricLine
import com.yichao.evilgodxu.core.model.LyricReading
import com.yichao.evilgodxu.core.model.LyricWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 读音块 [rd]：解析、规范化、展示词块与编辑草稿 */
class LyricReadingCodecTest {

    // 解析

    @Test
    fun `词块读音解析并与译文共存`() {
        val line = parseWordTimedLrcText(
            "[00:12.340]<00:12.340>冷<00:12.520>た<00:12.690>い<00:13.280>で" +
                "[tr]在冰冷的黑暗中[/tr][rd]冷たい=tsumetai|で=de[/rd]",
        ).single()
        assertEquals("冷たいで", line.text)
        assertEquals("在冰冷的黑暗中", line.translation)
        assertEquals(
            listOf(LyricReading("冷たい", "tsumetai"), LyricReading("で", "de")),
            line.readings,
        )
        assertNull(line.reading)
    }

    @Test
    fun `不带等号的读音按整行处理`() {
        val line = parseWordTimedLrcText("[00:01.00]君が居ないから[rd]kimi ga inai kara[/rd]").single()
        assertEquals("kimi ga inai kara", line.reading)
        assertTrue(line.readings.isEmpty())
    }

    @Test
    fun `空读音与等于原文的块被丢弃`() {
        val line = parseWordTimedLrcText("[00:01.00]冷たい闇の中で[rd]冷たい=|闇の=闇の|中で=naka de[/rd]").single()
        assertEquals(listOf(LyricReading("中で", "naka de")), line.readings)
        assertNull(line.reading)
    }

    @Test
    fun `全部未填或与原文相同视为无读音`() {
        val emptyChunks = parseWordTimedLrcText("[00:01.00]冷たい闇の中で[rd]冷たい=|闇の=闇の|中で=中で[/rd]").single()
        assertNull(emptyChunks.reading)
        assertTrue(emptyChunks.readings.isEmpty())

        val sameAsText = parseWordTimedLrcText("[00:01.00]冷たい闇の中で[rd]冷たい闇の中で[/rd]").single()
        assertNull(sameAsText.reading)
        assertTrue(sameAsText.readings.isEmpty())
    }

    @Test
    fun `原文拼不回正文时降级为整行读音`() {
        val line = parseWordTimedLrcText("[00:01.00]冷たい闇の中で[rd]冷たい=tsumetai|違う=yami no[/rd]").single()
        assertEquals("tsumetai yami no", line.reading)
        assertTrue(line.readings.isEmpty())
    }

    @Test
    fun `读音块里的转义字符往返一致`() {
        val line = LyricLine(
            timeMs = 0,
            text = "A=B|C",
            readings = listOf(LyricReading("A=B", "ei"), LyricReading("|C", "shii")),
        )
        val payload = encodeReadingBlock(line).orEmpty()
        assertEquals("A\\=B=ei|\\|C=shii", payload)
        val parsed = parseReadingBlock(line.text, payload)
        assertEquals(line.readings, parsed.readings)
    }

    // 展示词块

    @Test
    fun `未注音的间隙补成无读音块`() {
        val line = LyricLine(
            timeMs = 0,
            text = "冷たい闇の中で",
            readings = listOf(LyricReading("冷たい", "tsumetai"), LyricReading("中で", "naka de")),
        )
        assertEquals(
            listOf(
                LyricReading("冷たい", "tsumetai"),
                LyricReading("闇の", ""),
                LyricReading("中で", "naka de"),
            ),
            readingDisplayChunks(line),
        )
    }

    @Test
    fun `原文改动后能对上则保留词块，对不上降级整行`() {
        val line = LyricLine(
            timeMs = 0,
            text = "冷たい闇の中で",
            readings = listOf(LyricReading("冷たい", "tsumetai"), LyricReading("中で", "naka de")),
        )
        val same = reconcileReading(line, "冷たい闇の中で")
        assertEquals(line.readings, same.readings)
        val stillOrdered = reconcileReading(line, "冷たい夜の中で")
        assertEquals(line.readings, stillOrdered.readings)
        val changed = reconcileReading(line, "冷たい夜のそばで")
        assertEquals("tsumetai naka de", changed.reading)
        assertTrue(changed.readings.isEmpty())
    }

    // 编辑草稿

    @Test
    fun `已有词块时按块带出原文与读音`() {
        val line = LyricLine(
            timeMs = 0,
            text = "冷たい闇の中で",
            readings = listOf(LyricReading("冷たい", "tsumetai"), LyricReading("闇の", "yami no"), LyricReading("中で", "naka de")),
        )
        assertEquals("冷たい=tsumetai|闇の=yami no|中で=naka de", readingEditorDraft(line))
    }

    @Test
    fun `部分块未填时草稿保留空等号`() {
        val line = LyricLine(
            timeMs = 0,
            text = "冷たい闇の中で",
            readings = listOf(LyricReading("冷たい", "tsumetai")),
        )
        assertEquals("冷たい=tsumetai|闇の中で=", readingEditorDraft(line))
    }

    @Test
    fun `无读音时预填原文`() {
        assertEquals("冷たい闇の中で", readingEditorDraft(LyricLine(0, "冷たい闇の中で")))
        assertEquals("月光落在窗前", readingEditorDraft(LyricLine(0, "月光落在窗前")))
        assertEquals("hello world", readingEditorDraft(LyricLine(0, "hello world")))
    }

    @Test
    fun `整行读音草稿原样给出`() {
        val line = LyricLine(0, "君が居ないから", reading = "kimi ga inai kara")
        assertEquals("kimi ga inai kara", readingEditorDraft(line))
    }

    @Test
    fun `预填草稿未改动时解析结果为空`() {
        listOf("冷たい闇の中で", "月光落在窗前", "A=B|C").forEach { text ->
            val content = parseReadingBlock(text, readingEditorDraft(LyricLine(0, text)))
            assertNull(content.reading)
            assertTrue(content.readings.isEmpty())
        }
    }

    // 读写往返

    @Test
    fun `缓存编码在译文后追加读音块并可还原`() {
        val line = LyricLine(
            timeMs = 12_340L,
            text = "冷たい",
            words = listOf(LyricWord(12_340L, 0L, "冷"), LyricWord(12_520L, 0L, "たい")),
            translation = "冰冷的",
            readings = listOf(LyricReading("冷たい", "tsumetai")),
        )
        val encoded = MusicMetadataCache.encodeLyricLine(line)
        assertTrue(encoded.endsWith("[tr]冰冷的[/tr][rd]冷たい=tsumetai[/rd]"))
        val parsed = MusicMetadataCache.parseLyricsText(encoded).single()
        assertEquals(line, parsed)
    }

    @Test
    fun `不含读音或原文编辑时可不带读音块`() {
        val line = LyricLine(
            timeMs = 1_000L,
            text = "君が居ないから",
            reading = "kimi ga inai kara",
        )
        assertTrue(MusicMetadataCache.encodeLyricLine(line, includeReading = false).endsWith("君が居ないから"))
        assertTrue(MusicMetadataCache.encodeLyricLine(line).endsWith("[rd]kimi ga inai kara[/rd]"))
    }

    @Test
    fun `规范化去掉空白与无效块`() {
        val line = LyricLine(
            timeMs = 0,
            text = "冷たい闇の中で",
            readings = listOf(
                LyricReading(" 冷たい ", " tsumetai "),
                LyricReading("闇の", " "),
                LyricReading("中で", "中で"),
            ),
        ).normalizedReading()
        assertEquals(listOf(LyricReading("冷たい", "tsumetai")), line.readings)
        assertNull(line.reading)
    }
}