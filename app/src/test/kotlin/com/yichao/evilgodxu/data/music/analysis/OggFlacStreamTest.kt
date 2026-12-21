package com.yichao.evilgodxu.data.music.analysis

import com.yichao.evilgodxu.data.music.playback.container.ogg.OggFixtures
import com.yichao.evilgodxu.data.music.playback.container.ogg.OggPageHeader
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 分析入口的 Ogg FLAC 包流：跳过映射头后的全部元数据包，从首个音频帧开始交付 */
class OggFlacStreamTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `跳过映射头与元数据包后只交付音频帧`() {
        val serial = 0x5687L
        val frame = OggFixtures.flacFrame(1, 192, payloadSize = 24, seed = 3)
        val file = temporaryFolder.newFile("sample.oga")
        file.writeBytes(
            OggFixtures.concat(
                OggFixtures.page(
                    serial,
                    0,
                    OggPageHeader.TYPE_BOS,
                    0,
                    listOf(OggFixtures.oggFlacMappingHeader(totalSamples = 192)),
                ),
                OggFixtures.page(
                    serial,
                    1,
                    0,
                    0,
                    listOf(
                        OggFixtures.oggFlacMetadataPacket(4, last = false),
                        OggFixtures.oggFlacMetadataPacket(1, ByteArray(12), last = true),
                    ),
                ),
                OggFixtures.page(serial, 2, OggPageHeader.TYPE_EOS, 192, listOf(frame)),
            ),
        )

        OggFlacStream(file.path).use { stream ->
            val config = requireNotNull(stream.config)
            assertEquals(48_000, config.sampleRate)
            assertEquals(2, config.channelCount)
            assertEquals(16, config.bitsPerSample)
            assertArrayEquals(frame, stream.readBytes())
        }
    }
}
