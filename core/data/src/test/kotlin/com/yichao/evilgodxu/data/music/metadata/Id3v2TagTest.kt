package com.yichao.evilgodxu.data.music.metadata

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 保留帧须按原版本重建，错版本读成乱码 */
class Id3v2TagTest {

    // 同步安全整数

    @Test
    fun `syncsafe 在 28 位内往返一致`() {
        for (value in listOf(0, 1, 127, 128, 16_383, 1_000_000, 0x0FFFFFFF)) {
            assertEquals("$value", value, Id3v2Tag.syncsafe(Id3v2Tag.syncsafeBytes(value), 0))
        }
    }

    @Test
    fun `syncsafe 忽略每字节最高位`() {
        // 每字节低 7 位有效，最高位恒 0
        val bytes = Id3v2Tag.syncsafeBytes(0x0FFFFFFF)
        assertTrue(bytes.all { it.toInt() and 0x80 == 0 })
    }

    // 版本

    @Test
    fun `版本从标签自身读出`() {
        val frames = frames { Id3v2Tag.textFrame(this, "TIT2", "标题", 4) }
        assertEquals(4, Id3v2Tag.versionOf(Id3v2Tag.buildTag(frames, 4)))
        assertEquals(3, Id3v2Tag.versionOf(Id3v2Tag.buildTag(frames, 3)))
    }

    @Test
    fun `不支持的版本回落到写入版本`() {
        // v2.2 帧头不同，回落到写入版本
        val tag = ByteArray(16).also {
            "ID3".toByteArray(StandardCharsets.US_ASCII).copyInto(it)
            it[3] = 2
        }
        assertEquals(Id3v2Tag.TAG_VERSION, Id3v2Tag.versionOf(tag))
        assertEquals(Id3v2Tag.TAG_VERSION, Id3v2Tag.versionOf(null))
        assertEquals(Id3v2Tag.TAG_VERSION, Id3v2Tag.versionOf(ByteArray(4)))
    }

    // 标签组装

    @Test
    fun `构建标签声明帧区大小`() {
        val frames = frames { Id3v2Tag.textFrame(this, "TIT2", "标题", 4) }
        val tag = Id3v2Tag.buildTag(frames, 4)
        assertEquals("ID3", String(tag, 0, 3, StandardCharsets.US_ASCII))
        assertEquals(4, tag[3].toInt() and 0xFF)
        assertEquals(frames.size, Id3v2Tag.syncsafe(tag, 6))
        assertEquals(10 + frames.size, tag.size)
    }

    @Test
    fun `尾注追加镜像头且不改变声明大小`() {
        // footer 与头部相同，不计入声明长度
        val frames = frames { Id3v2Tag.textFrame(this, "TIT2", "标题", 4) }
        val tag = Id3v2Tag.buildTag(frames, 4, flags = 0, footer = true)
        assertEquals(10 + frames.size + 10, tag.size)
        assertEquals("3DI", String(tag, tag.size - 10, 3, StandardCharsets.US_ASCII))
        assertEquals(frames.size, Id3v2Tag.syncsafe(tag, 6))
        assertEquals(frames.size, Id3v2Tag.syncsafe(tag, tag.size - 4))
    }

    // 帧改写

    @Test
    fun `替换帧覆盖目标并保留其余`() {
        val existing = Id3v2Tag.buildTag(
            frames {
                Id3v2Tag.textFrame(this, "TIT2", "旧标题", 4)
                Id3v2Tag.frame(this, "COMM", "保留注释".toByteArray(StandardCharsets.UTF_8), 4)
            },
            4,
        )
        val replaced = Id3v2Tag.replaceFrames(existing, title = "新标题", artist = null, album = null, cover = null, lyrics = null, version = 4)
        val written = Id3v2Tag.buildTag(replaced!!, 4)

        val parsed = walkFrames(written)
        assertEquals(listOf("TIT2", "COMM"), parsed.map { it.first })
        assertEquals("新标题", textOf(parsed[0].second))
        assertEquals("保留注释", String(parsed[1].second, StandardCharsets.UTF_8))
    }

    @Test
    fun `替换帧追加缺失的帧`() {
        val existing = Id3v2Tag.buildTag(frames { Id3v2Tag.textFrame(this, "TIT2", "标题", 4) }, 4)
        val replaced = Id3v2Tag.replaceFrames(existing, null, null, null, null, lyrics = "新词", version = 4)
        val written = Id3v2Tag.buildTag(replaced!!, 4)
        assertEquals(listOf("TIT2", "USLT"), walkFrames(written).map { it.first })
        assertEquals("新词", Id3v2Tag.readUslt(written, 0))
    }

    @Test
    fun `替换帧只改第一处出现`() {
        // 只替换首次出现，其后同名帧保留
        val existing = Id3v2Tag.buildTag(
            frames {
                Id3v2Tag.textFrame(this, "TIT2", "旧标题", 4)
                Id3v2Tag.textFrame(this, "TIT2", "更旧的标题", 4)
            },
            4,
        )
        val replaced = Id3v2Tag.replaceFrames(existing, title = "新标题", artist = null, album = null, cover = null, lyrics = null, version = 4)
        val parsed = walkFrames(Id3v2Tag.buildTag(replaced!!, 4))
        assertEquals(listOf("TIT2", "TIT2"), parsed.map { it.first })
        assertEquals("新标题", textOf(parsed[0].second))
        assertEquals("更旧的标题", textOf(parsed[1].second))
    }

    @Test
    fun `无可写内容时替换返回空`() {
        assertNull(
            Id3v2Tag.replaceFrames(null, null, null, null, null, null, version = 4)
        )
    }

    // 帧解析

    @Test
    fun `USLT 在 v4 写 UTF-8、v3 写 UTF-16`() {
        val v4 = Id3v2Tag.buildTag(frames { Id3v2Tag.usltFrame(this, "第一行\n第二行", 4) }, 4)
        assertEquals("第一行\n第二行", Id3v2Tag.readUslt(v4, 0))
        // v2.3 无 UTF-8，须用 UTF-16
        val v3 = Id3v2Tag.buildTag(frames { Id3v2Tag.usltFrame(this, "第一行", 3) }, 3)
        assertEquals("第一行", Id3v2Tag.readUslt(v3, 0))
    }

    @Test
    fun `文本帧在 v4 写 UTF-8、v3 写 UTF-16`() {
        val v4 = Id3v2Tag.buildTag(
            frames {
                Id3v2Tag.textFrame(this, "TIT2", "标题", 4)
                Id3v2Tag.textFrame(this, "TPE1", "艺术家", 4)
                Id3v2Tag.textFrame(this, "TALB", "专辑", 4)
            },
            4,
        )
        assertEquals("标题", Id3v2Tag.readTextFrame(v4, 0, "TIT2"))
        assertEquals("艺术家", Id3v2Tag.readTextFrame(v4, 0, "TPE1"))
        assertEquals("专辑", Id3v2Tag.readTextFrame(v4, 0, "TALB"))
        // v2.3 文本为带 BOM 的 UTF-16
        val v3 = Id3v2Tag.buildTag(frames { Id3v2Tag.textFrame(this, "TIT2", "标题", 3) }, 3)
        assertEquals("标题", Id3v2Tag.readTextFrame(v3, 0, "TIT2"))
    }

    @Test
    fun `无对应帧时不产出文本帧`() {
        val tag = Id3v2Tag.buildTag(frames { Id3v2Tag.textFrame(this, "TIT2", "标题", 4) }, 4)
        assertNull(Id3v2Tag.readTextFrame(tag, 0, "TPE1"))
        assertNull(Id3v2Tag.readTextFrame(tag, 0, "TALB"))
    }

    @Test
    fun `APIC 跳过 MIME 与描述字段`() {
        val cover = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 1, 2, 3, 4)
        val tag = Id3v2Tag.buildTag(frames { Id3v2Tag.apicFrame(this, cover, 4) }, 4)
        assertEquals(cover.toList(), Id3v2Tag.readApic(tag, 0)!!.toList())
    }

    @Test
    fun `无对应帧时不产出 APIC`() {
        val tag = Id3v2Tag.buildTag(frames { Id3v2Tag.textFrame(this, "TIT2", "标题", 4) }, 4)
        assertNull(Id3v2Tag.readApic(tag, 0))
    }

    // 扩展字段

    @Test
    fun `扩展字段按标准帧写出`() {
        val fields = TrackTagFields.build {
            put(TagField.ALBUM_ARTIST, "专辑艺术家")
            put(TagField.DATE, "2008-10-22")
            put(TagField.GENRE, "流派")
            put(TagField.TRACK_NUMBER, "3/12")
            put(TagField.DISC_NUMBER, "1/2")
            put(TagField.LYRICIST, "作词人")
            put(TagField.COMPOSER, "作曲人")
            put(TagField.COPYRIGHT, "版权")
            put(TagField.COMMENT, "备注")
            put(TagField.RATING, "4")
            put(TagField.REPLAY_GAIN_TRACK_GAIN, "-7.5 dB")
        }
        val tag = Id3v2Tag.buildTag(Id3v2Tag.replaceFrames(null, fields, null, removeCover = false, version = 4)!!, 4)

        // 各字段落位到对应帧标识
        val ids = walkFrames(tag).map { it.first }
        assertTrue(
            ids.containsAll(
                listOf("TPE2", "TDRC", "TCON", "TRCK", "TPOS", "TEXT", "TCOM", "TCOP", "COMM", "POPM", "TXXX"),
            ),
        )
        // 应用读取端取回同样的值
        val readBack = Id3v2Tag.readFields(tag, 0)
        assertEquals("专辑艺术家", readBack[TagField.ALBUM_ARTIST])
        assertEquals("2008-10-22", readBack[TagField.DATE])
        assertEquals("流派", readBack[TagField.GENRE])
        assertEquals("3/12", readBack[TagField.TRACK_NUMBER])
        assertEquals("1/2", readBack[TagField.DISC_NUMBER])
        assertEquals("作词人", readBack[TagField.LYRICIST])
        assertEquals("作曲人", readBack[TagField.COMPOSER])
        assertEquals("版权", readBack[TagField.COPYRIGHT])
        assertEquals("备注", readBack[TagField.COMMENT])
        assertEquals("4", readBack[TagField.RATING])
        assertEquals("-7.5 dB", readBack[TagField.REPLAY_GAIN_TRACK_GAIN])
    }

    @Test
    fun `日期在 v3 用年份帧并可读回`() {
        val fields = TrackTagFields.build { put(TagField.DATE, "2008") }
        val tag = Id3v2Tag.buildTag(Id3v2Tag.replaceFrames(null, fields, null, removeCover = false, version = 3)!!, 3)
        // v2.3 无 TDRC，日期写 TYER
        assertTrue(tag.asAscii().contains("TYER"))
        assertEquals("2008", Id3v2Tag.readFields(tag, 0)[TagField.DATE])
    }

    @Test
    fun `ReplayGain 只替换自身的自定义帧`() {
        // 他人 TXXX 帧须原样保留
        val other = byteArrayOf(3) + "OTHER".toByteArray(StandardCharsets.UTF_8) + byteArrayOf(0) +
            "保留值".toByteArray(StandardCharsets.UTF_8)
        val existing = Id3v2Tag.buildTag(
            ByteArrayOutputStream().also { Id3v2Tag.frame(it, "TXXX", other, 4) }.toByteArray(),
            4,
        )
        val fields = TrackTagFields.build { put(TagField.REPLAY_GAIN_TRACK_GAIN, "-7.5 dB") }
        val tag = Id3v2Tag.buildTag(Id3v2Tag.replaceFrames(existing, fields, null, removeCover = false, version = 4)!!, 4)

        assertEquals("-7.5 dB", Id3v2Tag.readTxxx(tag, 0, "REPLAYGAIN_TRACK_GAIN"))
        assertEquals("保留值", Id3v2Tag.readTxxx(tag, 0, "OTHER"))
    }

    @Test
    fun `ReplayGain 在 v3 用 UTF-16 且可读回`() {
        // v2.3 没有 UTF-8，描述符与值都是 UTF-16，结尾是两个 0 字节
        val fields = TrackTagFields.build {
            put(TagField.REPLAY_GAIN_TRACK_GAIN, "-7.21 dB")
            put(TagField.REPLAY_GAIN_TRACK_PEAK, "0.987654")
            put(TagField.REPLAY_GAIN_REFERENCE_LOUDNESS, "-18.00 LUFS")
        }
        val tag = Id3v2Tag.buildTag(
            Id3v2Tag.replaceFrames(null, fields, null, removeCover = false, version = 3)!!,
            3,
        )
        assertEquals("-7.21 dB", Id3v2Tag.readTxxx(tag, 0, "REPLAYGAIN_TRACK_GAIN"))

        // 描述符结尾不能按单字节扫描：字符高位 0 与结尾首字节会拼成假结尾
        val readBack = Id3v2Tag.readFields(tag, 0)
        assertEquals("-7.21 dB", readBack[TagField.REPLAY_GAIN_TRACK_GAIN])
        assertEquals("0.987654", readBack[TagField.REPLAY_GAIN_TRACK_PEAK])
        assertEquals("-18.00 LUFS", readBack[TagField.REPLAY_GAIN_REFERENCE_LOUDNESS])
    }

    @Test
    fun `v3 自定义帧描述符非空时取值不错位`() {
        val other = byteArrayOf(1) + byteArrayOf(0xff.toByte(), 0xfe.toByte()) +
            "OTHER".toByteArray(StandardCharsets.UTF_16LE) + byteArrayOf(0, 0) +
            byteArrayOf(0xff.toByte(), 0xfe.toByte()) + "保留值".toByteArray(StandardCharsets.UTF_16LE)
        val tag = Id3v2Tag.buildTag(
            frames { Id3v2Tag.frame(this, "TXXX", other, 3) },
            3,
        )
        assertEquals("保留值", Id3v2Tag.readTxxx(tag, 0, "OTHER"))
    }

    @Test
    fun `未改动字段保留原帧`() {
        // 只写标题，其余帧不得抹掉
        val existingFields = TrackTagFields.build {
            put(TagField.TITLE, "旧标题")
            put(TagField.GENRE, "流派")
            put(TagField.COMMENT, "备注")
        }
        val existing = Id3v2Tag.buildTag(Id3v2Tag.replaceFrames(null, existingFields, null, removeCover = false, version = 4)!!, 4)
        val changed = TrackTagFields.build { put(TagField.TITLE, "新标题") }
        val tag = Id3v2Tag.buildTag(Id3v2Tag.replaceFrames(existing, changed, null, removeCover = false, version = 4)!!, 4)

        val readBack = Id3v2Tag.readFields(tag, 0)
        assertEquals("新标题", readBack[TagField.TITLE])
        assertEquals("流派", readBack[TagField.GENRE])
        assertEquals("备注", readBack[TagField.COMMENT])
    }

    @Test
    fun `封面未改动时保留、移除时丢弃`() {
        val cover = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xe0.toByte(), 1, 2, 3, 4)
        val withCover = Id3v2Tag.buildTag(
            Id3v2Tag.replaceFrames(
                null,
                TrackTagFields.build { put(TagField.TITLE, "标题") },
                cover,
                removeCover = false,
                version = 4,
            )!!,
            4,
        )
        assertArrayEquals(cover, Id3v2Tag.readApic(withCover, 0))

        // 未涉及封面时既有封面须保留
        val kept = Id3v2Tag.buildTag(
            Id3v2Tag.replaceFrames(
                withCover,
                TrackTagFields.build { put(TagField.TITLE, "改标题") },
                null,
                removeCover = false,
                version = 4,
            )!!,
            4,
        )
        assertArrayEquals(cover, Id3v2Tag.readApic(kept, 0))

        // 删封面丢弃 APIC 帧
        val dropped = Id3v2Tag.buildTag(
            Id3v2Tag.replaceFrames(
                withCover,
                TrackTagFields.build { put(TagField.TITLE, "改标题") },
                null,
                removeCover = true,
                version = 4,
            )!!,
            4,
        )
        assertNull(Id3v2Tag.readApic(dropped, 0))
        assertEquals("改标题", Id3v2Tag.readTextFrame(dropped, 0, "TIT2"))
    }

    @Test
    fun `v4 扩展头大小含自身长度字段`() {
        // v2.4 扩展头长度含自身 4 字节
        val album = frames { Id3v2Tag.textFrame(this, "TALB", "必须保留", 4) }
        val extended = byteArrayOf(0, 0, 0, 6, 1, 0)
        val content = extended + album
        val tag = ByteArray(10 + content.size).also { out ->
            "ID3".toByteArray(StandardCharsets.US_ASCII).copyInto(out)
            out[3] = 4
            out[5] = 0x40
            Id3v2Tag.syncsafeBytes(content.size).copyInto(out, 6)
            content.copyInto(out, 10)
        }

        val rewritten = Id3v2Tag.buildTag(
            Id3v2Tag.replaceFrames(tag, title = "新标题", artist = null, album = null, cover = null, lyrics = null, version = 4)!!,
            4,
        )
        assertEquals("新标题", Id3v2Tag.readTextFrame(rewritten, 0, "TIT2"))
        assertEquals("必须保留", Id3v2Tag.readTextFrame(rewritten, 0, "TALB"))
    }

    @Test
    fun `v3 全局去同步在重写前还原`() {
        // 先还原去同步字节，否则 PRIV 帧被截断
        val original = byteArrayOf(0x12, 0xFF.toByte(), 0xE0.toByte(), 0x34)
        val frame = frames { Id3v2Tag.frame(this, "PRIV", original, 3) }
        val stuffed = ByteArrayOutputStream().also { out ->
            frame.forEachIndexed { index, value ->
                out.write(value.toInt())
                if (value == 0xFF.toByte() && index + 1 < frame.size) out.write(0)
            }
        }.toByteArray()
        val tag = Id3v2Tag.buildTag(stuffed, 3, flags = 0x80)
        val rewritten = Id3v2Tag.buildTag(
            Id3v2Tag.replaceFrames(tag, title = "新标题", artist = null, album = null, cover = null, lyrics = null, version = 3)!!,
            3,
        )
        assertEquals("新标题", Id3v2Tag.readTextFrame(rewritten, 0, "TIT2"))
        val keptPriv = walkV3Frames(rewritten).first { it.first == "PRIV" }.second
        assertArrayEquals(original, keptPriv)
    }

    private fun frames(block: ByteArrayOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().apply(block).toByteArray()

    /** 独立遍历帧，不复用被测解析，避免同错同通过 */
    private fun walkFrames(tag: ByteArray): List<Pair<String, ByteArray>> {
        val declared = declaredSize(tag)
        val end = (10 + declared).coerceAtMost(tag.size)
        val result = mutableListOf<Pair<String, ByteArray>>()
        var p = 10
        while (p + 10 <= end) {
            val id = String(tag, p, 4, StandardCharsets.ISO_8859_1)
            if (!id.all { it in 'A'..'Z' || it in '0'..'9' }) break
            val length = declaredSizeAt(tag, p + 4)
            if (p + 10 + length > end) break
            result += id to tag.copyOfRange(p + 10, p + 10 + length)
            p += 10 + length
        }
        return result
    }

    // v2.3 帧长度为大端 32 位
    private fun walkV3Frames(tag: ByteArray): List<Pair<String, ByteArray>> {
        val end = (10 + declaredSize(tag)).coerceAtMost(tag.size)
        val result = mutableListOf<Pair<String, ByteArray>>()
        var p = 10
        while (p + 10 <= end) {
            val id = String(tag, p, 4, StandardCharsets.ISO_8859_1)
            if (!id.all { it in 'A'..'Z' || it in '0'..'9' }) break
            val length = ((tag[p + 4].toInt() and 0xFF) shl 24) or
                ((tag[p + 5].toInt() and 0xFF) shl 16) or
                ((tag[p + 6].toInt() and 0xFF) shl 8) or
                (tag[p + 7].toInt() and 0xFF)
            if (length < 0 || p + 10 + length > end) break
            result += id to tag.copyOfRange(p + 10, p + 10 + length)
            p += 10 + length
        }
        return result
    }

    private fun declaredSize(tag: ByteArray): Int = declaredSizeAt(tag, 6)

    private fun declaredSizeAt(tag: ByteArray, at: Int): Int =
        (tag[at].toInt() and 0x7f shl 21) or (tag[at + 1].toInt() and 0x7f shl 14) or
            (tag[at + 2].toInt() and 0x7f shl 7) or (tag[at + 3].toInt() and 0x7f)

    /** 首字节为编码号，末尾一字节 0 结尾 */
    private fun textOf(data: ByteArray): String {
        assertEquals(3, data[0].toInt() and 0xFF)
        return String(data, 1, data.size - 2, StandardCharsets.UTF_8)
    }

    // 以单字节编码转文本，便于搜索帧标识
    private fun ByteArray.asAscii(): String = String(this, StandardCharsets.ISO_8859_1)
}
