package com.yichao.evilgodxu.core.audio

import com.yichao.evilgodxu.core.audio.container.DemuxException
import com.yichao.evilgodxu.core.audio.container.DemuxRead
import com.yichao.evilgodxu.core.audio.MemorySource
import com.yichao.evilgodxu.core.audio.container.PacketBuffer
import com.yichao.evilgodxu.core.audio.ogg.OggContainer
import com.yichao.evilgodxu.core.audio.ogg.OggPageHeader
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** Ogg FLAC 映射页布局与头部包计数校验 */
class OggFlacMappingTest {

    @Test
    fun `映射头计数与末块标记确定头部包边界`() {
        val demuxer = checkNotNull(OggContainer.open(MemorySource(buildFile())))
        val packet = PacketBuffer(ByteBuffer.allocateDirect(256))
        assertEquals(DemuxRead.Packet, demuxer.read(packet))
        assertEquals(FRAME.size, packet.payload.remaining())
        assertEquals(4_000L, packet.durationUs)

        // 头部包计数为 0 表示未知，按末块标记跳过
        val unknownCount = buildFile(mapping = mappingHeader(headerPackets = 0))
        checkNotNull(OggContainer.open(MemorySource(unknownCount))).close()

        // STREAMINFO 即末块且计数为 0 时没有后续头部包
        val onlyStreamInfo = buildFile(
            mapping = mappingHeader(headerPackets = 0, streamInfoLast = true),
            headers = emptyList(),
        )
        checkNotNull(OggContainer.open(MemorySource(onlyStreamInfo))).close()
    }

    @Test
    fun `头部页 granule 非零或首音频包未另起新页被拒绝`() {
        val nonZeroGranule = buildFile(headerPageGranule = 1L)
        assertThrows(DemuxException.MalformedContainer::class.java) {
            OggContainer.open(MemorySource(nonZeroGranule))
        }

        val sharedPage = buildFile(shareHeaderPageWithAudio = true)
        assertThrows(DemuxException.MalformedContainer::class.java) {
            OggContainer.open(MemorySource(sharedPage))
        }
    }

    @Test
    fun `头部包计数与末块标记矛盾时拒绝`() {
        val countMismatch = buildFile(mapping = mappingHeader(headerPackets = 1))
        assertThrows(DemuxException.MalformedContainer::class.java) {
            OggContainer.open(MemorySource(countMismatch))
        }

        val contradictory = buildFile(mapping = mappingHeader(streamInfoLast = true))
        assertThrows(DemuxException.MalformedContainer::class.java) {
            OggContainer.open(MemorySource(contradictory))
        }
    }

    private fun mappingHeader(headerPackets: Int = 2, streamInfoLast: Boolean = false): ByteArray =
        OggFixtures.oggFlacMappingHeader().also {
            it[7] = (headerPackets ushr 8).toByte()
            it[8] = headerPackets.toByte()
            if (streamInfoLast) it[13] = 0x80.toByte()
        }

    private fun buildFile(
        mapping: ByteArray = mappingHeader(),
        headers: List<ByteArray> = listOf(
            OggFixtures.oggFlacMetadataPacket(4, last = false),
            OggFixtures.oggFlacMetadataPacket(1, last = true),
        ),
        headerPageGranule: Long = 0L,
        shareHeaderPageWithAudio: Boolean = false,
    ): ByteArray {
        val serial = 0x1234L
        val pages = mutableListOf<ByteArray>()
        pages += OggFixtures.page(serial, 0, OggPageHeader.TYPE_BOS, 0, listOf(mapping))
        if (headers.isEmpty()) {
            pages += OggFixtures.page(serial, 1, OggPageHeader.TYPE_EOS, 192, listOf(FRAME))
        } else if (shareHeaderPageWithAudio) {
            pages += OggFixtures.page(
                serial,
                1,
                OggPageHeader.TYPE_EOS,
                192,
                headers + FRAME,
            )
        } else {
            pages += OggFixtures.page(serial, 1, 0, headerPageGranule, headers)
            pages += OggFixtures.page(serial, 2, OggPageHeader.TYPE_EOS, 192, listOf(FRAME))
        }
        return OggFixtures.concat(*pages.toTypedArray())
    }

    private companion object {
        val FRAME = OggFixtures.flacFrame(1, 192)
    }
}