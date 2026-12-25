package com.yichao.evilgodxu.data.music.analysis

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// 头部定位：元数据块（尤其内嵌封面）再长也要一次跳过，流必须停在首帧开头
class FlacStreamHeaderTest {

    private val audioFrame = byteArrayOf(0xFF.toByte(), 0xF8.toByte(), 0x69, 0x18, 0x00, 0x00)

    private fun metadataBlock(type: Int, body: ByteArray, last: Boolean): ByteArray {
        val head = byteArrayOf(((if (last) 0x80 else 0) or type).toByte()) +
            byteArrayOf(
                ((body.size shr 16) and 0xFF).toByte(),
                ((body.size shr 8) and 0xFF).toByte(),
                (body.size and 0xFF).toByte(),
            )
        return head + body
    }

    private fun flac(bigCoverBytes: Int, withId3: Boolean): ByteArray {
        val out = ArrayList<Byte>()
        if (withId3) {
            // ID3v2.3，标签体 6 字节，无 footer
            val id3 = byteArrayOf(
                'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0, 0, 0, 0, 6,
            )
            for (byte in id3) out.add(byte)
            repeat(6) { out.add(0x41) }
        }
        for (byte in "fLaC".toByteArray(Charsets.US_ASCII)) out.add(byte)
        for (byte in metadataBlock(type = 0, body = ByteArray(34), last = false)) out.add(byte)
        for (byte in metadataBlock(type = 6, body = ByteArray(bigCoverBytes) { 0x55 }, last = true)) {
            out.add(byte)
        }
        for (byte in audioFrame) out.add(byte)
        return out.toByteArray()
    }

    @Test
    fun `跳过超长封面块后停在首帧`() {
        val data = flac(bigCoverBytes = 2 shl 20, withId3 = false)
        val input = ByteArrayInputStream(data)
        val offset = FlacStreamHeader.seekFirstFrame(input)
        assertEquals("偏移应等于文件长度减去一帧", (data.size - audioFrame.size).toLong(), offset)
        // 流位置必须真的停在帧头，后续按窗口读才接得上
        assertEquals(0xFF, input.read())
    }

    @Test
    fun `带 ID3 标签时一并跳过`() {
        val data = flac(bigCoverBytes = 1024, withId3 = true)
        val input = ByteArrayInputStream(data)
        val offset = FlacStreamHeader.seekFirstFrame(input)
        assertEquals((data.size - audioFrame.size).toLong(), offset)
        assertEquals(0xFF, input.read())
    }

    @Test
    fun `不是 FLAC 流返回负值`() {
        val data = "OggS".toByteArray(Charsets.US_ASCII) + ByteArray(64)
        assertEquals(-1L, FlacStreamHeader.seekFirstFrame(ByteArrayInputStream(data)))
    }

    @Test
    fun `块体长度超过文件时返回负值`() {
        val truncated = flac(bigCoverBytes = 4096, withId3 = false).copyOf(64)
        assertTrue(FlacStreamHeader.seekFirstFrame(ByteArrayInputStream(truncated)) < 0)
    }
}
