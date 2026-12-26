package com.yichao.evilgodxu.core.data

import com.yichao.evilgodxu.core.data.AiffFixtures
import com.yichao.evilgodxu.core.data.metadata.Id3v2Tag
import com.yichao.evilgodxu.core.data.metadata.LosslessContainerTags
import com.yichao.evilgodxu.core.data.metadata.TagField
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** AIFF 标签读写往返，合成文件按 FORM/AIFF 排布 */
class AiffContainerTagsTest {

    private val lyrics = "[00:01.00]第一行\n[00:03.50]第二行"
    private val cover = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xe0.toByte(), 9, 8, 7, 6)

    @Test
    fun `AIFF 标准文本块可读回标题艺术家版权与注释`() {
        val source = AiffFixtures.aiff(
            AiffFixtures.textChunk("NAME", "标题"),
            AiffFixtures.textChunk("AUTH", "艺术家"),
            AiffFixtures.textChunk("(c) ", "版权"),
            AiffFixtures.textChunk("ANNO", "注释"),
            AiffFixtures.commChunk(channels = 1, sampleFrames = 4, bitsPerSample = 16),
            AiffFixtures.ssndChunk(ByteArray(8)),
        )
        assertTrue(LosslessContainerTags.matches(source))
        assertTrue(LosslessContainerTags.usesTrailingTag(source.copyOfRange(0, 16)))

        val text = LosslessContainerTags.readText(source, null, 0L, null)
        assertNotNull(text)
        assertEquals("标题", text!!.title)
        assertEquals("艺术家", text.artist)
        assertNull(text.album)

        val fields = LosslessContainerTags.readFields(source, null, 0L, null)
        assertEquals("标题", fields[TagField.TITLE])
        assertEquals("艺术家", fields[TagField.ARTIST])
        assertEquals("版权", fields[TagField.COPYRIGHT])
        assertEquals("注释", fields[TagField.COMMENT])
    }

    @Test
    fun `AIFF 内嵌 ID3 块跨窗口读回歌词封面与文本`() {
        val source = aiffWithEmbeddedId3()
        assertEquals(lyrics, LosslessContainerTags.readLyrics(source, null, 0L, null))
        assertArrayEquals(cover, LosslessContainerTags.readCover(source, null, 0L, null))

        val header = source.copyOfRange(0, 64)
        val tailOffset = source.size / 2
        val tail = source.copyOfRange(tailOffset, source.size)
        assertEquals(lyrics, LosslessContainerTags.readLyrics(header, tail, tailOffset.toLong(), readerOf(source)))
        assertArrayEquals(cover, LosslessContainerTags.readCover(header, tail, tailOffset.toLong(), readerOf(source)))
        val text = LosslessContainerTags.readText(header, tail, tailOffset.toLong(), readerOf(source))
        assertNotNull(text)
        assertEquals("旧标题", text!!.title)
        assertEquals("旧艺术家", text.artist)
        assertEquals("旧专辑", text.album)
    }

    @Test
    fun `AIFF 重写合并标签与文本块并保留音频和其他块`() {
        val source = aiffWithEmbeddedId3(oddAudio = true)
        val rewrite = LosslessContainerTags.write(source, "新标题", "新艺术家", "新专辑", cover, lyrics)
        assertNotNull(rewrite)
        val rewritten = apply(source, rewrite!!)

        // FORM 尺寸为总长减 8，大端存储
        assertEquals(rewritten.size - 8, beInt(rewritten, 4))
        assertEquals("AIFF", rewritten.asAscii(8, 4))
        assertEquals(1, countAiffChunks(rewritten, "ID3 "))
        assertEquals(1, countAiffChunks(rewritten, "NAME"))
        assertEquals(1, countAiffChunks(rewritten, "AUTH"))
        // 音频载荷逐字节保留
        assertArrayEquals(aiffPayloadOf(source, "SSND"), aiffPayloadOf(rewritten, "SSND"))
        // 文本块在 SSND 前，ID3 在 SSND 后；其余块原样保留
        assertTrue(aiffChunkOffset(rewritten, "NAME")!! < aiffChunkOffset(rewritten, "SSND")!!)
        assertTrue(aiffChunkOffset(rewritten, "AUTH")!! < aiffChunkOffset(rewritten, "SSND")!!)
        assertTrue(aiffChunkOffset(rewritten, "ID3 ")!! > aiffChunkOffset(rewritten, "SSND")!!)
        assertEquals(1, countAiffChunks(rewritten, "FLLR"))
        assertEquals(1, countAiffChunks(rewritten, "JUNK"))

        // 读写往返：新值可读回，旧值不留存
        assertEquals(lyrics, LosslessContainerTags.readLyrics(rewritten, null, 0L, null))
        assertArrayEquals(cover, LosslessContainerTags.readCover(rewritten, null, 0L, null))
        val text = rewritten.asUtf8()
        assertTrue(text.contains("新标题") && text.contains("新艺术家") && text.contains("新专辑"))
        assertFalse(text.contains("旧标题") || text.contains("旧艺术家"))
        val fields = LosslessContainerTags.readFields(rewritten, null, 0L, null)
        assertEquals("新标题", fields[TagField.TITLE])
        assertEquals("新艺术家", fields[TagField.ARTIST])
        assertEquals("新专辑", fields[TagField.ALBUM])
        assertEquals("注释", fields[TagField.COMMENT])

        // 二次写入保留封面与歌词
        val second = LosslessContainerTags.write(rewritten, "更新标题", null, null, null, null)
        assertNotNull(second)
        val rewrittenTwice = apply(rewritten, second!!)
        assertEquals("更新标题", LosslessContainerTags.readText(rewrittenTwice, null, 0L, null)?.title)
        assertEquals(lyrics, LosslessContainerTags.readLyrics(rewrittenTwice, null, 0L, null))
        assertArrayEquals(cover, LosslessContainerTags.readCover(rewrittenTwice, null, 0L, null))
        assertArrayEquals(aiffPayloadOf(source, "SSND"), aiffPayloadOf(rewrittenTwice, "SSND"))
    }

    @Test
    fun `AIFF-C 保留表单类型且可写入标签`() {
        val source = AiffFixtures.aifc(
            AiffFixtures.commChunk(
                channels = 2,
                sampleFrames = 4,
                bitsPerSample = 16,
                compression = "sowt",
                compressionName = "sowt",
            ),
            AiffFixtures.ssndChunk(ByteArray(16)),
        )
        val rewrite = LosslessContainerTags.write(source, "标题", "艺术家", "专辑", cover, lyrics)
        assertNotNull(rewrite)
        val rewritten = apply(source, rewrite!!)
        assertEquals("AIFC", rewritten.asAscii(8, 4))
        assertEquals(rewritten.size - 8, beInt(rewritten, 4))
        assertEquals("标题", LosslessContainerTags.readText(rewritten, null, 0L, null)?.title)
        assertEquals(lyrics, LosslessContainerTags.readLyrics(rewritten, null, 0L, null))
    }

    @Test
    fun `AIFF 尾部旧式标签并入容器块`() {
        val frames = ByteArrayOutputStream()
        Id3v2Tag.textFrame(frames, "TIT2", "旧标题", Id3v2Tag.TAG_VERSION)
        val tag = Id3v2Tag.buildTag(frames.toByteArray(), Id3v2Tag.TAG_VERSION, 0x10, footer = true)
        val base = AiffFixtures.aiff(
            AiffFixtures.commChunk(channels = 1, sampleFrames = 4, bitsPerSample = 16),
            AiffFixtures.ssndChunk(ByteArray(8)),
        )
        val source = base + tag
        val rewrite = LosslessContainerTags.write(source, "新标题", null, null, null, null)
        assertNotNull(rewrite)
        val rewritten = apply(source, rewrite!!)
        assertEquals(1, countAiffChunks(rewritten, "ID3 "))
        assertEquals("新标题", LosslessContainerTags.readText(rewritten, null, 0L, null)?.title)
        assertArrayEquals(aiffPayloadOf(source, "SSND"), aiffPayloadOf(rewritten, "SSND"))
    }

    @Test
    fun `上游真实 AIFF 夹具可读可写`() {
        val files = listOf("AIFF-ID3.aiff", "AIFF-C-sowt-tag.aifc").map { name ->
            val url = checkNotNull(javaClass.getResource("/metadata/$name")) { "缺少入库测试夹具 metadata/$name" }
            File(url.toURI())
        }
        assertEquals(2, files.size)
        files.forEach { file ->
            val source = file.readBytes()
            assertTrue("${file.name} 未识别为 AIFF", LosslessContainerTags.matches(source))
            assertNotNull("${file.name} 文本未读回", LosslessContainerTags.readText(source, null, 0L, null))
            val rewrite = LosslessContainerTags.write(source, "探针标题", "探针艺术家", null, null, null)
            assertNotNull("${file.name} 重写失败", rewrite)
            val rewritten = apply(source, rewrite!!)
            assertEquals("${file.name} FORM 尺寸错误", rewritten.size - 8, beInt(rewritten, 4))
            assertEquals("${file.name} 标题未更新", "探针标题", LosslessContainerTags.readText(rewritten, null, 0L, null)?.title)
            assertArrayEquals(
                "${file.name} 音频区被改动",
                aiffPayloadOf(source, "SSND"),
                aiffPayloadOf(rewritten, "SSND"),
            )
        }
    }

    private fun aiffWithEmbeddedId3(oddAudio: Boolean = false): ByteArray {
        val frames = Id3v2Tag.replaceFrames(
            null,
            "旧标题",
            "旧艺术家",
            "旧专辑",
            cover,
            lyrics,
            Id3v2Tag.TAG_VERSION,
        )!!
        val audio = if (oddAudio) ByteArray(97) { (it + 1).toByte() } else ByteArray(96) { (it + 1).toByte() }
        return AiffFixtures.aiff(
            AiffFixtures.chunk("JUNK", ByteArray(5)),
            AiffFixtures.textChunk("NAME", "旧标题"),
            AiffFixtures.textChunk("AUTH", "旧艺术家"),
            AiffFixtures.textChunk("ANNO", "注释"),
            AiffFixtures.commChunk(channels = 2, sampleFrames = audio.size / 4, sampleRate = 44_100, bitsPerSample = 16),
            AiffFixtures.ssndChunk(audio),
            AiffFixtures.chunk("FLLR", ByteArray(7)),
            AiffFixtures.chunk("ID3 ", Id3v2Tag.buildTag(frames, Id3v2Tag.TAG_VERSION)),
        )
    }

    private fun readerOf(source: ByteArray): (Long, Int) -> ByteArray = { offset, count ->
        val from = offset.toInt().coerceIn(0, source.size)
        source.copyOfRange(from, (from + count).coerceAtMost(source.size))
    }

    private fun apply(source: ByteArray, rewrite: LosslessContainerTags.TagRewrite): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(rewrite.head)
        out.write(source.copyOfRange(rewrite.bodyStart.toInt(), rewrite.bodyEnd.toInt()))
        out.write(rewrite.tail)
        return out.toByteArray()
    }

    // 块结构不成立即终止
    private fun aiffChunks(bytes: ByteArray): List<Triple<String, Int, Int>> {
        val chunks = mutableListOf<Triple<String, Int, Int>>()
        var p = 12
        while (p + 8 <= bytes.size) {
            val size = beInt(bytes, p + 4)
            if (size < 0 || p + 8 + size > bytes.size) break
            chunks += Triple(bytes.asAscii(p, 4), p, size)
            p += 8 + size + (size and 1)
        }
        return chunks
    }

    private fun countAiffChunks(bytes: ByteArray, id: String): Int = aiffChunks(bytes).count { it.first == id }

    private fun aiffChunkOffset(bytes: ByteArray, id: String): Int? =
        aiffChunks(bytes).firstOrNull { it.first == id }?.second

    private fun aiffPayloadOf(bytes: ByteArray, id: String): ByteArray {
        val chunk = aiffChunks(bytes).firstOrNull { it.first == id } ?: return ByteArray(0)
        return bytes.copyOfRange(chunk.second + 8, chunk.second + 8 + chunk.third)
    }

    private fun beInt(bytes: ByteArray, at: Int): Int {
        var value = 0
        for (i in 0 until 4) value = (value shl 8) or (bytes[at + i].toInt() and 0xFF)
        return value
    }

    private fun ByteArray.asAscii(at: Int, length: Int): String =
        if (at < 0 || at + length > size) "" else String(this, at, length, Charsets.ISO_8859_1)

    private fun ByteArray.asUtf8(): String = String(this, Charsets.UTF_8)
}