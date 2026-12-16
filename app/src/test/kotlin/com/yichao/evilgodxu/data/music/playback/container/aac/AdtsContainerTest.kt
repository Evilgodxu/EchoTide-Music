package com.yichao.evilgodxu.data.music.playback.container.aac

import com.yichao.evilgodxu.data.music.playback.container.AacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.MemorySource
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AdtsContainerTest {

    @Test
    fun `裸流逐帧交付去头载荷并按累计样本推进时间戳`() {
        val frameLength = 207
        val file = AdtsFixtures.frames(8, payloadSize = 200)
        val source = MemorySource(file)
        val demuxer = checkNotNull(AdtsContainer.open(source))
        val format = demuxer.info.format as AacStreamFormat

        assertEquals(44_100, format.sampleRate)
        assertEquals(2, format.channelCount)
        assertEquals(2, format.audioObjectType)
        assertEquals(4, format.samplingFrequencyIndex)
        assertEquals(2, format.channelConfiguration)
        assertArrayEquals(byteArrayOf(0x12, 0x10), format.audioSpecificConfig)
        assertEquals(0L, demuxer.info.dataStartOffset)
        assertEquals(file.size.toLong(), demuxer.info.dataLengthBytes)
        val frameDurationUs = 1024L * 1_000_000L / 44_100
        val bitrate = frameLength * 8L * 1_000_000L / frameDurationUs
        assertEquals(file.size * 8L * 1_000_000L / bitrate, demuxer.info.durationUs)
        assertTrue(demuxer.seekIndex.isEstimated)
        assertTrue(demuxer.seekIndex.isSeekable)

        val packets = readAll(demuxer, capacity = 512)
        assertEquals(8, packets.size)
        packets.forEachIndexed { index, packet ->
            assertArrayEquals(AdtsFixtures.payload(200, seed = index), packet.data)
            val startUs = index * 1024L * 1_000_000L / 44_100
            val endUs = (index + 1) * 1024L * 1_000_000L / 44_100
            assertEquals(startUs, packet.timeUs)
            assertEquals(endUs - startUs, packet.durationUs)
            assertTrue(packet.isKeyframe)
        }
        demuxer.close()
        assertTrue(source.closed)
    }

    @Test
    fun `CRC 帧按九字节帧头切分载荷`() {
        val file = AdtsFixtures.frames(5, payloadSize = 180, hasCrc = true)
        val demuxer = checkNotNull(AdtsContainer.open(MemorySource(file)))
        val packets = readAll(demuxer, capacity = 512)

        assertEquals(5, packets.size)
        packets.forEachIndexed { index, packet ->
            assertArrayEquals(AdtsFixtures.payload(180, seed = index), packet.data)
            assertEquals(index * 1024L * 1_000_000L / 44_100, packet.timeUs)
        }
        demuxer.close()
    }

    @Test
    fun `多原始数据块按块数累计帧时长`() {
        val file = AdtsFixtures.frames(4, payloadSize = 100, rawDataBlocks = 1)
        val demuxer = checkNotNull(AdtsContainer.open(MemorySource(file)))
        val packets = readAll(demuxer, capacity = 512)

        assertEquals(4, packets.size)
        val frameSamples = 2_048L
        packets.forEachIndexed { index, packet ->
            val startUs = index * frameSamples * 1_000_000L / 44_100
            val endUs = (index + 1) * frameSamples * 1_000_000L / 44_100
            assertEquals(startUs, packet.timeUs)
            assertEquals(endUs - startUs, packet.durationUs)
        }
        demuxer.close()
    }

    @Test
    fun `前置与帧间 ID3v2 标签跳过且不改变音频时间线`() {
        val prefix = AdtsFixtures.id3v2(versionMajor = 4, payloadSize = 32)
        val middle = AdtsFixtures.id3v2(versionMajor = 3, payloadSize = 20)
        val file = AdtsFixtures.concat(
            prefix,
            AdtsFixtures.frames(4, payloadSize = 200, seedBase = 0),
            middle,
            AdtsFixtures.frames(3, payloadSize = 200, seedBase = 4),
        )
        val demuxer = checkNotNull(AdtsContainer.open(MemorySource(file)))

        assertEquals(prefix.size.toLong(), demuxer.info.dataStartOffset)
        assertEquals((file.size - prefix.size).toLong(), demuxer.info.dataLengthBytes)
        val packets = readAll(demuxer, capacity = 512)
        assertEquals(7, packets.size)
        packets.forEachIndexed { index, packet ->
            assertArrayEquals(AdtsFixtures.payload(200, seed = index), packet.data)
            assertEquals(index * 1024L * 1_000_000L / 44_100, packet.timeUs)
        }
        demuxer.close()
    }

    @Test
    fun `MPEG2 头与非 LC profile 归一为 LC 并生成对应配置`() {
        val file = AdtsFixtures.frames(
            count = 5,
            payloadSize = 120,
            profile = 0,
            samplingFrequencyIndex = 6,
            channelConfiguration = 1,
            mpeg2 = true,
        )
        val demuxer = checkNotNull(AdtsContainer.open(MemorySource(file)))
        val format = demuxer.info.format as AacStreamFormat

        assertEquals(24_000, format.sampleRate)
        assertEquals(1, format.channelCount)
        assertEquals(2, format.audioObjectType)
        assertEquals(6, format.samplingFrequencyIndex)
        assertEquals(1, format.channelConfiguration)
        assertArrayEquals(byteArrayOf(0x13, 0x08), format.audioSpecificConfig)
        assertEquals(5, readAll(demuxer, capacity = 512).size)
        demuxer.close()
    }

    @Test
    fun `定位按平均帧长估算并向后重同步到真实帧边界`() {
        val payloadSizes = listOf(100, 140, 180, 220, 160, 200, 120, 240)
        val frames = payloadSizes.mapIndexed { index, size ->
            AdtsFixtures.frame(payload = AdtsFixtures.payload(size, seed = index))
        }
        val offsets = IntArray(frames.size)
        var offset = 0
        frames.forEachIndexed { index, frame ->
            offsets[index] = offset
            offset += frame.size
        }
        val file = AdtsFixtures.concat(*frames.toTypedArray())
        val demuxer = checkNotNull(AdtsContainer.open(MemorySource(file)))
        val index = demuxer.seekIndex as AdtsSeekIndex

        val start = index.resolve(0L)
        assertEquals(0L, start.byteOffset)
        assertEquals(0L, start.timeUs)
        assertTrue(start.exact)

        val target = demuxer.seek(100_000L)
        assertTrue(target.byteOffset > 0L)
        assertFalse(target.exact)
        val expectedFrame = offsets.indexOfFirst { it >= target.byteOffset }
        assertTrue(expectedFrame > 0)
        val expectedOffset = offsets[expectedFrame].toLong()
        val packets = readAll(demuxer, capacity = 512)

        assertEquals(frames.size - expectedFrame, packets.size)
        assertArrayEquals(AdtsFixtures.payload(payloadSizes[expectedFrame], seed = expectedFrame), packets.first().data)
        assertEquals(index.timeUsAt(expectedOffset), packets.first().timeUs)
        packets.zipWithNext().forEach { (first, second) ->
            assertTrue(second.timeUs > first.timeUs)
        }
        demuxer.close()
    }

    @Test
    fun `截断尾帧不完整不交付`() {
        val fullTail = AdtsFixtures.frame(payload = AdtsFixtures.payload(200, seed = 4))
        val file = AdtsFixtures.concat(
            AdtsFixtures.frames(4, payloadSize = 200, seedBase = 0),
            fullTail.copyOf(100),
        )
        val demuxer = checkNotNull(AdtsContainer.open(MemorySource(file)))
        val packets = readAll(demuxer, capacity = 512)

        assertEquals(4, packets.size)
        packets.forEachIndexed { index, packet ->
            assertArrayEquals(AdtsFixtures.payload(200, seed = index), packet.data)
        }
        demuxer.close()
    }

    @Test
    fun `坏帧后跳过垃圾并重同步到下一合法帧`() {
        val junk = ByteArray(12) { 0x55 }
        val file = AdtsFixtures.concat(
            AdtsFixtures.frames(4, payloadSize = 200, seedBase = 0),
            junk,
            AdtsFixtures.frames(4, payloadSize = 200, seedBase = 4),
        )
        val demuxer = checkNotNull(AdtsContainer.open(MemorySource(file)))
        val index = demuxer.seekIndex as AdtsSeekIndex
        val packets = readAll(demuxer, capacity = 512)

        assertEquals(8, packets.size)
        packets.forEachIndexed { indexInStream, packet ->
            assertArrayEquals(AdtsFixtures.payload(200, seed = indexInStream), packet.data)
        }
        val resumedOffset = (4 * 207 + junk.size).toLong()
        assertEquals(index.timeUsAt(resumedOffset), packets[4].timeUs)
        assertEquals(packets[4].timeUs + 1024L * 1_000_000L / 44_100, packets[5].timeUs)
        demuxer.close()
    }

    @Test
    fun `无效配置与过短文件不被识别为 ADTS`() {
        assertNull(AdtsContainer.open(MemorySource(ByteArray(0))))
        assertNull(AdtsContainer.open(MemorySource(AdtsFixtures.frames(2, payloadSize = 200))))
        assertNull(
            AdtsContainer.open(
                MemorySource(
                    AdtsFixtures.frames(5, payloadSize = 200, channelConfiguration = 0),
                ),
            ),
        )
        assertNull(
            AdtsContainer.open(
                MemorySource(
                    AdtsFixtures.frames(5, payloadSize = 200, samplingFrequencyIndex = 13),
                ),
            ),
        )
    }

    @Test
    fun `缓冲容量不足一帧载荷时明确拒绝且短读源完整交付`() {
        val file = AdtsFixtures.frames(5, payloadSize = 200)
        val demuxer = checkNotNull(AdtsContainer.open(MemorySource(file)))
        val tooSmall = PacketBuffer(ByteBuffer.allocateDirect(100))
        assertThrows(IllegalArgumentException::class.java) { demuxer.read(tooSmall) }
        demuxer.close()

        val shortReadSource = MemorySource(file, maxRead = 3)
        val shortReadDemuxer = checkNotNull(AdtsContainer.open(shortReadSource))
        val packets = readAll(shortReadDemuxer, capacity = 512)
        assertEquals(5, packets.size)
        packets.forEachIndexed { index, packet ->
            assertArrayEquals(AdtsFixtures.payload(200, seed = index), packet.data)
        }
        shortReadDemuxer.close()
        assertTrue(shortReadSource.closed)
    }

    private data class PacketSnapshot(
        val data: ByteArray,
        val timeUs: Long,
        val durationUs: Long,
        val isKeyframe: Boolean,
    )

    private fun readAll(demuxer: AudioDemuxer, capacity: Int): List<PacketSnapshot> {
        val packet = PacketBuffer(ByteBuffer.allocateDirect(capacity))
        val out = mutableListOf<PacketSnapshot>()
        while (demuxer.read(packet) == DemuxRead.Packet) {
            val bytes = ByteArray(packet.payload.remaining())
            packet.payload.get(bytes)
            out += PacketSnapshot(bytes, packet.timeUs, packet.durationUs, packet.isKeyframe)
        }
        return out
    }
}
