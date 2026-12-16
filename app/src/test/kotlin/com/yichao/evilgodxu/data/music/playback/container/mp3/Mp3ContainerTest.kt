package com.yichao.evilgodxu.data.music.playback.container.mp3

import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.MemorySource
import com.yichao.evilgodxu.data.music.playback.container.Mp3StreamFormat
import com.yichao.evilgodxu.data.music.playback.container.MpegLayer
import com.yichao.evilgodxu.data.music.playback.container.MpegVersion
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class Mp3ContainerTest {

    @Test
    fun `裸 CBR 逐帧交付并按首帧码率估算时长与定位`() {
        val file = Mp3Fixtures.repeatFrames(8)
        val demuxer = checkNotNull(Mp3Container.open(MemorySource(file)))
        val format = demuxer.info.format as Mp3StreamFormat

        assertEquals(MpegVersion.Mpeg1, format.version)
        assertEquals(MpegLayer.Layer3, format.layer)
        assertEquals(44_100, format.sampleRate)
        assertEquals(2, format.channelCount)
        assertEquals(1_152, format.samplesPerFrame)
        assertEquals(0, format.encoderDelay)
        assertEquals(0, format.encoderPadding)
        assertEquals(0L, demuxer.info.dataStartOffset)
        assertEquals(file.size.toLong(), demuxer.info.dataLengthBytes)
        assertEquals(8 * 417L * 8L * 1_000_000L / 128_000L, demuxer.info.durationUs)

        val packets = readAllPackets(demuxer, 512)
        assertEquals(8, packets.size)
        assertEquals((0 until 8).map { it * 1_152L * 1_000_000L / 44_100L }, packets.map { it.timeUs })
        assertTrue(packets.all { it.isKeyframe })
        packets.forEach { packet ->
            assertArrayEquals(Mp3Fixtures.frame(), packet.data)
            assertEquals(417, packet.data.size)
        }

        val target = demuxer.seekIndex.resolve(80_000L)
        assertEquals(78_187L, target.timeUs)
        assertEquals(1_251L, target.byteOffset)
        assertFalse(target.exact)

        demuxer.seek(80_000L)
        val afterSeek = readAllPackets(demuxer, 512)
        assertEquals(5, afterSeek.size)
        assertArrayEquals(Mp3Fixtures.frame(), afterSeek.first().data)
        assertEquals(78_187L, afterSeek.first().timeUs)
    }

    @Test
    fun `Info 帧不交付并解析 LAME 首尾裁剪与精确时长`() {
        val infoFrame = Mp3Fixtures.xingFrame(
            tag = "Info",
            frameCount = 8,
            dataSize = 9L * 417L,
            tableOfContents = null,
            encoderDelay = 12,
            encoderPadding = 20,
        )
        val file = Mp3Fixtures.concat(infoFrame, Mp3Fixtures.repeatFrames(8))
        val demuxer = checkNotNull(Mp3Container.open(MemorySource(file)))
        val format = demuxer.info.format as Mp3StreamFormat

        assertEquals(417L, demuxer.info.dataStartOffset)
        assertEquals(8 * 417L, demuxer.info.dataLengthBytes)
        assertEquals(12, format.encoderDelay)
        assertEquals(20, format.encoderPadding)
        assertEquals(12, demuxer.info.encoderDelaySamples)
        assertEquals(20, demuxer.info.encoderPaddingSamples)
        val expectedDuration = (8L * 1_152L - 12L - 20L - 1L) * 1_000_000L / 44_100L
        assertEquals(expectedDuration, demuxer.info.durationUs)

        val packets = readAllPackets(demuxer, 512)
        assertEquals(8, packets.size)
        packets.forEach { assertArrayEquals(Mp3Fixtures.frame(), it.data) }
        assertEquals(0L, packets.first().timeUs)
        assertEquals(7L * 1_152L * 1_000_000L / 44_100L, packets.last().timeUs)

        val endTarget = demuxer.seekIndex.resolve(expectedDuration + 5_000L)
        assertEquals(8L * 417L, endTarget.byteOffset)
    }

    @Test
    fun `Xing 帧按 TOC 插值定位并跳过元数据帧`() {
        val toc = LongArray(100) { index -> index * 256L / 100L }
        val xingFrame = Mp3Fixtures.xingFrame(
            tag = "Xing",
            frameCount = 8,
            dataSize = 9L * 417L,
            tableOfContents = toc,
            encoderDelay = 8,
            encoderPadding = 16,
        )
        val file = Mp3Fixtures.concat(xingFrame, Mp3Fixtures.repeatFrames(8))
        val demuxer = checkNotNull(Mp3Container.open(MemorySource(file)))
        val format = demuxer.info.format as Mp3StreamFormat

        assertEquals(417L, demuxer.info.dataStartOffset)
        assertEquals(8, format.encoderDelay)
        assertEquals(16, format.encoderPadding)
        val expectedDuration = (8L * 1_152L - 8L - 16L - 1L) * 1_000_000L / 44_100L
        assertEquals(expectedDuration, demuxer.info.durationUs)
        assertTrue(demuxer.seekIndex.isSeekable)

        val start = demuxer.seekIndex.resolve(0L)
        assertEquals(417L, start.byteOffset)
        assertEquals(0L, start.timeUs)
        assertTrue(start.exact)

        val middle = demuxer.seekIndex.resolve(expectedDuration / 2)
        val index = demuxer.seekIndex as Mp3SeekIndex
        assertTrue(middle.byteOffset in 418L until file.size.toLong())
        assertEquals(middle.timeUs, index.timeUsAt(middle.byteOffset))

        demuxer.seek(expectedDuration / 2)
        val packets = readAllPackets(demuxer, 512)
        assertTrue(packets.isNotEmpty())
        assertTrue(packets.first().timeUs >= middle.timeUs - 30_000L)
        packets.forEach { assertEquals(Mp3Fixtures.frame().size, it.data.size) }
    }

    @Test
    fun `Xing 缺少 TOC 时不可定位但保留时长`() {
        val xingFrame = Mp3Fixtures.xingFrame(
            tag = "Xing",
            frameCount = 4,
            dataSize = 5L * 417L,
            tableOfContents = null,
        )
        val file = Mp3Fixtures.concat(xingFrame, Mp3Fixtures.repeatFrames(4))
        val demuxer = checkNotNull(Mp3Container.open(MemorySource(file)))

        assertFalse(demuxer.seekIndex.isSeekable)
        assertEquals((4L * 1_152L - 1L) * 1_000_000L / 44_100L, demuxer.info.durationUs)
        val target = demuxer.seek(10_000L)
        assertEquals(417L, target.byteOffset)
        assertEquals(0L, target.timeUs)
        assertEquals(4, readAllPackets(demuxer, 512).size)
    }

    @Test
    fun `VBRI 表按位置与时间映射并跳过元数据帧`() {
        val vbriFrame = Mp3Fixtures.vbriFrame(
            bytes = 6L * 417L,
            frameCount = 6,
            scales = listOf(834L, 834L, 834L),
        )
        val file = Mp3Fixtures.concat(vbriFrame, Mp3Fixtures.repeatFrames(6))
        val demuxer = checkNotNull(Mp3Container.open(MemorySource(file)))
        val expectedDuration = (6L * 1_152L - 1L) * 1_000_000L / 44_100L

        assertEquals(417L, demuxer.info.dataStartOffset)
        assertEquals(expectedDuration, demuxer.info.durationUs)
        assertTrue(demuxer.seekIndex.isSeekable)
        val firstQuarter = demuxer.seekIndex.resolve(expectedDuration / 4)
        assertEquals(417L, firstQuarter.byteOffset)
        val third = demuxer.seekIndex.resolve(expectedDuration * 2 / 3)
        assertEquals(417L + 2L * 834L, third.byteOffset)

        demuxer.seek(expectedDuration / 3)
        val packets = readAllPackets(demuxer, 512)
        assertEquals(4, packets.size)
        assertEquals(expectedDuration / 3, packets.first().timeUs)
        assertArrayEquals(Mp3Fixtures.frame(), packets.first().data)
    }

    @Test
    fun `ID3v2 前缀与短读数据源下完整交付`() {
        val id3 = Mp3Fixtures.id3v2(payloadSize = 40)
        val file = Mp3Fixtures.concat(id3, Mp3Fixtures.repeatFrames(5))
        val demuxer = checkNotNull(Mp3Container.open(MemorySource(file, maxRead = 3)))
        val format = demuxer.info.format as Mp3StreamFormat

        assertEquals(50L, demuxer.info.dataStartOffset)
        assertEquals(44_100, format.sampleRate)
        val packets = readAllPackets(demuxer, 512)
        assertEquals(5, packets.size)
        packets.forEach { assertArrayEquals(Mp3Fixtures.frame(), it.data) }
    }

    @Test
    fun `包缓冲不足时拒绝读取且放大后可重试`() {
        val demuxer = checkNotNull(Mp3Container.open(MemorySource(Mp3Fixtures.repeatFrames(5))))
        val tooSmall = PacketBuffer(ByteBuffer.allocateDirect(128))

        assertThrows(IllegalArgumentException::class.java) { demuxer.read(tooSmall) }
        val packets = readAllPackets(demuxer, 512)
        assertEquals(5, packets.size)
    }

    @Test
    fun `非 MP3 或过短输入返回 null`() {
        assertNull(Mp3Container.open(MemorySource(ByteArray(3))))
        assertNull(Mp3Container.open(MemorySource(ByteArray(64) { 0x33 })))
        assertNull(Mp3Container.open(MemorySource(Mp3Fixtures.id3v2())))
    }

    private data class CapturedPacket(
        val data: ByteArray,
        val timeUs: Long,
        val durationUs: Long,
        val isKeyframe: Boolean,
    )

    private fun readAllPackets(demuxer: AudioDemuxer, capacity: Int): List<CapturedPacket> {
        val packet = PacketBuffer(ByteBuffer.allocateDirect(capacity))
        val result = mutableListOf<CapturedPacket>()
        while (true) {
            if (demuxer.read(packet) == DemuxRead.EndOfStream) break
            val bytes = ByteArray(packet.payload.remaining())
            packet.payload.get(bytes)
            result += CapturedPacket(bytes, packet.timeUs, packet.durationUs, packet.isKeyframe)
        }
        return result
    }
}
