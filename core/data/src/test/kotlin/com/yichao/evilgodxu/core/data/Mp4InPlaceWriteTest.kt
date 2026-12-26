package com.yichao.evilgodxu.core.data

import com.yichao.evilgodxu.core.data.metadata.FileTagSource
import com.yichao.evilgodxu.core.data.metadata.Mp4TagReader
import com.yichao.evilgodxu.core.data.metadata.MusicMetadataWriter
import com.yichao.evilgodxu.core.data.metadata.TagField
import com.yichao.evilgodxu.core.data.metadata.TrackTagFields
import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 本地 MP4 原位写标签：不搬运 mdat，只替换或追加 moov */
class Mp4InPlaceWriteTest {

    @Test
    fun `moov 在前时追加新 moov 并释放旧 moov，视频数据不动`() {
        val mdatBody = ByteArray(64 * 1024) { (it % 251).toByte() }
        "HEAD".toByteArray(Charsets.US_ASCII).copyInto(mdatBody, 0)
        "TAIL".toByteArray(Charsets.US_ASCII).copyInto(mdatBody, mdatBody.size - 4)
        val original = buildMp4(moovFirst = true, mdatBody = mdatBody)
        val work = File(tempDir(), "video-moov-first.mp4").apply { writeBytes(original) }
        try {
            val fields = TrackTagFields.build {
                put(TagField.TITLE, "视频标题")
                put(TagField.ARTIST, "视频艺术家")
            }
            assertTrue(MusicMetadataWriter.rewriteFileInPlace(work, fields))
            val after = work.readBytes()
            // 旧 moov 原地改为 free，新 moov 追加到文件尾；mdat 起点与内容原样保留
            val ftypBytes = 8 + 4 + 16
            assertEquals("free", String(after, ftypBytes + 4, 4, Charsets.ISO_8859_1))
            assertTrue(after.size > original.size)
            val mdatBodyOffset = original.indexOfAscii("HEAD")
            assertTrue(mdatBodyOffset >= 0)
            assertArrayEquals(
                "mdat 内容或偏移被改动",
                mdatBody,
                after.copyOfRange(mdatBodyOffset, mdatBodyOffset + mdatBody.size),
            )
            val tags = readTags(work)
            assertEquals("视频标题", tags?.get(TagField.TITLE))
            assertEquals("视频艺术家", tags?.get(TagField.ARTIST))

            // 二次写入只重写尾部 moov，不再继续增长整个文件
            val second = TrackTagFields.build { put(TagField.ARTIST, "新艺术家") }
            assertTrue(MusicMetadataWriter.rewriteFileInPlace(work, second))
            val afterSecond = work.readBytes()
            assertTrue("二次写入不应再复制或增长媒体数据", afterSecond.size - after.size < 1024)
            val tagsSecond = readTags(work)
            assertEquals("视频标题", tagsSecond?.get(TagField.TITLE))
            assertEquals("新艺术家", tagsSecond?.get(TagField.ARTIST))
        } finally {
            work.delete()
        }
    }

    @Test
    fun `moov 在末尾时直接替换尾部 moov，不改变 mdat`() {
        val mdatBody = ByteArray(32 * 1024) { (it % 239).toByte() }
        "HEAD".toByteArray(Charsets.US_ASCII).copyInto(mdatBody, 0)
        val original = buildMp4(moovFirst = false, mdatBody = mdatBody)
        val work = File(tempDir(), "video-moov-last.mp4").apply { writeBytes(original) }
        try {
            val fields = TrackTagFields.build {
                put(TagField.TITLE, "尾部标题")
                put(TagField.ARTIST, "尾部艺术家")
            }
            assertTrue(MusicMetadataWriter.rewriteFileInPlace(work, fields))
            val tags = readTags(work)
            assertEquals("尾部标题", tags?.get(TagField.TITLE))
            assertEquals("尾部艺术家", tags?.get(TagField.ARTIST))
            val after = work.readBytes()
            val mdatOffset = original.indexOfAscii("HEAD") - 8
            assertArrayEquals(
                "mdat 内容被改动",
                mdatBody,
                after.copyOfRange(mdatOffset + 8, mdatOffset + 8 + mdatBody.size),
            )
        } finally {
            work.delete()
        }
    }

    private fun readTags(file: File): TrackTagFields? {
        val source = FileTagSource(file)
        return Mp4TagReader.readFields(source.size) { offset, count -> source.readAt(offset, count) }
    }

    // 最简 MP4：ftyp + [moov] + mdat（moovFirst 决定 moov 位置）
    private fun buildMp4(moovFirst: Boolean, mdatBody: ByteArray): ByteArray {
        val originalIlst = box("ilst", box("©nam", dataAtom("原标题")))
        val meta = box("meta", ByteArray(4) + box("hdlr", ByteArray(8)) + originalIlst)
        val moov = box("moov", box("mvhd", ByteArray(96)) + box("udta", meta))
        val ftyp = box("ftyp", "isom".toByteArray(Charsets.ISO_8859_1) + ByteArray(16))
        val mdat = box("mdat", mdatBody)
        return if (moovFirst) ftyp + moov + mdat else ftyp + mdat + moov
    }

    private fun box(type: String, body: ByteArray): ByteArray =
        ByteBuffer.allocate(4).putInt(body.size + 8).array() +
            type.toByteArray(Charsets.ISO_8859_1) + body

    private fun dataAtom(text: String): ByteArray {
        val payload = text.toByteArray(Charsets.UTF_8)
        val body = ByteBuffer.allocate(4).putInt(1).array() + ByteArray(4) + payload
        return box("data", body)
    }

    private fun ByteArray.indexOfAscii(marker: String): Int {
        val target = marker.toByteArray(Charsets.US_ASCII)
        return (0..(size - target.size)).firstOrNull { start ->
            target.indices.all { this[start + it] == target[it] }
        } ?: -1
    }

    private fun tempDir(): File = File(System.getProperty("java.io.tmpdir"), "yichao-mp4-inplace").apply { mkdirs() }
}