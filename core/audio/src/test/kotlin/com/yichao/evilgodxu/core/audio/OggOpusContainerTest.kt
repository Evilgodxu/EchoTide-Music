package com.yichao.evilgodxu.core.audio

import com.yichao.evilgodxu.core.audio.container.AudioDemuxer
import com.yichao.evilgodxu.core.audio.container.DemuxException
import com.yichao.evilgodxu.core.audio.container.DemuxRead
import com.yichao.evilgodxu.core.audio.MemorySource
import com.yichao.evilgodxu.core.audio.container.OpusStreamFormat
import com.yichao.evilgodxu.core.audio.container.PacketBuffer
import com.yichao.evilgodxu.core.audio.ogg.OggContainer
import com.yichao.evilgodxu.core.audio.ogg.OggPacketReader
import com.yichao.evilgodxu.core.audio.ogg.OggPageHeader
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OggOpusContainerTest {

    @Test
    fun `基本流解析格式并按 TOC 累计时间戳交付载荷`() {
        val serial = 0x1234L
        val head = OggFixtures.opusHead(channels = 2, preSkip = 312)
        val tags = OggFixtures.opusTags()
        val packets = listOf(
            OggFixtures.opusPacket(payloadSize = 32, seed = 0, toc = (19 shl 3) or 0),
            OggFixtures.opusPacket(payloadSize = 40, seed = 1, toc = (18 shl 3) or 0),
            OggFixtures.opusPacket(payloadSize = 36, seed = 2, toc = (17 shl 3) or 0),
            OggFixtures.opusPacket(payloadSize = 48, seed = 3, toc = (10 shl 3) or 0),
        )
        val headPage = OggFixtures.page(serial, 0, OggPageHeader.TYPE_BOS, 0, listOf(head))
        val tagsPage = OggFixtures.page(serial, 1, 0, 0, listOf(tags))
        val audioPage = OggFixtures.page(
            serial,
            2,
            OggPageHeader.TYPE_EOS,
            3_600,
            packets,
        )
        val file = OggFixtures.concat(headPage, tagsPage, audioPage)
        val source = MemorySource(file)
        val demuxer = checkNotNull(OggContainer.open(source))
        val format = demuxer.info.format as OpusStreamFormat

        assertEquals(48_000, format.sampleRate)
        assertEquals(2, format.channelCount)
        assertEquals(312, format.preSkipSamples)
        assertEquals(48_000L, format.inputSampleRate)
        assertEquals(0, format.outputGainQ8)
        assertEquals(0, format.mappingFamily)
        assertEquals(1, format.streamCount)
        assertEquals(1, format.coupledCount)
        assertEquals(312, demuxer.info.encoderDelaySamples)
        assertEquals(0, demuxer.info.encoderPaddingSamples)
        val expectedAudioHeaderSize = 27 + packets.size
        val expectedDataStart = (headPage.size + tagsPage.size + expectedAudioHeaderSize).toLong()
        assertEquals(expectedDataStart, demuxer.info.dataStartOffset)
        assertEquals((file.size - expectedDataStart), demuxer.info.dataLengthBytes)
        assertEquals(75_000L, demuxer.info.durationUs)
        assertTrue(demuxer.seekIndex.isSeekable)
        assertFalse(demuxer.seekIndex.isEstimated)

        val snapshots = readAll(demuxer, capacity = 512)
        assertEquals(4, snapshots.size)
        assertEquals(listOf(0L, 20_000L, 30_000L, 35_000L), snapshots.map { it.timeUs })
        assertEquals(listOf(20_000L, 10_000L, 5_000L,40_000L), snapshots.map { it.durationUs })
        packets.forEachIndexed { index, packet ->
            assertArrayEquals(packet, snapshots[index].data)
            assertTrue(snapshots[index].isKeyframe)
        }
        demuxer.close()
        assertTrue(source.closed)
    }

    @Test
    fun `多帧编码按包内帧数推进时间线`() {
        val serial = 0x2345L
        val packets = listOf(
            OggFixtures.opusPacketWithCode(toc = (19 shl 3) or 1, payloadSize = 48, seed = 1),
            OggFixtures.opusPacketWithCode(toc = (19 shl 3) or 2, payloadSize = 52, seed = 2),
            OggFixtures.opusPacketWithCode(
                toc = (19 shl 3) or 3,
                secondByte = 3,
                payloadSize = 56,
                seed = 3,
            ),
        )
        val file = OggFixtures.concat(
            OggFixtures.page(serial, 0, OggPageHeader.TYPE_BOS, 0, listOf(OggFixtures.opusHead())),
            OggFixtures.page(serial, 1, 0, 0, listOf(OggFixtures.opusTags())),
            OggFixtures.page(serial, 2, OggPageHeader.TYPE_EOS, 6_720, packets),
        )
        val demuxer = checkNotNull(OggContainer.open(MemorySource(file)))
        val snapshots = readAll(demuxer, capacity = 512)

        assertEquals(3, snapshots.size)
        assertEquals(listOf(0L, 40_000L, 80_000L), snapshots.map { it.timeUs })
        assertEquals(listOf(40_000L, 40_000L, 60_000L), snapshots.map { it.durationUs })
        assertEquals(140_000L, demuxer.info.durationUs)
        demuxer.close()
    }

    @Test
    fun `跨页续包重组为完整包且从续页开始读取时丢弃残段`() {
        val serial = 0x3456L
        val firstPacket = OggFixtures.opusPacket(payloadSize = 400, seed = 4)
        val secondPacket = OggFixtures.opusPacket(payloadSize = 32, seed = 5)
        val headPage = OggFixtures.page(serial, 0, OggPageHeader.TYPE_BOS, 0, listOf(OggFixtures.opusHead()))
        val tagsPage = OggFixtures.page(serial, 1, 0, 0, listOf(OggFixtures.opusTags()))
        val firstPart = OggFixtures.rawPage(
            serial,
            2,
            0,
            -1L,
            byteArrayOf(255.toByte()),
            firstPacket.copyOfRange(0, 255),
        )
        val secondPart = OggFixtures.rawPage(
            serial,
            3,
            OggPageHeader.TYPE_CONTINUED or OggPageHeader.TYPE_EOS,
            1_920,
            byteArrayOf(145.toByte(), secondPacket.size.toByte()),
            OggFixtures.concat(firstPacket.copyOfRange(255, firstPacket.size), secondPacket),
        )
        val file = OggFixtures.concat(headPage, tagsPage, firstPart, secondPart)
        val demuxer = checkNotNull(OggContainer.open(MemorySource(file)))
        val expectedStart = (headPage.size + tagsPage.size + 28).toLong()
        assertEquals(expectedStart, demuxer.info.dataStartOffset)

        val snapshots = readAll(demuxer, capacity = 512)
        assertEquals(2, snapshots.size)
        assertArrayEquals(firstPacket, snapshots[0].data)
        assertArrayEquals(secondPacket, snapshots[1].data)
        assertEquals(0L, snapshots[0].timeUs)
        assertEquals(20_000L, snapshots[1].timeUs)
        assertEquals(40_000L, demuxer.info.durationUs)
        demuxer.close()

        val reader = OggPacketReader(MemorySource(file), serial)
        reader.startAt((headPage.size + tagsPage.size + firstPart.size).toLong())
        assertTrue(reader.next())
        assertArrayEquals(secondPacket, reader.bytes.copyOf(reader.length))
        assertEquals(
            (headPage.size + tagsPage.size + firstPart.size + 29 + 145).toLong(),
            reader.packetStartOffset,
        )
        assertFalse(reader.next())
    }

    @Test
    fun `多逻辑流按 serial 过滤且跳过页间垃圾`() {
        val serial = 0x4567L
        val otherSerial = 0x9999L
        val headPage = OggFixtures.page(serial, 0, OggPageHeader.TYPE_BOS, 0, listOf(OggFixtures.opusHead()))
        val otherPage1 = OggFixtures.page(
            otherSerial,
            0,
            OggPageHeader.TYPE_BOS,
            0,
            listOf(OggFixtures.opusHead(channels = 1)),
        )
        val tagsPage = OggFixtures.page(serial, 1, 0, 0, listOf(OggFixtures.opusTags()))
        val gap = ByteArray(17) { 0x5A }
        val otherPage2 = OggFixtures.page(
            otherSerial,
            1,
            OggPageHeader.TYPE_EOS,
            999_999,
            listOf(OggFixtures.opusPacket(24, seed = 9)),
        )
        val audioPackets = (0 until 3).map { OggFixtures.opusPacket(32, seed = it) }
        val audioPage = OggFixtures.page(
            serial,
            2,
            OggPageHeader.TYPE_EOS,
            2_880,
            audioPackets,
        )
        val file = OggFixtures.concat(headPage, otherPage1, tagsPage, gap, otherPage2, audioPage)
        val demuxer = checkNotNull(OggContainer.open(MemorySource(file)))
        val expectedDataStart = (file.size - audioPage.size + 27 + 3).toLong()
        assertEquals(expectedDataStart, demuxer.info.dataStartOffset)
        assertEquals(60_000L, demuxer.info.durationUs)

        val snapshots = readAll(demuxer, capacity = 512)
        assertEquals(3, snapshots.size)
        audioPackets.forEachIndexed { index, packet ->
            assertArrayEquals(packet, snapshots[index].data)
            assertEquals(index * 20_000L, snapshots[index].timeUs)
        }
        demuxer.close()
    }

    @Test
    fun `损坏页跳过并继续读取后续合法页`() {
        val serial = 0x5678L
        val headPage = OggFixtures.page(serial, 0, OggPageHeader.TYPE_BOS, 0, listOf(OggFixtures.opusHead()))
        val tagsPage = OggFixtures.page(serial, 1, 0, 0, listOf(OggFixtures.opusTags()))
        val badPackets = listOf(
            OggFixtures.opusPacket(40, seed = 10),
            OggFixtures.opusPacket(44, seed = 11),
        )
        val corruptedPage = OggFixtures.page(serial, 2, 0, 1_920, badPackets).also {
            it[it.size - 1] = (it[it.size - 1].toInt() xor 0x01).toByte()
        }
        val goodPackets = listOf(
            OggFixtures.opusPacket(36, seed = 12),
            OggFixtures.opusPacket(40, seed = 13),
        )
        val goodPage = OggFixtures.page(serial, 3, OggPageHeader.TYPE_EOS, 1_920, goodPackets)
        val file = OggFixtures.concat(headPage, tagsPage, corruptedPage, goodPage)
        val demuxer = checkNotNull(OggContainer.open(MemorySource(file)))
        val snapshots = readAll(demuxer, capacity = 512)

        assertEquals(2, snapshots.size)
        goodPackets.forEachIndexed { index, packet ->
            assertArrayEquals(packet, snapshots[index].data)
            assertEquals(index * 20_000L, snapshots[index].timeUs)
        }
        assertEquals(40_000L, demuxer.info.durationUs)
        demuxer.close()
    }

    @Test
    fun `尾部截断页忽略且时长取最后完整页 granule`() {
        val serial = 0x6789L
        val headPage = OggFixtures.page(serial, 0, OggPageHeader.TYPE_BOS, 0, listOf(OggFixtures.opusHead()))
        val tagsPage = OggFixtures.page(serial, 1, 0, 0, listOf(OggFixtures.opusTags()))
        val goodPackets = listOf(
            OggFixtures.opusPacket(32, seed = 20),
            OggFixtures.opusPacket(34, seed = 21),
        )
        val audioPage = OggFixtures.page(serial, 2, 0, 1_920, goodPackets)
        val truncatedPage = OggFixtures.page(
            serial,
            3,
            OggPageHeader.TYPE_EOS,
            3_840,
            listOf(OggFixtures.opusPacket(38, seed = 22), OggFixtures.opusPacket(40, seed = 23)),
        ).let { it.copyOf(it.size / 2) }
        val file = OggFixtures.concat(headPage, tagsPage, audioPage, truncatedPage)
        val demuxer = checkNotNull(OggContainer.open(MemorySource(file)))

        assertEquals(40_000L, demuxer.info.durationUs)
        val snapshots = readAll(demuxer, capacity = 512)
        assertEquals(2, snapshots.size)
        goodPackets.forEachIndexed { index, packet ->
            assertArrayEquals(packet, snapshots[index].data)
        }
        demuxer.close()
    }

    @Test
    fun `前置 ID3 标签后定位到页边界并按目标跳过页内前序包`() {
        val serial = 0x789AL
        val prefix = OggFixtures.id3v2(payloadSize = 24)
        val headPage = OggFixtures.page(serial, 0, OggPageHeader.TYPE_BOS, 0, listOf(OggFixtures.opusHead()))
        val tagsPage = OggFixtures.page(serial, 1, 0, 0, listOf(OggFixtures.opusTags()))
        val allPackets = (0 until 10).map { OggFixtures.opusPacket(32, seed = it) }
        val audioPageA = OggFixtures.page(serial, 2, 0, 4_800, allPackets.subList(0, 5))
        val audioPageB = OggFixtures.page(serial, 3, OggPageHeader.TYPE_EOS, 9_600, allPackets.subList(5, 10))
        val file = OggFixtures.concat(prefix, headPage, tagsPage, audioPageA, audioPageB)
        val pageAOffset = (prefix.size + headPage.size + tagsPage.size).toLong()
        val pageBOffset = pageAOffset + audioPageA.size
        val demuxer = checkNotNull(OggContainer.open(MemorySource(file)))
        val index = demuxer.seekIndex

        assertEquals(200_000L, demuxer.info.durationUs)
        val start = index.resolve(0L)
        assertEquals(pageAOffset, start.byteOffset)
        assertEquals(0L, start.timeUs)
        assertTrue(start.exact)
        val aligned = index.resolve(100_000L)
        assertEquals(pageBOffset, aligned.byteOffset)
        assertEquals(100_000L, aligned.timeUs)
        assertTrue(aligned.exact)
        val inside = index.resolve(110_000L)
        assertEquals(pageBOffset, inside.byteOffset)
        assertEquals(100_000L, inside.timeUs)
        assertFalse(inside.exact)
        val pastEnd = index.resolve(250_000L)
        assertEquals(file.size.toLong(), pastEnd.byteOffset)
        assertEquals(200_000L, pastEnd.timeUs)
        assertTrue(pastEnd.exact)

        val seekTarget = demuxer.seek(110_000L)
        assertEquals(pageBOffset, seekTarget.byteOffset)
        val packet = PacketBuffer(ByteBuffer.allocateDirect(512))
        assertEquals(DemuxRead.Packet, demuxer.read(packet))
        val firstData = ByteArray(packet.payload.remaining())
        packet.payload.get(firstData)
        assertArrayEquals(allPackets[5], firstData)
        assertEquals(100_000L, packet.timeUs)
        assertEquals(20_000L, packet.durationUs)
        assertEquals(DemuxRead.Packet, demuxer.read(packet))
        val secondData = ByteArray(packet.payload.remaining())
        packet.payload.get(secondData)
        assertArrayEquals(allPackets[6], secondData)
        assertEquals(120_000L, packet.timeUs)

        val endTarget = demuxer.seek(200_000L)
        assertEquals(file.size.toLong(), endTarget.byteOffset)
        assertEquals(200_000L, endTarget.timeUs)
        assertEquals(DemuxRead.EndOfStream, demuxer.read(packet))
        assertEquals(0, packet.payload.remaining())

        val restart = demuxer.seek(0L)
        assertEquals(pageAOffset, restart.byteOffset)
        assertEquals(DemuxRead.Packet, demuxer.read(packet))
        val restartData = ByteArray(packet.payload.remaining())
        packet.payload.get(restartData)
        assertArrayEquals(allPackets[0], restartData)
        assertEquals(0L, packet.timeUs)
        demuxer.close()
    }

    @Test
    fun `映射族与流中重复头包跳过且不推进时间线`() {
        val serial = 0x89ABL
        val head = OggFixtures.opusHead(
            channels = 6,
            preSkip = 312,
            inputSampleRate = 8_000,
            outputGain = 256,
            mappingFamily = 1,
            streamCount = 4,
            coupledCount = 2,
            mapping = listOf(0, 1, 2, 3, 4, 5),
        )
        val tags = OggFixtures.opusTags()
        val packets = (0 until 4).map { OggFixtures.opusPacket(30, seed = 30 + it) }
        val headPage = OggFixtures.page(serial, 0, OggPageHeader.TYPE_BOS, 0, listOf(head))
        val tagsPage = OggFixtures.page(serial, 1, 0, 0, listOf(tags))
        val duplicatePage = OggFixtures.page(serial, 2, 0, 0, listOf(head, tags))
        val audioPageA = OggFixtures.page(serial, 3, 0, 1_920, packets.subList(0, 2))
        val midDuplicatePage = OggFixtures.page(serial, 4, 0, 1_920, listOf(head, tags))
        val audioPageB = OggFixtures.page(
            serial,
            5,
            OggPageHeader.TYPE_EOS,
            3_840,
            packets.subList(2, 4),
        )
        val file = OggFixtures.concat(
            headPage,
            tagsPage,
            duplicatePage,
            audioPageA,
            midDuplicatePage,
            audioPageB,
        )
        val demuxer = checkNotNull(OggContainer.open(MemorySource(file)))
        val format = demuxer.info.format as OpusStreamFormat

        assertEquals(6, format.channelCount)
        assertEquals(8_000L, format.inputSampleRate)
        assertEquals(256, format.outputGainQ8)
        assertEquals(1, format.mappingFamily)
        assertEquals(4, format.streamCount)
        assertEquals(2, format.coupledCount)
        assertEquals(listOf(0, 1, 2, 3, 4, 5), format.channelMapping)
        assertEquals(
            (headPage.size + tagsPage.size + duplicatePage.size + 27 + 2).toLong(),
            demuxer.info.dataStartOffset,
        )
        assertEquals(80_000L, demuxer.info.durationUs)
        val snapshots = readAll(demuxer, capacity = 512)
        assertEquals(4, snapshots.size)
        assertEquals(listOf(0L, 20_000L, 40_000L, 60_000L), snapshots.map { it.timeUs })
        packets.forEachIndexed { index, packet ->
            assertArrayEquals(packet, snapshots[index].data)
        }
        demuxer.close()
    }

    @Test
    fun `缓冲容量不足拒绝读取且短读源完整交付`() {
        val serial = 0x9ABCL
        val packet = OggFixtures.opusPacket(payloadSize = 600, seed = 40)
        val file = OggFixtures.concat(
            OggFixtures.page(serial, 0, OggPageHeader.TYPE_BOS, 0, listOf(OggFixtures.opusHead())),
            OggFixtures.page(serial, 1, 0, 0, listOf(OggFixtures.opusTags())),
            OggFixtures.page(serial, 2, OggPageHeader.TYPE_EOS, 960, listOf(packet)),
        )
        val demuxer = checkNotNull(OggContainer.open(MemorySource(file)))
        val small = PacketBuffer(ByteBuffer.allocateDirect(256))
        assertThrows(IllegalArgumentException::class.java) { demuxer.read(small) }
        demuxer.close()

        val shortReadSource = MemorySource(file, maxRead = 3)
        val shortReadDemuxer = checkNotNull(OggContainer.open(shortReadSource))
        val snapshots = readAll(shortReadDemuxer, capacity = 1_024)
        assertEquals(1, snapshots.size)
        assertArrayEquals(packet, snapshots[0].data)
        assertEquals(0L, snapshots[0].timeUs)
        shortReadDemuxer.close()
        assertTrue(shortReadSource.closed)
    }

    @Test
    fun `非 Ogg 或未知编码返回空且不接管数据源`() {
        assertNull(OggContainer.open(MemorySource(ByteArray(0))))
        assertNull(OggContainer.open(MemorySource(ByteArray(64) { 0x11 })))
        val nonBos = OggFixtures.page(
            0x1111L,
            0,
            0,
            0,
            listOf(OggFixtures.opusHead()),
        )
        assertNull(OggContainer.open(MemorySource(nonBos)))
        val unknownCodec = OggFixtures.page(
            0x1111L,
            0,
            OggPageHeader.TYPE_BOS,
            0,
            listOf("unknown-codec".toByteArray()),
        )
        assertNull(OggContainer.open(MemorySource(unknownCodec)))
        val corruptedFirstPage = OggFixtures.page(
            0x1111L,
            0,
            OggPageHeader.TYPE_BOS,
            0,
            listOf(OggFixtures.opusHead()),
        ).also { it[it.size - 1] = (it[it.size - 1].toInt() xor 0x01).toByte() }
        assertNull(OggContainer.open(MemorySource(corruptedFirstPage)))
        val noAudio = OggFixtures.concat(
            OggFixtures.page(0x1111L, 0, OggPageHeader.TYPE_BOS, 0, listOf(OggFixtures.opusHead())),
            OggFixtures.page(0x1111L, 1, OggPageHeader.TYPE_EOS, 0, listOf(OggFixtures.opusTags())),
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            OggContainer.open(MemorySource(noAudio))
        }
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