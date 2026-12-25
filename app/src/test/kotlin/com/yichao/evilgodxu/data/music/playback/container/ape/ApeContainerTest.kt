package com.yichao.evilgodxu.data.music.playback.container.ape

import com.yichao.evilgodxu.data.music.playback.format.ContainerHeaderParser
import com.yichao.evilgodxu.data.music.playback.audio.bitDepth
import com.yichao.evilgodxu.data.music.playback.container.ApeStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.DemuxException
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.MemorySource
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** APE 容器解析与帧包对齐：合成描述符、寻址表与帧字节，不依赖 native 解码 */
class ApeContainerTest {

    @Test
    fun `标准 APE 描述符可被容器与头解析识别`() {
        val bytes = apeFile()
        val source = MemorySource(bytes)
        val demuxer = ApeContainer.open(source)!!
        val format = demuxer.info.format
        assertTrue(format is ApeStreamFormat)
        format as ApeStreamFormat
        assertEquals(44_100, format.sampleRate)
        assertEquals(2, format.channelCount)
        assertEquals(16, format.bitsPerSample)
        assertEquals(4000, format.compressionLevel)
        assertEquals(2, format.totalFrames)
        assertEquals(1024, format.blocksPerFrame)
        assertEquals(512, format.finalFrameBlocks)
        assertEquals(1536L, format.totalSamples)
        assertEquals(7, format.maxFrameBytes)
        assertEquals(1536L * 1_000_000L / 44_100L, demuxer.info.durationUs)

        val parsed = ContainerHeaderParser.parse(bytes, 0L, bytes.size.toLong())!!
        assertEquals(44_100, parsed.sampleRate)
        assertEquals(16, parsed.bitDepth)
        assertEquals(2, parsed.channels)
        assertEquals("APE", parsed.codecName)
        assertEquals(1536L * 1_000_000L / 44_100L, parsed.durationUs)
    }

    @Test
    fun `帧包按字对齐携带前缀与帧样本数`() {
        val demuxer = ApeContainer.open(MemorySource(apeFile()))!!
        val format = demuxer.info.format as ApeStreamFormat
        val packet = PacketBuffer(ByteBuffer.allocateDirect(format.maxFrameBytes + 16))

        assertEquals(DemuxRead.Packet, demuxer.read(packet))
        val first = packet.payload
        assertEquals(0, first.get(0).toInt() and 0xFF)
        assertEquals(1024, leInt(first, 1))
        assertEquals(5 + 5 + 4, first.limit())
        assertEquals(FRAME0[0], first.get(5))

        assertEquals(DemuxRead.Packet, demuxer.read(packet))
        val second = packet.payload
        assertEquals(1, second.get(0).toInt() and 0xFF)
        assertEquals(512, leInt(second, 1))
        assertEquals(5 + 8 + 4, second.limit())
        // 帧起点在字内偏移 1，包首带上上一帧末字节，再是当前帧
        assertEquals(FRAME0[4], second.get(5))
        for (index in FRAME1.indices) assertEquals(FRAME1[index], second.get(6 + index))
        assertEquals(0, second.get(second.limit() - 1).toInt())
        assertEquals(0, second.get(second.limit() - 2).toInt())

        assertEquals(DemuxRead.EndOfStream, demuxer.read(packet))
    }

    @Test
    fun `寻址落到帧边界且末尾限幅`() {
        val demuxer = ApeContainer.open(MemorySource(apeFile()))!!
        val index = demuxer.seekIndex
        assertTrue(index.isSeekable)
        val start = index.resolve(0L)
        assertEquals(84L, start.byteOffset)
        assertTrue(start.exact)
        val second = index.resolve(30_000L)
        assertEquals(89L, second.byteOffset)
        assertEquals(1024L * 1_000_000L / 44_100L, second.timeUs)
        val end = index.resolve(10_000_000L)
        assertEquals(89L, end.byteOffset)

        demuxer.seek(30_000L)
        val format = demuxer.info.format as ApeStreamFormat
        val packet = PacketBuffer(ByteBuffer.allocateDirect(format.maxFrameBytes + 16))
        assertEquals(DemuxRead.Packet, demuxer.read(packet))
        assertEquals(512, leInt(packet.payload, 1))
        assertEquals(DemuxRead.EndOfStream, demuxer.read(packet))
    }

    @Test
    fun `带前缀的 APE 按描述符起点换算绝对偏移`() {
        val prefix = ByteArray(13) { 0x55 }
        val bytes = prefix + apeFile()
        val demuxer = ApeContainer.open(MemorySource(bytes))!!
        assertEquals(prefix.size + 84L, demuxer.info.dataStartOffset)
        val target = demuxer.seekIndex.resolve(0L)
        assertEquals(prefix.size + 84L, target.byteOffset)
        demuxer.seek(30_000L)
        val format = demuxer.info.format as ApeStreamFormat
        val packet = PacketBuffer(ByteBuffer.allocateDirect(format.maxFrameBytes + 16))
        assertEquals(DemuxRead.Packet, demuxer.read(packet))
        assertEquals(1, packet.payload.get(0).toInt() and 0xFF)
    }

    @Test
    fun `旧版本 APE 明确报不支持`() {
        val bytes = apeFile(version = 3970)
        try {
            ApeContainer.open(MemorySource(bytes))
            fail("应拒绝旧版本 APE")
        } catch (expected: DemuxException.UnsupportedContainer) {
            assertTrue(expected.message.orEmpty().contains("3.99"))
        }
    }

    @Test
    fun `帧偏移越界按损坏容器拒绝`() {
        val bytes = apeFile()
        // 篡改第二帧偏移使其超出帧数据区
        putU32(bytes, 80, 999)
        try {
            ApeContainer.open(MemorySource(bytes))
            fail("应拒绝越界帧表")
        } catch (expected: DemuxException.MalformedContainer) {
            assertTrue(expected.message.orEmpty().isNotBlank())
        }
    }

    private fun leInt(bytes: ByteBuffer, at: Int): Int {
        val copy = ByteArray(4)
        for (i in 0 until 4) copy[i] = bytes.get(at + i)
        return (copy[0].toInt() and 0xFF) or ((copy[1].toInt() and 0xFF) shl 8) or
            ((copy[2].toInt() and 0xFF) shl 16) or ((copy[3].toInt() and 0xFF) shl 24)
    }

    companion object {
        private val FRAME0 = byteArrayOf(1, 2, 3, 4, 5)
        private val FRAME1 = byteArrayOf(6, 7, 8, 9, 10, 11, 12)

        fun apeFile(version: Int = 3990): ByteArray {
            val descriptorBytes = 52
            val headerBytes = 24
            val totalFrames = 2
            val seekTableBytes = totalFrames * 4
            val frameDataStart = descriptorBytes + headerBytes + seekTableBytes
            val frameData = FRAME0 + FRAME1
            val bytes = ByteArray(frameDataStart + frameData.size)
            "MAC ".toByteArray().copyInto(bytes, 0)
            putU16(bytes, 4, version)
            putU16(bytes, 6, 13510)
            putU32(bytes, 8, descriptorBytes)
            putU32(bytes, 12, headerBytes)
            putU32(bytes, 16, seekTableBytes)
            putU32(bytes, 20, 0)
            putU32(bytes, 24, frameData.size.toLong())
            putU32(bytes, 28, 0)
            // APE_HEADER 紧跟在 52 字节描述符后
            putU16(bytes, 52, 4000) // 压缩等级
            putU16(bytes, 54, 0) // formatFlags
            putU32(bytes, 56, 1024)
            putU32(bytes, 60, 512)
            putU32(bytes, 64, totalFrames)
            putU16(bytes, 68, 16) // bits
            putU16(bytes, 70, 2) // channels
            putU32(bytes, 72, 44_100)
            putU32(bytes, 76, frameDataStart)
            putU32(bytes, 80, frameDataStart + FRAME0.size)
            frameData.copyInto(bytes, frameDataStart)
            return bytes
        }

        private fun putU16(target: ByteArray, at: Int, value: Int) {
            target[at] = (value and 0xFF).toByte()
            target[at + 1] = ((value ushr 8) and 0xFF).toByte()
        }

        private fun putU32(target: ByteArray, at: Int, value: Int) = putU32(target, at, value.toLong())

        private fun putU32(target: ByteArray, at: Int, value: Long) {
            target[at] = (value and 0xFF).toByte()
            target[at + 1] = ((value ushr 8) and 0xFF).toByte()
            target[at + 2] = ((value ushr 16) and 0xFF).toByte()
            target[at + 3] = ((value ushr 24) and 0xFF).toByte()
        }
    }
}