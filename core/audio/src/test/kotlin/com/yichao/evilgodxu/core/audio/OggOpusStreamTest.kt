package com.yichao.evilgodxu.core.audio

import com.yichao.evilgodxu.core.audio.analysis.OggOpusStream
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ogg 直读：跳过 OpusHead 与 OpusTags 后，音频包数应与容器口径一致。
 * 两个夹具各 3 秒、20 ms 一包，共 151 个音频包。
 */
class OggOpusStreamTest {

    @Test
    fun `跳过头部与标签后包数正确`() {
        val file = asset("opus-celt-stereo-128k.opus")
        val buffer = ByteArray(8192)
        var packets = 0
        var first = true
        OggOpusStream(file.absolutePath).use { stream ->
            while (true) {
                val size = stream.next(buffer)
                if (size < 0) break
                if (first) {
                    assertFalse("首个包不应是 OpusHead", startsWith(buffer, size, "OpusHead"))
                    assertFalse("首个包不应是 OpusTags", startsWith(buffer, size, "OpusTags"))
                    assertTrue("音频包不应为空", size > 0)
                    first = false
                }
                packets++
            }
        }
        assertEquals(151, packets)
    }

    @Test
    fun `SILK 单声道素材同样读完`() {
        val file = asset("opus-silk-mono-12k.opus")
        val buffer = ByteArray(8192)
        var packets = 0
        OggOpusStream(file.absolutePath).use { stream ->
            while (stream.next(buffer) >= 0) packets++
        }
        assertEquals(151, packets)
    }

    /**
     * 带封面的 OpusTags 常有几十 KB，超过包缓冲；跳过时不能落拷贝也不能截断流。
     * 同时验证音频包跨页时按 lacing 续段还原。
     */
    @Test
    fun `大标签包跨页跳过且音频包完整`() {
        val head = ByteArray(19) { 0x01 }
        val tags = ByteArray(20_000) { 0x22 }
        val audio = ByteArray(300) { (it % 251).toByte() }
        val file = File.createTempFile("ogg-synthetic", ".opus")
        try {
            file.outputStream().use { out ->
                out.write(page(headerType = BOS_PAGE, sequence = 0, segments = segmentsOf(head.size), body = head))
                out.write(page(headerType = 0, sequence = 1, segments = segmentsOf(tags.size), body = tags))
                // 音频包前半页，255 段表示续到下一页
                out.write(page(0, 2, intArrayOf(255), audio.copyOfRange(0, 255)))
                // 后半页带 continuation 标记，45 段收尾
                out.write(page(CONTINUED_PAGE, 3, intArrayOf(45), audio.copyOfRange(255, 300)))
            }
            OggOpusStream(file.absolutePath).use { stream ->
                val buffer = ByteArray(8192)
                assertEquals(300, stream.next(buffer))
                assertArrayEquals(audio, buffer.copyOf(300))
                assertEquals(-1, stream.next(buffer))
            }
        } finally {
            file.delete()
        }
    }

    private fun page(headerType: Int, sequence: Int, segments: IntArray, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("OggS".toByteArray(Charsets.US_ASCII))
        out.write(0) // version
        out.write(headerType)
        out.write(ByteArray(8)) // granule
        out.write(intLE(1)) // serial
        out.write(intLE(sequence))
        out.write(ByteArray(4)) // crc，解析不校验
        out.write(segments.size)
        segments.forEach { out.write(it) }
        out.write(body)
        return out.toByteArray()
    }

    // 按 lacing 切段：每 255 字节一段，包尾补上不足 255 的最后一段
    private fun segmentsOf(size: Int): IntArray {
        val segments = ArrayList<Int>()
        var remaining = size
        while (remaining >= 255) {
            segments += 255
            remaining -= 255
        }
        segments += remaining
        return segments.toIntArray()
    }

    private fun intLE(value: Int): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value shr 8) and 0xFF).toByte(),
        ((value shr 16) and 0xFF).toByte(),
        ((value shr 24) and 0xFF).toByte(),
    )

    private fun asset(name: String): File =
        File("src/test/resources/audio/$name").also { require(it.exists()) { "缺少夹具 $name" } }

    private fun startsWith(buffer: ByteArray, size: Int, magic: String): Boolean =
        size >= magic.length && magic.indices.all { buffer[it] == magic[it].code.toByte() }

    private companion object {
        const val BOS_PAGE = 0x02
        const val CONTINUED_PAGE = 0x01
    }
}