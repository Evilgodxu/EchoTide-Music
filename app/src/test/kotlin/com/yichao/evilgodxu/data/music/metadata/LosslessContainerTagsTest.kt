package com.yichao.evilgodxu.data.music.metadata

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** WAV 标签读写往返，合成文件按 RIFF 排布 */
class LosslessContainerTagsTest {

    private val lyrics = "[00:01.00]第一行\n[00:03.50]第二行"
    private val cover = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xe0.toByte(), 1, 2, 3, 4)

    @Test
    fun `WAV 尾部标签按尾注定位`() {
        val source = wavWithTrailingId3()
        val header = source.copyOfRange(0, 12)
        assertEquals(lyrics, LosslessContainerTags.readLyrics(header, source, 0L, null))
        assertArrayEquals(cover, LosslessContainerTags.readCover(header, source, 0L, null))
        // 按 footer 回推绝对偏移
        val tailOffset = source.size / 2
        val half = source.copyOfRange(tailOffset, source.size)
        assertEquals(
            lyrics,
            LosslessContainerTags.readLyrics(header, half, tailOffset.toLong()) { offset, count ->
                val from = offset.toInt().coerceAtLeast(0)
                source.copyOfRange(from, (from + count).coerceAtMost(source.size))
            },
        )
    }

    @Test
    fun `音频后的内嵌 ID3 块按窗口分段读取`() {
        val source = wavWithEmbeddedId3()
        // 整文件即窗口，块内即可定位
        assertEquals(lyrics, LosslessContainerTags.readLyrics(source, null, 0L, null))
        assertArrayEquals(cover, LosslessContainerTags.readCover(source, null, 0L, null))
        // 尾窗给块头，块体按绝对偏移读
        val header = source.copyOfRange(0, 64)
        val tailOffset = source.size / 2
        val tail = source.copyOfRange(tailOffset, source.size)
        assertEquals(lyrics, LosslessContainerTags.readLyrics(header, tail, tailOffset.toLong(), readerOf(source)))
        assertArrayEquals(cover, LosslessContainerTags.readCover(header, tail, tailOffset.toLong(), readerOf(source)))
    }

    @Test
    fun `WAV 重写把标签块与 INFO 块各并为一个`() {
        val source = wavWithEmbeddedId3()
        val rewrite = LosslessContainerTags.write(source, "新标题", "新艺术家", "新专辑", cover, lyrics)
        assertNotNull(rewrite)
        val rewritten = apply(source, rewrite!!)
        // RIFF 尺寸为总长减 8
        assertEquals(rewritten.size - 8, leInt(rewritten, 4))
        assertEquals(1, countWavChunks(rewritten, "ID3 "))
        assertEquals(1, countWavChunks(rewritten, "LIST"))
        // 音频逐字节保留，INFO 在 data 前
        assertArrayEquals(audioPayload(), wavPayloadOf(rewritten, "data"))
        assertTrue(wavChunkOffset(rewritten, "ID3 ")!! > wavChunkOffset(rewritten, "data")!!)
        assertTrue(wavChunkOffset(rewritten, "LIST")!! < wavChunkOffset(rewritten, "data")!!)
        // 读写往返：新值可读回，旧值不留存
        assertEquals(lyrics, LosslessContainerTags.readLyrics(rewritten, null, 0L, null))
        assertArrayEquals(cover, LosslessContainerTags.readCover(rewritten, null, 0L, null))
        val text = rewritten.asUtf8()
        assertTrue(text.contains("新标题") && text.contains("新艺术家") && text.contains("新专辑"))
        assertTrue(!text.contains("旧标题") && !text.contains("旧艺术家"))
        assertEquals(1, countInfoItems(rewritten, "INAM"))
        assertEquals(1, countInfoItems(rewritten, "IART"))
        // INFO 项原样保留，新项以 0 结尾
        assertEquals(1, countInfoItems(rewritten, "ICRD"))
        assertEquals(0, infoValues(rewritten, "INAM").single().last().toInt())
    }

    @Test
    fun `文本标签可从 ID3 块读回`() {
        val source = wavWithEmbeddedId3()
        val rewrite = LosslessContainerTags.write(source, "新标题", "新艺术家", "新专辑", null, null)
        assertNotNull(rewrite)
        val rewritten = apply(source, rewrite!!)
        val tag = LosslessContainerTags.readText(rewritten, null, 0L, null)
        assertNotNull(tag)
        assertEquals("新标题", tag!!.title)
        assertEquals("新艺术家", tag.artist)
        assertEquals("新专辑", tag.album)
    }

    // 无 ID3 块时从 INFO 项取回文本
    @Test
    fun `只有 INFO 块时文本标签仍可读回`() {
        val source = wavFile(
            wavChunk("fmt ", ByteArray(16)),
            wavChunk("data", audioPayload()),
            wavChunk("LIST", wavInfo("INAM" to "标题", "IART" to "艺术家", "IPRD" to "专辑")),
        )
        val tag = LosslessContainerTags.readText(source, null, 0L, null)
        assertNotNull(tag)
        assertEquals("标题", tag!!.title)
        assertEquals("艺术家", tag.artist)
        assertEquals("专辑", tag.album)
    }

    // 尾窗给块头，块体按绝对偏移读
    @Test
    fun `文本标签跨窗口内外分段读取`() {
        val source = wavWithEmbeddedId3()
        val header = source.copyOfRange(0, 64)
        val tailOffset = source.size / 2
        val tail = source.copyOfRange(tailOffset, source.size)
        val tag = LosslessContainerTags.readText(header, tail, tailOffset.toLong(), readerOf(source))
        assertNotNull(tag)
        assertEquals("旧标题", tag!!.title)
        assertEquals("旧艺术家", tag.artist)
    }

    @Test
    fun `WAV 重写把旧式尾部标签并入容器块`() {
        val source = wavWithLegacyTrailingTag()
        val rewrite = LosslessContainerTags.write(source, "新标题", null, null, null, lyrics)
        assertNotNull(rewrite)
        val rewritten = apply(source, rewrite!!)
        // 容器外不再挂标签，容器内只有一份
        assertEquals(rewritten.size - 8, leInt(rewritten, 4))
        assertEquals(1, countWavChunks(rewritten, "ID3 "))
        assertTrue(rewritten.asAscii(rewritten.size - 10, 3) != "3DI")
        // 保留帧随重写保留，覆盖帧不留旧值
        val text = rewritten.asUtf8()
        assertTrue(text.contains("保留帧") && text.contains("新标题"))
        assertTrue(!text.contains("旧标题"))
        assertEquals(lyrics, LosslessContainerTags.readLyrics(rewritten, rewritten, 0L, null))
    }

    @Test
    fun `WAV 奇数长度数据块在标签块前保留填充字节`() {
        val source = wavWithEmbeddedId3(oddAudio = true)
        val rewrite = LosslessContainerTags.write(source, "新标题", null, null, null, lyrics)
        assertNotNull(rewrite)
        val rewritten = apply(source, rewrite!!)
        assertEquals(rewritten.size - 8, leInt(rewritten, 4))
        // 奇数 data 块对齐字节后标签顺延
        val dataOffset = wavChunkOffset(rewritten, "data")!!
        val size = leInt(rewritten, dataOffset + 4)
        assertEquals(1, size and 1)
        assertArrayEquals(oddAudioPayload(), rewritten.copyOfRange(dataOffset + 8, dataOffset + 8 + size))
        assertEquals("ID3 ", rewritten.asAscii(dataOffset + 8 + size + 1, 4))
    }

    // 既有标签为 v2.3 时写入沿用该版本，增益字段须能读回
    @Test
    fun `v23 标签的 WAV 增益字段可读回`() {
        val existing = Id3v2Tag.replaceFrames(null, "标题", "艺术家", null, null, null, 3)!!
        val source = wavFile(
            wavChunk("fmt ", ByteArray(16)),
            wavChunk("data", audioPayload()),
            wavChunk("ID3 ", Id3v2Tag.buildTag(existing, 3)),
        )
        val gain = TrackTagFields.build {
            put(TagField.REPLAY_GAIN_TRACK_GAIN, "-7.21 dB")
            put(TagField.REPLAY_GAIN_TRACK_PEAK, "0.987654")
            put(TagField.REPLAY_GAIN_REFERENCE_LOUDNESS, "-18.00 LUFS")
        }
        val rewrite = LosslessContainerTags.write(source, gain, null, false)
        assertNotNull(rewrite)
        val rewritten = apply(source, rewrite!!)
        // 标签块版本沿用 v2.3
        val tag = wavPayloadOf(rewritten, "ID3 ")
        assertEquals(3, tag[3].toInt() and 0xFF)
        // 增益字段与既有文本都读得回
        val fields = LosslessContainerTags.readFields(rewritten, rewritten, 0L, null)
        assertEquals("-7.21 dB", fields[TagField.REPLAY_GAIN_TRACK_GAIN])
        assertEquals("0.987654", fields[TagField.REPLAY_GAIN_TRACK_PEAK])
        assertEquals("-18.00 LUFS", fields[TagField.REPLAY_GAIN_REFERENCE_LOUDNESS])
        assertEquals("标题", fields[TagField.TITLE])
        assertEquals("艺术家", fields[TagField.ARTIST])
    }

    @Test
    fun `ID3 标签保留外来帧并替换目标帧`() {
        val existing = ByteArrayOutputStream()
        val out = ByteArrayOutputStream()
        Id3v2Tag.textFrame(out, "TXXX", "自定义", Id3v2Tag.TAG_VERSION)
        Id3v2Tag.textFrame(out, "TIT2", "旧标题", Id3v2Tag.TAG_VERSION)
        existing.write(Id3v2Tag.buildTag(out.toByteArray(), Id3v2Tag.TAG_VERSION))
        val frames = Id3v2Tag.replaceFrames(existing.toByteArray(), "新标题", null, null, null, lyrics, Id3v2Tag.TAG_VERSION)
        assertNotNull(frames)
        val tag = Id3v2Tag.buildTag(frames!!, Id3v2Tag.TAG_VERSION)
        val text = tag.asUtf8()
        assertTrue(text.contains("自定义"))
        assertTrue(text.contains("新标题"))
        assertTrue(!text.contains("旧标题"))
        assertEquals(lyrics, Id3v2Tag.readUslt(tag, 0))
    }

    @Test
    fun `ID3v23 标签的 UTF-16 文本可读回`() {
        val out = ByteArrayOutputStream()
        Id3v2Tag.usltFrame(out, lyrics, 3)
        val tag = Id3v2Tag.buildTag(out.toByteArray(), 3)
        assertEquals(3, tag[3].toInt())
        assertEquals(lyrics, Id3v2Tag.readUslt(tag, 0))
    }

    @Test
    fun `未知容器被拒绝`() {
        assertNull(LosslessContainerTags.write(ByteArray(64), "标题", null, null, null, null))
        assertNull(LosslessContainerTags.readLyrics(ByteArray(64), null, 0L, null))
    }

    // 合成文件

    private class Builder {
        private val out = ByteArrayOutputStream()

        fun ascii(text: String) = apply { out.write(text.toByteArray(Charsets.ISO_8859_1)) }
        fun u16le(value: Int) = apply { u8(value); u8(value ushr 8) }
        fun u32le(value: Int) = apply { u8(value); u8(value ushr 8); u8(value ushr 16); u8(value ushr 24) }
        fun zeros(count: Int) = apply { repeat(count) { u8(0) } }
        fun bytes(value: ByteArray) = apply { out.write(value) }
        fun u8(value: Int) = apply { out.write(value and 0xFF) }
        fun toBytes(): ByteArray = out.toByteArray()
    }

    private fun audioPayload(): ByteArray = ByteArray(96) { (it + 1).toByte() }

    private fun oddAudioPayload(): ByteArray = ByteArray(97) { (it + 1).toByte() }

    // 尾部带 footer 的 ID3v2 标签
    private fun wavWithTrailingId3(): ByteArray {
        val frames = Id3v2Tag.replaceFrames(null, "标题", "艺术家", null, cover, lyrics, Id3v2Tag.TAG_VERSION)!!
        val tag = Id3v2Tag.buildTag(frames, Id3v2Tag.TAG_VERSION, 0x10, footer = true)
        val data = ByteArray(64) { 0x33 }
        return Builder()
            .ascii("RIFF").u32le(4 + 8 + data.size).ascii("WAVE")
            .ascii("data").u32le(data.size).bytes(data)
            .bytes(tag)
            .toBytes()
    }

    // RIFF/fmt/data/ID3/LIST-INFO
    private fun wavWithEmbeddedId3(oddAudio: Boolean = false): ByteArray {
        val frames = Id3v2Tag.replaceFrames(null, "旧标题", "旧艺术家", null, cover, lyrics, Id3v2Tag.TAG_VERSION)!!
        val fmt = Builder().u16le(1).u16le(2).u32le(44_100).u32le(176_400).u16le(4).u16le(16).toBytes()
        val audio = if (oddAudio) oddAudioPayload() else audioPayload()
        return wavFile(
            wavChunk("fmt ", fmt),
            wavChunk("data", audio),
            wavChunk("ID3 ", Id3v2Tag.buildTag(frames, Id3v2Tag.TAG_VERSION)),
            wavChunk("LIST", wavInfo("INAM" to "旧标题", "ICRD" to "2008-10-22")),
        )
    }

    // 文件末尾挂 ID3v2，含待保留 TXXX
    private fun wavWithLegacyTrailingTag(): ByteArray {
        val frames = ByteArrayOutputStream()
        Id3v2Tag.textFrame(frames, "TXXX", "保留帧", Id3v2Tag.TAG_VERSION)
        Id3v2Tag.textFrame(frames, "TIT2", "旧标题", Id3v2Tag.TAG_VERSION)
        val tag = Id3v2Tag.buildTag(frames.toByteArray(), Id3v2Tag.TAG_VERSION, 0x10, footer = true)
        val data = wavChunk("data", audioPayload())
        return Builder()
            .ascii("RIFF").u32le(4 + data.size).ascii("WAVE")
            .bytes(data)
            .bytes(tag)
            .toBytes()
    }

    // 块：标识+小端长度+载荷+偶对齐
    private fun wavChunk(id: String, body: ByteArray): ByteArray {
        val out = Builder().ascii(id).u32le(body.size).bytes(body)
        if (body.size and 1 != 0) out.u8(0)
        return out.toBytes()
    }

    private fun wavFile(vararg chunks: ByteArray): ByteArray {
        val body = Builder().ascii("WAVE")
        chunks.forEach { body.bytes(it) }
        val bodyBytes = body.toBytes()
        return Builder().ascii("RIFF").u32le(bodyBytes.size).bytes(bodyBytes).toBytes()
    }

    // INFO 项值以单字节 0 结尾
    private fun wavInfo(vararg items: Pair<String, String>): ByteArray {
        val out = Builder().ascii("INFO")
        items.forEach { (id, value) ->
            val bytes = value.toByteArray(Charsets.UTF_8) + 0
            out.ascii(id).u32le(bytes.size).bytes(bytes)
            if (bytes.size and 1 != 0) out.u8(0)
        }
        return out.toBytes()
    }

    private fun readerOf(source: ByteArray): (Long, Int) -> ByteArray = { offset, count ->
        val from = offset.toInt().coerceIn(0, source.size)
        source.copyOfRange(from, (from + count).coerceAtMost(source.size))
    }

    // 块结构不成立即终止
    private fun wavChunks(bytes: ByteArray): List<Triple<String, Int, Int>> {
        val chunks = mutableListOf<Triple<String, Int, Int>>()
        var p = 12
        while (p + 8 <= bytes.size) {
            val size = leInt(bytes, p + 4)
            if (size < 0 || p + 8 + size > bytes.size) break
            chunks += Triple(bytes.asAscii(p, 4), p, size)
            p += 8 + size + (size and 1)
        }
        return chunks
    }

    private fun countWavChunks(bytes: ByteArray, id: String): Int = wavChunks(bytes).count { it.first == id }

    private fun wavChunkOffset(bytes: ByteArray, id: String): Int? =
        wavChunks(bytes).firstOrNull { it.first == id }?.second

    private fun wavPayloadOf(bytes: ByteArray, id: String): ByteArray {
        val chunk = wavChunks(bytes).firstOrNull { it.first == id } ?: return ByteArray(0)
        return bytes.copyOfRange(chunk.second + 8, chunk.second + 8 + chunk.third)
    }

    private fun countInfoItems(bytes: ByteArray, id: String): Int = infoValues(bytes, id).size

    private fun infoValues(bytes: ByteArray, id: String): List<ByteArray> {
        val info = wavPayloadOf(bytes, "LIST")
        if (info.size < 4 || info.asAscii(0, 4) != "INFO") return emptyList()
        val values = mutableListOf<ByteArray>()
        var p = 4
        while (p + 8 <= info.size) {
            val size = leInt(info, p + 4)
            if (size < 0 || p + 8 + size > info.size) break
            if (info.asAscii(p, 4) == id) values += info.copyOfRange(p + 8, p + 8 + size)
            p += 8 + size + (size and 1)
        }
        return values
    }

    // 按写路径返回的三段结构拼出新文件
    private fun apply(source: ByteArray, rewrite: LosslessContainerTags.TagRewrite): ByteArray = Builder()
        .bytes(rewrite.head)
        .bytes(source.copyOfRange(rewrite.bodyStart.toInt(), rewrite.bodyEnd.toInt()))
        .bytes(rewrite.tail)
        .toBytes()

    private fun leInt(bytes: ByteArray, at: Int): Int {
        var value = 0
        for (i in 3 downTo 0) value = (value shl 8) or (bytes[at + i].toInt() and 0xFF)
        return value
    }

    private fun ByteArray.asAscii(at: Int, length: Int): String =
        if (at < 0 || at + length > size) "" else String(this, at, length, Charsets.ISO_8859_1)

    private fun ByteArray.asUtf8(): String = String(this, Charsets.UTF_8)
}
