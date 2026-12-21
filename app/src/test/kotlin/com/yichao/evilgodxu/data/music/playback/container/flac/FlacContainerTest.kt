package com.yichao.evilgodxu.data.music.playback.container.flac

import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.DemuxException
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.FlacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.MemorySource
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FlacContainerTest {

    @Test
    fun `合成 FLAC 读取 STREAMINFO 并逐帧交付`() {
        val frame0 = FlacFixtures.frame(codedNumber = 0, payloadSize = 8)
        val frame1 = FlacFixtures.frame(codedNumber = 1, payloadSize = 12)
        val frame2 = FlacFixtures.frame(codedNumber = 2, payloadSize = 10)
        val wav = FlacFixtures.file(
            FlacFixtures.metadataBlock(0, FlacFixtures.streamInfo(totalSamples = 48), last = true),
            frames = frame0 + frame1 + frame2,
        )
        val source = MemorySource(wav)
        val demuxer = checkNotNull(FlacContainer.open(source))
        val format = demuxer.info.format as FlacStreamFormat

        assertEquals(1_000, format.sampleRate)
        assertEquals(1, format.channelCount)
        assertEquals(16, format.bitsPerSample)
        assertEquals(16, format.minBlockSize)
        assertEquals(16, format.maxBlockSize)
        assertEquals(48L, format.totalSamples)
        assertEquals(48_000L, demuxer.info.durationUs)
        assertEquals(42L, demuxer.info.dataStartOffset)
        assertEquals((frame0.size + frame1.size + frame2.size).toLong(), demuxer.info.dataLengthBytes)

        val packets = readAllPackets(demuxer, 1_024)
        assertEquals(3, packets.size)
        assertArrayEquals(frame0, packets[0].data)
        assertArrayEquals(frame1, packets[1].data)
        assertArrayEquals(frame2, packets[2].data)
        assertEquals(listOf(0L, 16_000L, 32_000L), packets.map { it.timeUs })
        assertEquals(listOf(16_000L, 16_000L, 16_000L), packets.map { it.durationUs })
        assertTrue(packets.all { it.isKeyframe })

        demuxer.close()
        assertTrue(source.closed)
    }

    @Test
    fun `跳过 ID3v2 前缀与不关心的元数据块`() {
        val id3Payload = ByteArray(20) { 0x22 }
        val id3 = ByteArrayOutputStream().apply {
            write("ID3".toByteArray(Charsets.ISO_8859_1))
            write(4)
            write(0)
            write(0)
            write(0)
            write(0)
            write(0)
            write(id3Payload.size)
            write(id3Payload)
        }.toByteArray()
        val frame = FlacFixtures.frame(codedNumber = 0)
        val wav = id3 +
            "fLaC".toByteArray(Charsets.ISO_8859_1) +
            FlacFixtures.metadataBlock(0, FlacFixtures.streamInfo(totalSamples = 16), last = false) +
            FlacFixtures.metadataBlock(1, ByteArray(4), last = false) +
            FlacFixtures.metadataBlock(4, "comment".toByteArray(), last = true) +
            frame
        val demuxer = checkNotNull(FlacContainer.open(MemorySource(wav)))
        val format = demuxer.info.format as FlacStreamFormat

        assertEquals(16L, format.totalSamples)
        val packets = readAllPackets(demuxer, 256)
        assertEquals(1, packets.size)
        assertArrayEquals(frame, packets.single().data)
    }

    @Test
    fun `无 SEEKTABLE 时二分帧索引定位到目标所在帧`() {
        val frames = (0 until 5).map { index ->
            FlacFixtures.frame(
                codedNumber = index.toLong(),
                payloadSize = 20_000,
                payload = ByteArray(20_000) { (index + 1).toByte() },
            )
        }
        val frameOffsets = LongArray(frames.size)
        var offset = 0L
        for (index in frames.indices) {
            frameOffsets[index] = offset
            offset += frames[index].size
        }
        val wav = FlacFixtures.file(
            FlacFixtures.metadataBlock(0, FlacFixtures.streamInfo(totalSamples = 80), last = true),
            frames = frames.reduce(ByteArray::plus),
        )
        val demuxer = checkNotNull(FlacContainer.open(MemorySource(wav)))
        val dataStart = demuxer.info.dataStartOffset
        assertTrue(demuxer.seekIndex.isSeekable)

        val exact = demuxer.seekIndex.resolve(32_000L)
        assertEquals(32_000L, exact.timeUs)
        assertEquals(dataStart + frameOffsets[2], exact.byteOffset)
        assertTrue(exact.exact)

        val coarse = demuxer.seekIndex.resolve(50_000L)
        assertEquals(48_000L, coarse.timeUs)
        assertEquals(dataStart + frameOffsets[3], coarse.byteOffset)
        assertFalse(coarse.exact)

        demuxer.seek(50_000L)
        val packets = readAllPackets(demuxer, 30_000)
        assertEquals(2, packets.size)
        assertArrayEquals(frames[3], packets[0].data)
        assertArrayEquals(frames[4], packets[1].data)
        assertEquals(48_000L, packets[0].timeUs)
        assertEquals(64_000L, packets[1].timeUs)
    }

    @Test
    fun `SEEKTABLE 取最近前缀点且遇到占位点停止`() {
        val frame0 = FlacFixtures.frame(codedNumber = 0)
        val frame1 = FlacFixtures.frame(codedNumber = 1)
        val frame2 = FlacFixtures.frame(codedNumber = 2)
        val seekTable = FlacFixtures.seekTable(
            points = listOf(
                0L to 0L,
                16L to frame0.size.toLong(),
                32L to (frame0.size + frame1.size).toLong(),
            ),
            placeholders = 1,
        )
        val wav = FlacFixtures.file(
            FlacFixtures.metadataBlock(0, FlacFixtures.streamInfo(totalSamples = 48), last = false),
            FlacFixtures.metadataBlock(3, seekTable, last = true),
            frames = frame0 + frame1 + frame2,
        )
        val demuxer = checkNotNull(FlacContainer.open(MemorySource(wav)))
        val dataStart = demuxer.info.dataStartOffset

        val exact = demuxer.seekIndex.resolve(16_000L)
        assertEquals(16_000L, exact.timeUs)
        assertEquals(dataStart + frame0.size, exact.byteOffset)
        assertTrue(exact.exact)

        val coarse = demuxer.seekIndex.resolve(35_000L)
        assertEquals(32_000L, coarse.timeUs)
        assertEquals(dataStart + frame0.size + frame1.size, coarse.byteOffset)
        assertFalse(coarse.exact)

        demuxer.seek(35_000L)
        val packets = readAllPackets(demuxer, 256)
        assertEquals(1, packets.size)
        assertArrayEquals(frame2, packets.single().data)
        assertEquals(32_000L, packets.single().timeUs)
    }

    @Test
    fun `可变块长按样本号编码并支持多字节 UTF8 编号`() {
        val frame0 = FlacFixtures.frame(blockingVariable = true, codedNumber = 0)
        val frame1 = FlacFixtures.frame(blockingVariable = true, codedNumber = 128, payloadSize = 10)
        val wav = FlacFixtures.file(
            FlacFixtures.metadataBlock(0, FlacFixtures.streamInfo(totalSamples = 144), last = true),
            frames = frame0 + frame1,
        )
        val demuxer = checkNotNull(FlacContainer.open(MemorySource(wav)))

        val packets = readAllPackets(demuxer, 256)
        assertEquals(2, packets.size)
        assertEquals(0L, packets[0].timeUs)
        assertEquals(128_000L, packets[1].timeUs)
        assertArrayEquals(frame1, packets[1].data)
    }

    @Test
    fun `总样本未知且无索引时不可定位`() {
        val frame = FlacFixtures.frame(codedNumber = 0)
        val wav = FlacFixtures.file(
            FlacFixtures.metadataBlock(0, FlacFixtures.streamInfo(totalSamples = 0), last = true),
            frames = frame,
        )
        val demuxer = checkNotNull(FlacContainer.open(MemorySource(wav)))

        assertNull(demuxer.info.durationUs)
        assertFalse(demuxer.seekIndex.isSeekable)
        val target = demuxer.seek(10_000L)
        assertEquals(0L, target.timeUs)
        assertEquals(demuxer.info.dataStartOffset, target.byteOffset)
        assertEquals(1, readAllPackets(demuxer, 256).size)
    }

    @Test
    fun `包缓冲小于帧长时拒绝读取且放大后可重试`() {
        val frame = FlacFixtures.frame(codedNumber = 0, payloadSize = 32)
        val wav = FlacFixtures.file(
            FlacFixtures.metadataBlock(0, FlacFixtures.streamInfo(totalSamples = 16), last = true),
            frames = frame,
        )
        val demuxer = checkNotNull(FlacContainer.open(MemorySource(wav)))
        val tooSmall = PacketBuffer(ByteBuffer.allocateDirect(8))

        assertThrows(IllegalArgumentException::class.java) { demuxer.read(tooSmall) }
        val packets = readAllPackets(demuxer, 256)
        assertEquals(1, packets.size)
        assertArrayEquals(frame, packets.single().data)
    }

    @Test
    fun `短读数据源仍完整交付 FLAC 帧`() {
        val frames = (0 until 3).map { index ->
            FlacFixtures.frame(codedNumber = index.toLong(), payloadSize = 40 + index)
        }
        val wav = FlacFixtures.file(
            FlacFixtures.metadataBlock(0, FlacFixtures.streamInfo(totalSamples = 48), last = true),
            frames = frames.reduce(ByteArray::plus),
        )
        val demuxer = checkNotNull(FlacContainer.open(MemorySource(wav, maxRead = 3)))

        val packets = readAllPackets(demuxer, 256)
        assertEquals(3, packets.size)
        frames.forEachIndexed { index, frame -> assertArrayEquals(frame, packets[index].data) }
    }

    @Test
    fun `结构损坏的 FLAC 抛出明确容器异常`() {
        val frame = FlacFixtures.frame(codedNumber = 0)
        val noStreamInfo = FlacFixtures.file(
            FlacFixtures.metadataBlock(1, ByteArray(4), last = true),
            frames = frame,
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            FlacContainer.open(MemorySource(noStreamInfo))
        }

        val badStreamInfoLength = "fLaC".toByteArray(Charsets.ISO_8859_1) +
            byteArrayOf(0x80.toByte(), 0, 0, 20) + ByteArray(20)
        assertThrows(DemuxException.MalformedContainer::class.java) {
            FlacContainer.open(MemorySource(badStreamInfoLength))
        }

        val metadataOverrun = "fLaC".toByteArray(Charsets.ISO_8859_1) +
            byteArrayOf(0x80.toByte(), 0, 1, 0) + ByteArray(16)
        assertThrows(DemuxException.MalformedContainer::class.java) {
            FlacContainer.open(MemorySource(metadataOverrun))
        }

        val missingFrame = FlacFixtures.file(
            FlacFixtures.metadataBlock(0, FlacFixtures.streamInfo(), last = true),
            frames = ByteArray(0),
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            FlacContainer.open(MemorySource(missingFrame))
        }

        val badSync = FlacFixtures.file(
            FlacFixtures.metadataBlock(0, FlacFixtures.streamInfo(), last = true),
            frames = byteArrayOf(0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06),
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            FlacContainer.open(MemorySource(badSync))
        }

        val header = FlacFixtures.frameHeader(codedNumber = 0)
        val badCrc = header.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0xFF).toByte() }
        val badHeader = FlacFixtures.file(
            FlacFixtures.metadataBlock(0, FlacFixtures.streamInfo(), last = true),
            frames = badCrc + byteArrayOf(0, 0, 0, 0),
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            FlacContainer.open(MemorySource(badHeader))
        }
    }

    @Test
    fun `非 FLAC 或过短输入返回 null`() {
        assertNull(FlacContainer.open(MemorySource(ByteArray(4))))
        assertNull(FlacContainer.open(MemorySource(ByteArray(64) { 0x33 })))
        val id3Only = ByteArrayOutputStream().apply {
            write("ID3".toByteArray(Charsets.ISO_8859_1))
            write(ByteArray(7))
        }.toByteArray()
        assertNull(FlacContainer.open(MemorySource(id3Only)))
    }

    @Test
    fun `STREAMINFO 块长与采样率范围按规范校验`() {
        val frame = FlacFixtures.frame(codedNumber = 0)
        val smallBlock = FlacFixtures.file(
            FlacFixtures.metadataBlock(0, FlacFixtures.streamInfo(minBlockSize = 8, maxBlockSize = 16), last = true),
            frames = frame,
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            FlacContainer.open(MemorySource(smallBlock))
        }

        val invertedBlock = FlacFixtures.file(
            FlacFixtures.metadataBlock(0, FlacFixtures.streamInfo(minBlockSize = 32, maxBlockSize = 16), last = true),
            frames = frame,
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            FlacContainer.open(MemorySource(invertedBlock))
        }

        val highRate = FlacFixtures.file(
            FlacFixtures.metadataBlock(
                0,
                FlacFixtures.streamInfo(sampleRate = 1_048_575, totalSamples = 16),
                last = true,
            ),
            frames = frame,
        )
        val format = checkNotNull(FlacContainer.open(MemorySource(highRate))).info.format as FlacStreamFormat
        assertEquals(1_048_575, format.sampleRate)
    }

    @Test
    fun `首帧编号与块尾越界被拒绝`() {
        val nonZeroFirst = FlacFixtures.file(
            FlacFixtures.metadataBlock(0, FlacFixtures.streamInfo(totalSamples = 32), last = true),
            frames = FlacFixtures.frame(codedNumber = 1),
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            FlacContainer.open(MemorySource(nonZeroFirst))
        }

        val overrun = FlacFixtures.file(
            FlacFixtures.metadataBlock(0, FlacFixtures.streamInfo(totalSamples = 15), last = true),
            frames = FlacFixtures.frame(codedNumber = 0),
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            FlacContainer.open(MemorySource(overrun))
        }
    }

    @Test
    fun `编码编号非最短或固定块帧号超 31 位被拒绝`() {
        val sevenByteFrameNumber = FlacFixtures.file(
            FlacFixtures.metadataBlock(0, FlacFixtures.streamInfo(totalSamples = 16), last = true),
            frames = FlacFixtures.frame(blockingVariable = false, codedNumber = 0x1_0000_0000L),
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            FlacContainer.open(MemorySource(sevenByteFrameNumber))
        }

        val header = ByteArrayOutputStream().apply {
            write(0xFF)
            write(0xF8)
            write(0x60)
            write(0x00)
            write(0xC0)
            write(0x80)
            write(15)
        }.toByteArray()
        val overlongFrame = header + byteArrayOf(FlacFixtures.crc8(header).toByte(), 0) + ByteArray(4)
        val overlong = FlacFixtures.file(
            FlacFixtures.metadataBlock(0, FlacFixtures.streamInfo(totalSamples = 16), last = true),
            frames = overlongFrame,
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            FlacContainer.open(MemorySource(overlong))
        }
    }

    @Test
    fun `元数据块类型 127 与重复注释块被拒绝`() {
        val frame = FlacFixtures.frame(codedNumber = 0)
        val forbiddenType = FlacFixtures.file(
            FlacFixtures.metadataBlock(0, FlacFixtures.streamInfo(totalSamples = 16), last = false),
            FlacFixtures.metadataBlock(127, ByteArray(4), last = true),
            frames = frame,
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            FlacContainer.open(MemorySource(forbiddenType))
        }

        val duplicateComment = FlacFixtures.file(
            FlacFixtures.metadataBlock(0, FlacFixtures.streamInfo(totalSamples = 16), last = false),
            FlacFixtures.metadataBlock(4, ByteArray(8), last = false),
            FlacFixtures.metadataBlock(4, ByteArray(8), last = true),
            frames = frame,
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            FlacContainer.open(MemorySource(duplicateComment))
        }
    }

    @Test
    fun `SEEKTABLE 结构非法时拒绝`() {
        val frame0 = FlacFixtures.frame(codedNumber = 0)
        val frame1 = FlacFixtures.frame(codedNumber = 1)
        val invalidLength = FlacFixtures.file(
            FlacFixtures.metadataBlock(0, FlacFixtures.streamInfo(totalSamples = 32), last = false),
            FlacFixtures.metadataBlock(3, ByteArray(17), last = true),
            frames = frame0 + frame1,
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            FlacContainer.open(MemorySource(invalidLength))
        }

        val unordered = FlacFixtures.file(
            FlacFixtures.metadataBlock(0, FlacFixtures.streamInfo(totalSamples = 32), last = false),
            FlacFixtures.metadataBlock(
                3,
                FlacFixtures.seekTable(listOf(16L to frame0.size.toLong(), 0L to 0L)),
                last = true,
            ),
            frames = frame0 + frame1,
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            FlacContainer.open(MemorySource(unordered))
        }

        val placeholder = ByteArray(18).also { for (index in 0..7) it[index] = 0xFF.toByte() }
        val validPoint = FlacFixtures.seekTable(listOf(0L to 0L))
        val placeholderBeforePoint = FlacFixtures.file(
            FlacFixtures.metadataBlock(0, FlacFixtures.streamInfo(totalSamples = 16), last = false),
            FlacFixtures.metadataBlock(3, placeholder + validPoint, last = true),
            frames = frame0,
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            FlacContainer.open(MemorySource(placeholderBeforePoint))
        }

        val mismatchSample = FlacFixtures.file(
            FlacFixtures.metadataBlock(0, FlacFixtures.streamInfo(totalSamples = 32), last = false),
            FlacFixtures.metadataBlock(3, FlacFixtures.seekTable(listOf(16L to 0L)), last = true),
            frames = frame0 + frame1,
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            FlacContainer.open(MemorySource(mismatchSample))
        }

        val duplicateTable = FlacFixtures.file(
            FlacFixtures.metadataBlock(0, FlacFixtures.streamInfo(totalSamples = 16), last = false),
            FlacFixtures.metadataBlock(3, validPoint, last = false),
            FlacFixtures.metadataBlock(3, validPoint, last = true),
            frames = frame0,
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            FlacContainer.open(MemorySource(duplicateTable))
        }
    }

    private data class CapturedPacket(
        val data: ByteArray,
        val timeUs: Long,
        val durationUs: Long,
        val isKeyframe: Boolean,
    )

    private fun readAllPackets(
        demuxer: AudioDemuxer,
        capacity: Int,
    ): List<CapturedPacket> {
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
