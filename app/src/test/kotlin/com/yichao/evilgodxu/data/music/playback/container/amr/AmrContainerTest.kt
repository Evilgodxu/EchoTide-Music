package com.yichao.evilgodxu.data.music.playback.container.amr

import com.yichao.evilgodxu.data.music.playback.container.AmrStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.DemuxException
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

class AmrContainerTest {

    @Test
    fun `AMR-NB 定长帧逐帧交付含帧头原始帧并按 20 毫秒推进时间戳`() {
        val file = AmrFixtures.uniformFile(wideBand = false, frameType = 7, count = 5)
        val source = MemorySource(file)
        val demuxer = checkNotNull(AmrContainer.open(source))
        val format = demuxer.info.format as AmrStreamFormat

        assertEquals(8_000, format.sampleRate)
        assertEquals(1, format.channelCount)
        assertFalse(format.wideBand)
        assertEquals(AmrFixtures.NB_SIGNATURE.size.toLong(), demuxer.info.dataStartOffset)
        assertEquals((file.size - AmrFixtures.NB_SIGNATURE.size).toLong(), demuxer.info.dataLengthBytes)
        assertEquals(5 * 20_000L, demuxer.info.durationUs)
        assertTrue(demuxer.seekIndex.isSeekable)
        assertTrue(demuxer.seekIndex.isEstimated)

        val packets = readAll(demuxer, capacity = 128)
        assertEquals(5, packets.size)
        packets.forEachIndexed { index, packet ->
            assertArrayEquals(AmrFixtures.frame(wideBand = false, frameType = 7, seed = index), packet.data)
            assertEquals(index * 20_000L, packet.timeUs)
            assertEquals(20_000L, packet.durationUs)
            assertTrue(packet.isKeyframe)
        }
        demuxer.close()
        assertTrue(source.closed)
    }

    @Test
    fun `AMR-WB 识别宽带签名并报告 16 kHz 单声道`() {
        val file = AmrFixtures.uniformFile(wideBand = true, frameType = 8, count = 4)
        val demuxer = checkNotNull(AmrContainer.open(MemorySource(file)))
        val format = demuxer.info.format as AmrStreamFormat

        assertEquals(16_000, format.sampleRate)
        assertEquals(1, format.channelCount)
        assertTrue(format.wideBand)
        assertEquals(AmrFixtures.WB_SIGNATURE.size.toLong(), demuxer.info.dataStartOffset)
        assertEquals(4 * 20_000L, demuxer.info.durationUs)

        val packets = readAll(demuxer, capacity = 128)
        assertEquals(4, packets.size)
        packets.forEachIndexed { index, packet ->
            assertArrayEquals(AmrFixtures.frame(wideBand = true, frameType = 8, seed = index), packet.data)
            assertEquals(index * 20_000L, packet.timeUs)
        }
        demuxer.close()
    }

    @Test
    fun `窄带各模式含 SID 静默与无数据帧按模式表定长切分`() {
        val types = listOf(0, 7, 8, 9, 10, 11, 15, 3, 5)
        val file = AmrFixtures.file(wideBand = false, frameTypes = types)
        val demuxer = checkNotNull(AmrContainer.open(MemorySource(file)))
        val packets = readAll(demuxer, capacity = 128)

        assertEquals(types.size, packets.size)
        packets.forEachIndexed { index, packet ->
            assertArrayEquals(AmrFixtures.frame(wideBand = false, frameType = types[index], seed = index), packet.data)
            assertEquals(index * 20_000L, packet.timeUs)
            assertEquals(20_000L, packet.durationUs)
        }
        demuxer.close()
    }

    @Test
    fun `宽带丢帧与无数据帧为单字节且合法`() {
        val types = listOf(0, 9, 14, 15, 8)
        val file = AmrFixtures.file(wideBand = true, frameTypes = types)
        val demuxer = checkNotNull(AmrContainer.open(MemorySource(file)))
        val packets = readAll(demuxer, capacity = 128)

        assertEquals(types.size, packets.size)
        assertEquals(listOf(18, 6, 1, 1, 61), packets.map { it.data.size })
        packets.forEachIndexed { index, packet ->
            assertArrayEquals(AmrFixtures.frame(wideBand = true, frameType = types[index], seed = index), packet.data)
            assertEquals(index * 20_000L, packet.timeUs)
        }
        demuxer.close()
    }

    @Test
    fun `帧长不一致的流不可定位且时长未知`() {
        val file = AmrFixtures.file(wideBand = false, frameTypes = listOf(0, 7, 15, 5, 2))
        val demuxer = checkNotNull(AmrContainer.open(MemorySource(file)))

        assertNull(demuxer.info.durationUs)
        assertFalse(demuxer.seekIndex.isSeekable)
        val packets = readAll(demuxer, capacity = 128)
        assertEquals(5, packets.size)

        val target = demuxer.seek(45_000L)
        assertEquals(0L, target.timeUs)
        assertEquals(AmrFixtures.NB_SIGNATURE.size.toLong(), target.byteOffset)
        assertFalse(target.exact)
        val restarted = readAll(demuxer, capacity = 128)
        assertEquals(5, restarted.size)
        assertArrayEquals(packets.first().data, restarted.first().data)
        demuxer.close()
    }

    @Test
    fun `全静默单字节帧流同样按恒定码率估算定位`() {
        val file = AmrFixtures.uniformFile(wideBand = false, frameType = 15, count = 40)
        val demuxer = checkNotNull(AmrContainer.open(MemorySource(file)))

        assertEquals(40 * 20_000L, demuxer.info.durationUs)
        assertTrue(demuxer.seekIndex.isSeekable)
        val target = demuxer.seek(100_000L)
        assertEquals(100_000L, target.timeUs)
        assertEquals(AmrFixtures.NB_SIGNATURE.size + 5L, target.byteOffset)
        assertTrue(target.exact)
        val packets = readAll(demuxer, capacity = 16)
        assertEquals(35, packets.size)
        assertEquals(100_000L, packets.first().timeUs)
        demuxer.close()
    }

    @Test
    fun `恒定码率估算定位取不晚于目标时间的帧起点并续读`() {
        val file = AmrFixtures.uniformFile(wideBand = false, frameType = 7, count = 30)
        val demuxer = checkNotNull(AmrContainer.open(MemorySource(file)))
        val frameSize = AmrFixtures.frameSize(wideBand = false, frameType = 7)
        val dataStart = AmrFixtures.NB_SIGNATURE.size.toLong()
        val index = demuxer.seekIndex

        val start = index.resolve(0L)
        assertEquals(0L, start.timeUs)
        assertEquals(dataStart, start.byteOffset)
        assertTrue(start.exact)

        val exact = index.resolve(40_000L)
        assertEquals(40_000L, exact.timeUs)
        assertEquals(dataStart + 2L * frameSize, exact.byteOffset)
        assertTrue(exact.exact)

        val between = index.resolve(25_000L)
        assertEquals(20_000L, between.timeUs)
        assertEquals(dataStart + frameSize, between.byteOffset)
        assertFalse(between.exact)

        val tail = index.resolve(5_000_000L)
        assertEquals(29 * 20_000L, tail.timeUs)
        assertEquals(dataStart + 29L * frameSize, tail.byteOffset)
        assertFalse(tail.exact)

        val target = demuxer.seek(25_000L)
        assertEquals(20_000L, target.timeUs)
        assertEquals(dataStart + frameSize, target.byteOffset)
        val packets = readAll(demuxer, capacity = 128)
        assertEquals(29, packets.size)
        assertArrayEquals(AmrFixtures.frame(wideBand = false, frameType = 7, seed = 1), packets.first().data)
        assertEquals(20_000L, packets.first().timeUs)
        assertEquals(580_000L, packets.last().timeUs)
        demuxer.close()
    }

    @Test
    fun `定位到末尾帧后只交付最后一帧再结束`() {
        val file = AmrFixtures.uniformFile(wideBand = false, frameType = 7, count = 4)
        val demuxer = checkNotNull(AmrContainer.open(MemorySource(file)))
        val last = demuxer.seek(demuxer.info.durationUs!!)
        assertEquals(60_000L, last.timeUs)
        assertEquals(AmrFixtures.NB_SIGNATURE.size + 3L * 32, last.byteOffset)
        val packets = readAll(demuxer, capacity = 128)
        assertEquals(1, packets.size)
        assertArrayEquals(AmrFixtures.frame(wideBand = false, frameType = 7, seed = 3), packets.first().data)
        assertEquals(60_000L, packets.first().timeUs)
        demuxer.close()
    }

    @Test
    fun `截断尾帧不交付残缺数据`() {
        val full = AmrFixtures.frames(wideBand = false, frameTypes = listOf(7, 7, 7, 7))
        val partialTail = AmrFixtures.frame(wideBand = false, frameType = 7, seed = 9).copyOf(10)
        val file = AmrFixtures.concat(AmrFixtures.NB_SIGNATURE, full, partialTail)
        val demuxer = checkNotNull(AmrContainer.open(MemorySource(file)))
        val packets = readAll(demuxer, capacity = 128)

        assertEquals(4, packets.size)
        packets.forEachIndexed { index, packet ->
            assertArrayEquals(AmrFixtures.frame(wideBand = false, frameType = 7, seed = index), packet.data)
        }
        demuxer.close()
    }

    @Test
    fun `首帧填充位或保留模式非法时打开即报畸形`() {
        val badHeaders = listOf(
            false to 0x80,
            false to 0x01,
            false to (AmrFixtures.toc(12).toInt() and 0xFF),
            false to (AmrFixtures.toc(13).toInt() and 0xFF),
            false to (AmrFixtures.toc(14).toInt() and 0xFF),
            true to (AmrFixtures.toc(10).toInt() and 0xFF),
            true to (AmrFixtures.toc(11).toInt() and 0xFF),
            true to (AmrFixtures.toc(12).toInt() and 0xFF),
            true to (AmrFixtures.toc(13).toInt() and 0xFF),
        )
        for ((wideBand, header) in badHeaders) {
            val signature = if (wideBand) AmrFixtures.WB_SIGNATURE else AmrFixtures.NB_SIGNATURE
            val file = AmrFixtures.concat(signature, byteArrayOf(header.toByte()), ByteArray(64))
            assertThrows(DemuxException.MalformedContainer::class.java) {
                AmrContainer.open(MemorySource(file))
            }
        }
    }

    @Test
    fun `流中途帧头损坏时先交付前缀再报畸形`() {
        val prefix = AmrFixtures.frames(wideBand = false, frameTypes = listOf(7, 7, 7))
        val garbage = byteArrayOf(0xFF.toByte())
        val file = AmrFixtures.concat(AmrFixtures.NB_SIGNATURE, prefix, garbage, prefix)
        val demuxer = checkNotNull(AmrContainer.open(MemorySource(file)))
        val packet = PacketBuffer(ByteBuffer.allocateDirect(128))
        repeat(3) { assertEquals(DemuxRead.Packet, demuxer.read(packet)) }
        assertThrows(DemuxException.MalformedContainer::class.java) { demuxer.read(packet) }
        demuxer.close()
    }

    @Test
    fun `只有文件头没有帧时视为空流`() {
        val source = MemorySource(AmrFixtures.NB_SIGNATURE)
        val demuxer = checkNotNull(AmrContainer.open(source))
        assertNull(demuxer.info.durationUs)
        assertEquals(AmrFixtures.NB_SIGNATURE.size.toLong(), demuxer.info.dataStartOffset)
        assertEquals(0L, demuxer.info.dataLengthBytes)
        assertFalse(demuxer.seekIndex.isSeekable)
        assertTrue(readAll(demuxer, capacity = 32).isEmpty())
        demuxer.close()
        assertTrue(source.closed)
    }

    @Test
    fun `非 AMR 或多声道签名不被识别`() {
        assertNull(AmrContainer.open(MemorySource(ByteArray(0))))
        assertNull(AmrContainer.open(MemorySource(ByteArray(64) { 0x11 })))
        assertNull(AmrContainer.open(MemorySource("#!AMR\n".toByteArray(Charsets.US_ASCII).copyOf(5))))
        assertNull(AmrContainer.open(MemorySource("#!AMR-WB".toByteArray(Charsets.US_ASCII))))
        assertNull(AmrContainer.open(MemorySource("#!AMR_MC1.0\n".toByteArray(Charsets.US_ASCII))))
        assertNull(AmrContainer.open(MemorySource("#!AMR-WB_MC1.0\n".toByteArray(Charsets.US_ASCII))))
    }

    @Test
    fun `前 20 帧同长判定为恒定码率而中途变长回退不可定位`() {
        val sameThenDifferent = AmrFixtures.file(
            wideBand = false,
            frameTypes = List(20) { 7 } + listOf(5, 7),
        )
        val seekable = checkNotNull(AmrContainer.open(MemorySource(sameThenDifferent)))
        assertTrue(seekable.seekIndex.isSeekable)
        assertTrue(seekable.seekIndex.isEstimated)
        val expectedDuration = (sameThenDifferent.size - AmrFixtures.NB_SIGNATURE.size) *
            8L * 1_000_000L / 12_800L
        assertEquals(expectedDuration, seekable.info.durationUs)
        assertEquals(22, readAll(seekable, capacity = 128).size)
        seekable.close()

        val changeAt20 = AmrFixtures.file(
            wideBand = false,
            frameTypes = List(19) { 7 } + listOf(5, 7),
        )
        val unseekable = checkNotNull(AmrContainer.open(MemorySource(changeAt20)))
        assertFalse(unseekable.seekIndex.isSeekable)
        assertNull(unseekable.info.durationUs)
        assertEquals(21, readAll(unseekable, capacity = 128).size)
        unseekable.close()
    }

    @Test
    fun `缓冲容量不足一帧明确拒绝且短读源完整交付`() {
        val file = AmrFixtures.uniformFile(wideBand = false, frameType = 7, count = 5)
        val demuxer = checkNotNull(AmrContainer.open(MemorySource(file)))
        val tooSmall = PacketBuffer(ByteBuffer.allocateDirect(16))
        assertThrows(IllegalArgumentException::class.java) { demuxer.read(tooSmall) }
        demuxer.close()

        val shortReadSource = MemorySource(file, maxRead = 3)
        val shortReadDemuxer = checkNotNull(AmrContainer.open(shortReadSource))
        val packets = readAll(shortReadDemuxer, capacity = 64)
        assertEquals(5, packets.size)
        packets.forEachIndexed { index, packet ->
            assertArrayEquals(AmrFixtures.frame(wideBand = false, frameType = 7, seed = index), packet.data)
            assertEquals(index * 20_000L, packet.timeUs)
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