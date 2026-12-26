package com.yichao.evilgodxu.core.audio.ogg

import com.yichao.evilgodxu.core.audio.OggFixtures
import com.yichao.evilgodxu.core.audio.container.DemuxException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OggFlacTest {

    @Test
    fun `映射头解析 STREAMINFO 与可选总样本`() {
        val header = OggFixtures.oggFlacMappingHeader(
            sampleRate = 96_000,
            channels = 1,
            bitsPerSample = 24,
            minBlockSize = 1_024,
            maxBlockSize = 4_096,
            totalSamples = 123_456L,
        )
        assertTrue(OggFlac.isMappingHeader(header, header.size))
        val format = OggFlac.parseMappingHeader(header, header.size)
        assertEquals(96_000, format.sampleRate)
        assertEquals(1, format.channelCount)
        assertEquals(24, format.bitsPerSample)
        assertEquals(1_024, format.minBlockSize)
        assertEquals(4_096, format.maxBlockSize)
        assertEquals(123_456L, format.totalSamples)
        assertEquals(123_456L * 1_000_000L / 96_000L, format.durationUs)
    }

    @Test
    fun `非法映射头拒绝`() {
        assertFalse(OggFlac.isMappingHeader(ByteArray(4), 4))
        assertThrows(DemuxException.MalformedContainer::class.java) {
            OggFlac.parseMappingHeader(ByteArray(50), 50)
        }
        val wrongVersion = OggFixtures.oggFlacMappingHeader().also { it[5] = 2 }
        assertThrows(DemuxException.MalformedContainer::class.java) {
            OggFlac.parseMappingHeader(wrongVersion, wrongVersion.size)
        }
        val missingMarker = OggFixtures.oggFlacMappingHeader().also { it[9] = 'x'.code.toByte() }
        assertThrows(DemuxException.MalformedContainer::class.java) {
            OggFlac.parseMappingHeader(missingMarker, missingMarker.size)
        }
        val wrongBlock = OggFixtures.oggFlacMappingHeader().also { it[13] = 3 }
        assertThrows(DemuxException.MalformedContainer::class.java) {
            OggFlac.parseMappingHeader(wrongBlock, wrongBlock.size)
        }
    }

    @Test
    fun `帧头块长键覆盖定长显式与非法键`() {
        for ((key, expected) in listOf(1 to 192, 2 to 576, 3 to 1_152, 4 to 2_304, 5 to 4_608)) {
            val frame = OggFixtures.flacFrame(key, expected)
            assertEquals(expected, OggFlac.frameBlockSize(frame, frame.size))
        }
        for (key in 8..15) {
            val expected = 256 shl (key - 8)
            val frame = OggFixtures.flacFrame(key, expected)
            assertEquals(expected, OggFlac.frameBlockSize(frame, frame.size))
        }
        val explicitByte = OggFixtures.flacFrame(6, 200)
        assertEquals(200, OggFlac.frameBlockSize(explicitByte, explicitByte.size))
        val explicitShort = OggFixtures.flacFrame(7, 3_000)
        assertEquals(3_000, OggFlac.frameBlockSize(explicitShort, explicitShort.size))
        val zeroKey = OggFixtures.flacFrame(1, 192).also { it[2] = 0 }
        assertEquals(0, OggFlac.frameBlockSize(zeroKey, zeroKey.size))
        assertEquals(0, OggFlac.frameBlockSize(ByteArray(3), 3))
        val truncatedKey6 = OggFixtures.flacFrame(6, 200).copyOf(5)
        assertEquals(0, OggFlac.frameBlockSize(truncatedKey6, truncatedKey6.size))
        val badUtf8 = OggFixtures.flacFrame(6, 200).also { it[4] = 0x80.toByte() }
        assertEquals(0, OggFlac.frameBlockSize(badUtf8, badUtf8.size))
    }

    @Test
    fun `映射头版本 1_0 与头部包计数被解析`() {
        val header = OggFixtures.oggFlacMappingHeader()
        val mapping = OggFlac.parseMappingHeaderInfo(header, header.size)
        assertEquals(2, mapping.headerPacketCount)
        assertFalse(mapping.streamInfoIsLast)
        assertEquals(48_000, mapping.format.sampleRate)

        val wrongMinor = OggFixtures.oggFlacMappingHeader().also { it[6] = 1 }
        assertThrows(DemuxException.MalformedContainer::class.java) {
            OggFlac.parseMappingHeaderInfo(wrongMinor, wrongMinor.size)
        }
        val extraByte = OggFixtures.oggFlacMappingHeader() + byteArrayOf(0)
        assertThrows(DemuxException.MalformedContainer::class.java) {
            OggFlac.parseMappingHeaderInfo(extraByte, extraByte.size)
        }
        val badBlock = OggFixtures.oggFlacMappingHeader(minBlockSize = 8)
        assertThrows(DemuxException.MalformedContainer::class.java) {
            OggFlac.parseMappingHeaderInfo(badBlock, badBlock.size)
        }
    }

    @Test
    fun `头部元数据包必须是单个合法块并可读取末块标记`() {
        val notLast = OggFixtures.oggFlacMetadataPacket(4, last = false)
        assertFalse(OggFlac.metadataPacketIsLast(notLast, notLast.size))
        val last = OggFixtures.oggFlacMetadataPacket(1, last = true)
        assertTrue(OggFlac.metadataPacketIsLast(last, last.size))

        val tooShort = ByteArray(3)
        assertThrows(DemuxException.MalformedContainer::class.java) {
            OggFlac.metadataPacketIsLast(tooShort, tooShort.size)
        }
        val wrongLength = OggFixtures.oggFlacMetadataPacket(4, ByteArray(8)).also { it[3] = 9 }
        assertThrows(DemuxException.MalformedContainer::class.java) {
            OggFlac.metadataPacketIsLast(wrongLength, wrongLength.size)
        }
        val forbiddenType = OggFixtures.oggFlacMetadataPacket(127)
        assertThrows(DemuxException.MalformedContainer::class.java) {
            OggFlac.metadataPacketIsLast(forbiddenType, forbiddenType.size)
        }
    }

    @Test
    fun `非 STREAMINFO 映射头拒绝`() {
        val header = OggFixtures.oggFlacMappingHeader()
        header[4] = 'X'.code.toByte()
        assertFalse(OggFlac.isMappingHeader(header, header.size))
    }

    @Test
    fun `总样本为零时格式时长为空`() {
        val header = OggFixtures.oggFlacMappingHeader(totalSamples = 0L)
        val format = OggFlac.parseMappingHeader(header, header.size)
        assertEquals(null, format.durationUs)
    }
}