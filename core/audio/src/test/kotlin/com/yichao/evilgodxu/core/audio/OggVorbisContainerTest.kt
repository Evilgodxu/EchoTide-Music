package com.yichao.evilgodxu.core.audio

import com.yichao.evilgodxu.core.audio.container.AudioDemuxer
import com.yichao.evilgodxu.core.audio.container.DemuxException
import com.yichao.evilgodxu.core.audio.container.DemuxRead
import com.yichao.evilgodxu.core.audio.MemorySource
import com.yichao.evilgodxu.core.audio.container.PacketBuffer
import com.yichao.evilgodxu.core.audio.container.VorbisStreamFormat
import com.yichao.evilgodxu.core.audio.ogg.OggContainer
import com.yichao.evilgodxu.core.audio.ogg.OggPacketReader
import com.yichao.evilgodxu.core.audio.ogg.OggPageHeader
import com.yichao.evilgodxu.core.audio.ogg.OggPageReader
import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OggVorbisContainerTest {

    @Test
    fun `多页流按块长公式累计样本并交付附加样本数的包`() {
        val headers = loadSampleHeaders()
        val serial = 0x2468L
        val packets = audioPackets(sampleCount = 12)
        val packetSamples = LongArray(packets.size) { index ->
            when (index) {
                0 -> 0L
                1 -> 576L
                else -> 1_024L
            }
        }
        val headPage = OggFixtures.page(serial, 0, OggPageHeader.TYPE_BOS, 0, listOf(headers.identification))
        val commentSetupPage = OggFixtures.page(serial, 1, 0, 0, listOf(headers.comment, headers.setup))
        val pageA = OggFixtures.page(serial, 2, 0, 2_624, packets.subList(0, 4))
        val pageB = OggFixtures.page(serial, 3, 0, 6_720, packets.subList(4, 8))
        val pageC = OggFixtures.page(serial, 4, OggPageHeader.TYPE_EOS, 10_816, packets.subList(8, 12))
        val file = OggFixtures.concat(headPage, commentSetupPage, pageA, pageB, pageC)
        val source = MemorySource(file)
        val demuxer = checkNotNull(OggContainer.open(source))
        val format = demuxer.info.format as VorbisStreamFormat

        assertEquals(44_100, format.sampleRate)
        assertEquals(1, format.channelCount)
        assertEquals(256, format.blockSize0)
        assertEquals(2_048, format.blockSize1)
        assertArrayEquals(headers.identification, format.identificationHeader)
        assertArrayEquals(headers.setup, format.setupHeader)
        assertEquals(0, demuxer.info.encoderDelaySamples)
        val expectedDataStart = (headPage.size + commentSetupPage.size + 27 + 4).toLong()
        assertEquals(expectedDataStart, demuxer.info.dataStartOffset)
        assertEquals((file.size - expectedDataStart), demuxer.info.dataLengthBytes)
        assertEquals(10_816L * 1_000_000L / 44_100L, demuxer.info.durationUs)

        val snapshots = readAll(demuxer, capacity = 256)
        val expectedSamples = longArrayOf(0, 0, 576, 1_600, 2_624, 3_648, 4_672, 5_696, 6_720, 7_744, 8_768, 9_792)
        assertEquals(packets.size, snapshots.size)
        packets.forEachIndexed { index, packet ->
            val expected = expectedPacked(packet, packetSamples[index])
            assertArrayEquals(expected, snapshots[index].data)
            assertEquals(expectedSamples[index] * 1_000_000L / 44_100L, snapshots[index].timeUs)
            val endSamples = expectedSamples[index] + packetSamples[index]
            val expectedDuration = endSamples * 1_000_000L / 44_100L -
                expectedSamples[index] * 1_000_000L / 44_100L
            if (index != 0) {
                assertEquals(expectedDuration, snapshots[index].durationUs)
            } else {
                assertEquals(0L, snapshots[index].durationUs)
            }
            assertTrue(snapshots[index].isKeyframe)
        }
        val pageBOffset = (headPage.size + commentSetupPage.size + pageA.size).toLong()
        val index = demuxer.seekIndex
        val aligned = index.resolve(100_000L)
        assertEquals(pageBOffset, aligned.byteOffset)
        assertEquals(2_624L * 1_000_000L / 44_100L, aligned.timeUs)
        assertFalse(aligned.exact)
        val start = index.resolve(0L)
        assertEquals((headPage.size + commentSetupPage.size).toLong(), start.byteOffset)
        assertEquals(0L, start.timeUs)
        assertTrue(start.exact)
        demuxer.close()
        assertTrue(source.closed)
    }

    @Test
    fun `定位到页边界后从上一页末包块长恢复时间线`() {
        val headers = loadSampleHeaders()
        val serial = 0x3579L
        val packets = audioPackets(sampleCount = 12)
        val headPage = OggFixtures.page(serial, 0, OggPageHeader.TYPE_BOS, 0, listOf(headers.identification))
        val commentSetupPage = OggFixtures.page(serial, 1, 0, 0, listOf(headers.comment, headers.setup))
        val pageA = OggFixtures.page(serial, 2, 0, 2_624, packets.subList(0, 4))
        val pageB = OggFixtures.page(serial, 3, 0, 6_720, packets.subList(4, 8))
        val pageC = OggFixtures.page(serial, 4, OggPageHeader.TYPE_EOS, 10_816, packets.subList(8, 12))
        val file = OggFixtures.concat(headPage, commentSetupPage, pageA, pageB, pageC)
        val fullSnapshots = readAll(checkNotNull(OggContainer.open(MemorySource(file))), capacity = 256)
        val demuxer = checkNotNull(OggContainer.open(MemorySource(file)))

        val pageBOffset = (headPage.size + commentSetupPage.size + pageA.size).toLong()
        val target = demuxer.seek(100_000L)
        assertEquals(pageBOffset, target.byteOffset)
        assertEquals(2_624L * 1_000_000L / 44_100L, target.timeUs)
        val first = readOne(demuxer)
        assertArrayEquals(fullSnapshots[5].data, first.data)
        assertEquals(fullSnapshots[5].timeUs, first.timeUs)
        assertEquals(fullSnapshots[5].durationUs, first.durationUs)

        val restart = demuxer.seek(0L)
        assertEquals((headPage.size + commentSetupPage.size).toLong(), restart.byteOffset)
        val firstPacket = readOne(demuxer)
        assertArrayEquals(fullSnapshots[0].data, firstPacket.data)
        assertEquals(0L, firstPacket.timeUs)
        assertEquals(0L, firstPacket.durationUs)

        val end = demuxer.seek(9_999_999L)
        assertEquals(file.size.toLong(), end.byteOffset)
        val packet = PacketBuffer(ByteBuffer.allocateDirect(256))
        assertEquals(DemuxRead.EndOfStream, demuxer.read(packet))
        demuxer.close()
    }

    @Test
    fun `缺少头部或头部损坏时拒绝打开`() {
        val headers = loadSampleHeaders()
        val serial = 0x468AL
        val packet = byteArrayOf(0x00) + ByteArray(15) { 0x11 }
        val missingComment = OggFixtures.concat(
            OggFixtures.page(serial, 0, OggPageHeader.TYPE_BOS, 0, listOf(headers.identification)),
            OggFixtures.page(serial, 1, OggPageHeader.TYPE_EOS, 0, listOf(headers.setup)),
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            OggContainer.open(MemorySource(missingComment))
        }
        val badIdentification = headers.identification.copyOf().also { it[11] = 0 }
        val badIdentStream = OggFixtures.page(serial, 0, OggPageHeader.TYPE_BOS, 0, listOf(badIdentification))
        assertThrows(DemuxException.MalformedContainer::class.java) {
            OggContainer.open(MemorySource(badIdentStream))
        }
        val badComment = headers.comment.copyOf().also { it[it.size - 1] = 0 }
        val badCommentStream = OggFixtures.concat(
            OggFixtures.page(serial, 0, OggPageHeader.TYPE_BOS, 0, listOf(headers.identification)),
            OggFixtures.page(serial, 1, 0, 0, listOf(badComment)),
            OggFixtures.page(serial, 2, OggPageHeader.TYPE_EOS, 0, listOf(headers.setup)),
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            OggContainer.open(MemorySource(badCommentStream))
        }
        val truncatedSetup = headers.setup.copyOf(headers.setup.size / 2)
        val badSetupStream = OggFixtures.concat(
            OggFixtures.page(serial, 0, OggPageHeader.TYPE_BOS, 0, listOf(headers.identification)),
            OggFixtures.page(serial, 1, 0, 0, listOf(headers.comment, truncatedSetup)),
            OggFixtures.page(serial, 2, OggPageHeader.TYPE_EOS, 0, listOf(packet)),
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            OggContainer.open(MemorySource(badSetupStream))
        }
    }

    @Test
    fun `包缓冲容量不足拒绝读取`() {
        val headers = loadSampleHeaders()
        val serial = 0x579BL
        val packet = audioPackets(sampleCount = 1).first()
        val file = OggFixtures.concat(
            OggFixtures.page(serial, 0, OggPageHeader.TYPE_BOS, 0, listOf(headers.identification)),
            OggFixtures.page(serial, 1, 0, 0, listOf(headers.comment, headers.setup)),
            OggFixtures.page(serial, 2, OggPageHeader.TYPE_EOS, 0, listOf(packet)),
        )
        val demuxer = checkNotNull(OggContainer.open(MemorySource(file)))
        val small = PacketBuffer(ByteBuffer.allocateDirect(packet.size))
        assertThrows(IllegalArgumentException::class.java) { demuxer.read(small) }
        demuxer.close()
    }

    private data class SampleHeaders(
        val identification: ByteArray,
        val comment: ByteArray,
        val setup: ByteArray,
    )

    private fun loadSampleHeaders(): SampleHeaders {
        val bytes = File("src/test/resources/audio/sample.ogg").readBytes()
        val probe = OggPageReader(MemorySource(bytes))
        check(probe.loadPageAt(0L))
        val reader = OggPacketReader(MemorySource(bytes), probe.header.serialNumber)
        reader.startAt(0L)
        check(reader.next())
        val identification = reader.bytes.copyOf(reader.length)
        check(reader.next())
        val comment = reader.bytes.copyOf(reader.length)
        check(reader.next())
        val setup = reader.bytes.copyOf(reader.length)
        return SampleHeaders(identification, comment, setup)
    }

    private fun audioPackets(sampleCount: Int): List<ByteArray> = List(sampleCount) { index ->
        val mode = if (index == 0) 0x00 else 0x02
        ByteArray(20) { position ->
            if (position == 0) mode.toByte() else ((position * 13 + index * 29 + 1) % 251).toByte()
        }
    }

    private fun expectedPacked(packet: ByteArray, samples: Long): ByteArray =
        packet + byteArrayOf(
            (samples and 0xFFL).toByte(),
            ((samples ushr 8) and 0xFFL).toByte(),
            ((samples ushr 16) and 0xFFL).toByte(),
            ((samples ushr 24) and 0xFFL).toByte(),
        )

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
            val data = ByteArray(packet.payload.remaining())
            packet.payload.get(data)
            out += PacketSnapshot(data, packet.timeUs, packet.durationUs, packet.isKeyframe)
        }
        return out
    }

    private fun readOne(demuxer: AudioDemuxer): PacketSnapshot {
        val packet = PacketBuffer(ByteBuffer.allocateDirect(256))
        assertEquals(DemuxRead.Packet, demuxer.read(packet))
        val data = ByteArray(packet.payload.remaining())
        packet.payload.get(data)
        return PacketSnapshot(data, packet.timeUs, packet.durationUs, packet.isKeyframe)
    }
}