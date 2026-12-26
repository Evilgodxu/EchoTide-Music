package com.yichao.evilgodxu.core.audio.ogg

import com.yichao.evilgodxu.core.audio.OggFixtures
import com.yichao.evilgodxu.core.audio.container.DemuxException
import com.yichao.evilgodxu.core.audio.opus.OpusSpecificConfig
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class OggOpusTest {

    @Test
    fun `TOC 配置覆盖全部帧时长且多帧按包内帧数累计`() {
        val expectedFrameSamples = mapOf(
            0 to 480, 1 to 960, 2 to 1_920, 3 to 2_880,
            4 to 480, 5 to 960, 6 to 1_920, 7 to 2_880,
            8 to 480, 9 to 960, 10 to 1_920, 11 to 2_880,
            12 to 480, 13 to 960, 14 to 480, 15 to 960,
            16 to 120, 17 to 240, 18 to 480, 19 to 960,
            20 to 120, 21 to 240, 22 to 480, 23 to 960,
            24 to 120, 25 to 240, 26 to 480, 27 to 960,
            28 to 120, 29 to 240, 30 to 480, 31 to 960,
        )
        for (config in 0..31) {
            val frameSamples = expectedFrameSamples.getValue(config)
            assertEquals(
                "config=$config 单帧",
                frameSamples.toLong(),
                OggOpus.packetSamples(byteArrayOf(((config shl 3) or 0).toByte()), 1),
            )
            assertEquals(
                "config=$config 两帧",
                frameSamples * 2L,
                OggOpus.packetSamples(byteArrayOf(((config shl 3) or 1).toByte()), 1),
            )
            assertEquals(
                "config=$config 两帧 code2",
                frameSamples * 2L,
                OggOpus.packetSamples(byteArrayOf(((config shl 3) or 2).toByte()), 1),
            )
            assertEquals(
                "config=$config 五帧 code3",
                frameSamples * 5L,
                OggOpus.packetSamples(
                    byteArrayOf(((config shl 3) or 3).toByte(), 5),
                    2,
                ),
            )
        }
        assertEquals(
            0L,
            OggOpus.packetSamples(byteArrayOf(0x03), 1),
        )
    }

    @Test
    fun `OpusHead 映射族 0 解析字段并可重建等价头部`() {
        val bytes = OggFixtures.opusHead(
            channels = 2,
            preSkip = 312,
            inputSampleRate = 44_100,
            outputGain = -1280,
            mappingFamily = 0,
        )
        val format = OggOpus.parseHead(bytes, bytes.size)
        assertEquals(48_000, format.sampleRate)
        assertEquals(2, format.channelCount)
        assertEquals(312, format.preSkipSamples)
        assertEquals(44_100L, format.inputSampleRate)
        assertEquals(-1280, format.outputGainQ8)
        assertEquals(0, format.mappingFamily)
        assertEquals(1, format.streamCount)
        assertEquals(1, format.coupledCount)
        val rebuilt = format.toOpusHead()
        assertArrayEquals(bytes, rebuilt)
        assertNotNull(OpusSpecificConfig.parse(bytes))
    }

    @Test
    fun `多声道映射族解析并保留映射表`() {
        val bytes = OggFixtures.opusHead(
            channels = 6,
            inputSampleRate = 8_000,
            outputGain = 256,
            mappingFamily = 1,
            streamCount = 4,
            coupledCount = 2,
            mapping = listOf(0, 1, 2, 3, 4, 5),
        )
        val format = OggOpus.parseHead(bytes, bytes.size)
        assertEquals(6, format.channelCount)
        assertEquals(8_000L, format.inputSampleRate)
        assertEquals(256, format.outputGainQ8)
        assertEquals(1, format.mappingFamily)
        assertEquals(4, format.streamCount)
        assertEquals(2, format.coupledCount)
        assertEquals(listOf(0, 1, 2, 3, 4, 5), format.channelMapping)
        assertArrayEquals(bytes, format.toOpusHead())
    }

    @Test
    fun `非法 OpusHead 抛出容器损坏异常`() {
        assertThrows(DemuxException.MalformedContainer::class.java) {
            OggOpus.parseHead(ByteArray(18), 18)
        }
        val badVersion = OggFixtures.opusHead().also { it[8] = 0x11 }
        assertThrows(DemuxException.MalformedContainer::class.java) {
            OggOpus.parseHead(badVersion, badVersion.size)
        }
        val zeroChannels = OggFixtures.opusHead().also { it[9] = 0 }
        assertThrows(DemuxException.MalformedContainer::class.java) {
            OggOpus.parseHead(zeroChannels, zeroChannels.size)
        }
        val tooManyForFamilyZero = OggFixtures.opusHead(channels = 3, coupledCount = 2)
        assertThrows(DemuxException.MalformedContainer::class.java) {
            OggOpus.parseHead(tooManyForFamilyZero, tooManyForFamilyZero.size)
        }
        val truncatedMapping = OggFixtures.opusHead(
            channels = 2,
            mappingFamily = 1,
            streamCount = 1,
            coupledCount = 1,
            mapping = listOf(0, 1),
        ).copyOf(21)
        assertThrows(DemuxException.MalformedContainer::class.java) {
            OggOpus.parseHead(truncatedMapping, truncatedMapping.size)
        }
        assertNull(OpusSpecificConfig.parse(ByteArray(4)))
    }
}