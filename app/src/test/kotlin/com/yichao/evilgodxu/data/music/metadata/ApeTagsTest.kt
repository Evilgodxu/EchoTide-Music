package com.yichao.evilgodxu.data.music.metadata

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** APEv2 标签解析与重写：按规范手工布字节与真实生成往返互验 */
class ApeTagsTest {

    private val cover = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4)
    private val lyrics = "[00:01.00]APE 第一行\n[00:03.00]APE 第二行"

    @Test
    fun `手工 APEv2 尾标签按规范读出字段、歌词与封面`() {
        val audio = ByteArray(64) { it.toByte() }
        val tag = encodeItems(
            textItem("Title", "旧标题"),
            textItem("Artist", "歌手"),
            textItem("Album", "专辑"),
            textItem("Year", "2024"),
            textItem("Track", "3/12"),
            textItem("REPLAYGAIN_TRACK_GAIN", "-6.50 dB"),
            textItem("Lyrics", lyrics),
            binaryItem("Cover Art (Front)", ("cover.jpg\u0000").toByteArray() + cover),
        )
        val file = audio + tag
        val tail = file.copyOfRange(file.size - 40, file.size)
        val tailOffset = (file.size - 40).toLong()
        val parsed = ApeTags.readTag(tail, tailOffset) { offset, count ->
            file.copyOfRange(offset.toInt(), offset.toInt() + count)
        }
        assertNotNull(parsed)
        val fields = ApeTags.readFields(parsed!!)!!
        assertEquals("旧标题", fields[TagField.TITLE])
        assertEquals("歌手", fields[TagField.ARTIST])
        assertEquals("专辑", fields[TagField.ALBUM])
        assertEquals("2024", fields[TagField.DATE])
        assertEquals("3/12", fields[TagField.TRACK_NUMBER])
        assertEquals("-6.50 dB", fields[TagField.REPLAY_GAIN_TRACK_GAIN])
        assertEquals(lyrics, ApeTags.readLyrics(parsed))
        assertArrayEquals(cover, ApeTags.readCover(parsed))
    }

    @Test
    fun `重写覆盖字段与封面并保留未知条目`() {
        val audio = ByteArray(100) { (it * 3).toByte() }
        val existing = encodeItems(
            textItem("Title", "旧标题"),
            textItem("CustomKey", "保留我"),
            textItem("Album Artist", "旧专辑艺人"),
            binaryItem("Cover Art (Front)", ("old.jpg\u0000").toByteArray() + cover),
        )
        val sourceBytes = audio + existing
        val fields = TrackTagFields.build {
            put(TagField.TITLE, "新标题")
            put(TagField.ARTIST, "新歌手")
            put(TagField.LYRICS, lyrics)
            put(TagField.REPLAY_GAIN_TRACK_GAIN, "-3.20 dB")
        }
        val plan = ApeTags.plan(ByteArrayTagSource(sourceBytes), fields, cover, removeCover = false)
        assertNotNull(plan)
        val rewritten = plan!!.materialize(sourceBytes)
        assertTrue(rewritten.size > audio.size)
        // 音频躯干逐字节保留
        assertArrayEquals(audio, rewritten.copyOfRange(0, audio.size))
        // 尾部为 APEv2：魔数、版本与大小与文件对得上
        val footerAt = rewritten.size - 32
        assertEquals("APETAGEX", String(rewritten, footerAt, 8, StandardCharsets.US_ASCII))
        assertEquals(2000, u32(rewritten, footerAt + 8))
        assertEquals(rewritten.size - audio.size, u32(rewritten, footerAt + 12))

        val tag = ApeTags.readTag(rewritten, 0L, null)!!
        val readBack = ApeTags.readFields(tag)!!
        assertEquals("新标题", readBack[TagField.TITLE])
        assertEquals("新歌手", readBack[TagField.ARTIST])
        assertEquals("旧专辑艺人", readBack[TagField.ALBUM_ARTIST])
        assertEquals(lyrics, readBack[TagField.LYRICS])
        assertEquals("-3.20 dB", readBack[TagField.REPLAY_GAIN_TRACK_GAIN])
        assertEquals(lyrics, ApeTags.readLyrics(tag))
        assertArrayEquals(cover, ApeTags.readCover(tag))
        // 旧 Title 条目被替换、未知条目仍在
        assertEquals(1, tag.items.count { it.key.equals("Title", ignoreCase = true) })
        assertEquals("保留我", tag.text("CustomKey"))
        assertEquals(1, tag.items.count { it.key.equals("Cover Art (Front)", ignoreCase = true) })
    }

    @Test
    fun `空串清除字段且删除封面后无残留`() {
        val audio = ByteArray(48) { 7 }
        val existing = encodeItems(
            textItem("Title", "旧标题"),
            textItem("Artist", "旧歌手"),
            binaryItem("Cover Art (Front)", ("old.jpg\u0000").toByteArray() + cover),
        )
        val sourceBytes = audio + existing
        val fields = TrackTagFields.build {
            put(TagField.TITLE, "")
            put(TagField.GENRE, "Rock")
        }
        val plan = ApeTags.plan(ByteArrayTagSource(sourceBytes), fields, cover = null, removeCover = true)!!
        val rewritten = plan.materialize(sourceBytes)
        val tag = ApeTags.readTag(rewritten, 0L, null)!!
        val readBack = ApeTags.readFields(tag)!!
        assertNull(readBack[TagField.TITLE])
        assertEquals("旧歌手", readBack[TagField.ARTIST])
        assertEquals("Rock", readBack[TagField.GENRE])
        assertNull(ApeTags.readCover(tag))
        assertTrue(tag.items.none { it.key.startsWith("Cover Art (", ignoreCase = true) })
    }

    @Test
    fun `字段全部清空后剥除整段标签且无标签文件保持原样`() {
        val audio = ByteArray(40) { 1 }
        val sourceBytes = audio + encodeItems(textItem("Title", "旧标题"))
        val cleared = TrackTagFields.build { put(TagField.TITLE, "") }
        val stripped = ApeTags.plan(ByteArrayTagSource(sourceBytes), cleared, null, removeCover = false)!!
            .materialize(sourceBytes)
        assertArrayEquals(audio, stripped)

        val plainSource = ByteArrayTagSource(audio)
        val untouched = ApeTags.plan(plainSource, TrackTagFields.EMPTY, null, removeCover = false)!!
            .materialize(audio)
        assertArrayEquals(audio, untouched)
    }

    @Test
    fun `非法尾标签返回空而不误解析音频`() {
        val fakeFooter = ByteArray(32)
        "APETAGEX".toByteArray().copyInto(fakeFooter)
        putU32(fakeFooter, 8, 2000)
        putU32(fakeFooter, 12, 8) // 小于 footer 自身
        assertNull(ApeTags.readTag(fakeFooter, 0L, null))
        assertNull(ApeTags.readTag(ByteArray(16), 0L, null))
    }

    private fun textItem(key: String, value: String) =
        ApeTags.Item(key, 0, value.toByteArray(StandardCharsets.UTF_8))

    private fun binaryItem(key: String, value: ByteArray) =
        ApeTags.Item(key, 2, value)

    private fun encodeItems(vararg items: ApeTags.Item): ByteArray {
        val body = ByteArrayOutputStream()
        items.forEach { item ->
            body.write(intLe(item.value.size))
            body.write(intLe(item.flags))
            body.write(item.key.toByteArray(StandardCharsets.ISO_8859_1))
            body.write(0)
            body.write(item.value)
        }
        val bodyBytes = body.toByteArray()
        val total = bodyBytes.size + 32
        val footer = ByteArray(32)
        "APETAGEX".toByteArray().copyInto(footer)
        putU32(footer, 8, 2000)
        putU32(footer, 12, total)
        putU32(footer, 16, items.size)
        putU32(footer, 20, 0)
        return bodyBytes + footer
    }

    private fun intLe(value: Int) = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value ushr 8) and 0xFF).toByte(),
        ((value ushr 16) and 0xFF).toByte(),
        ((value ushr 24) and 0xFF).toByte(),
    )

    private fun putU32(target: ByteArray, at: Int, value: Int) {
        intLe(value).copyInto(target, at)
    }

    private fun u32(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xFF) or
            ((bytes[at + 1].toInt() and 0xFF) shl 8) or
            ((bytes[at + 2].toInt() and 0xFF) shl 16) or
            ((bytes[at + 3].toInt() and 0xFF) shl 24)
}