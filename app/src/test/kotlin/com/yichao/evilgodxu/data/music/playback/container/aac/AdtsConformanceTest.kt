package com.yichao.evilgodxu.data.music.playback.container.aac

import androidx.media3.extractor.ts.AdtsExtractor
import com.yichao.evilgodxu.data.music.playback.container.AacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.MemorySource
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.media3Extract
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdtsConformanceTest {

    @Test
    fun `合成 ADTS 流载荷时长与定位点和 Media3 一致`() {
        for (layout in LAYOUTS) {
            assertConforms(layout)
        }
    }

    private fun assertConforms(layout: Layout) {
        val prefix = if (layout.id3Prefix) AdtsFixtures.id3v2(payloadSize = 32) else ByteArray(0)
        val bytes = AdtsFixtures.concat(
            prefix,
            AdtsFixtures.frames(
                count = layout.frameCount,
                payloadSize = layout.payloadSize,
                samplingFrequencyIndex = layout.samplingFrequencyIndex,
                channelConfiguration = layout.channelConfiguration,
                hasCrc = layout.hasCrc,
            ),
        )
        val oracle = media3Extract(
            { AdtsExtractor(AdtsExtractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING) },
            bytes,
        )
        val demuxer = checkNotNull(AdtsContainer.open(MemorySource(bytes)))
        val format = demuxer.info.format as AacStreamFormat

        assertEquals(layout.name, oracle.sampleRate, format.sampleRate)
        assertEquals(layout.name, oracle.channelCount, format.channelCount)
        assertEquals(layout.name, oracle.durationUs, demuxer.info.durationUs)

        val packet = PacketBuffer(ByteBuffer.allocateDirect(4_096))
        val collected = ByteArrayOutputStream()
        val times = mutableListOf<Long>()
        while (demuxer.read(packet) == DemuxRead.Packet) {
            times += packet.timeUs
            val chunk = ByteArray(packet.payload.remaining())
            packet.payload.get(chunk)
            collected.write(chunk)
        }
        assertEquals(layout.name, oracle.sampleTimes.size, times.size)
        assertArrayEquals(layout.name, oracle.samples, collected.toByteArray())
        if (layout.exactTimestamps) {
            assertEquals(layout.name, oracle.sampleTimes, times)
        } else {
            val expected = times.indices.map { index ->
                index * 1024L * 1_000_000L / layout.sampleRate
            }
            assertEquals(layout.name, expected, times)
            oracle.sampleTimes.forEachIndexed { index, media3TimeUs ->
                assertTrue(
                    "${layout.name} 第 $index 帧时间戳漂移超出累计换算误差",
                    abs(media3TimeUs - times[index]) <= index + 1L,
                )
            }
        }

        val durationUs = demuxer.info.durationUs!!
        val probes = listOf(0L, durationUs / 4, durationUs / 2, durationUs * 3 / 4, durationUs, durationUs + 5_000L)
        for (timeUs in probes) {
            val media3Point = oracle.seekPoints(timeUs).first()
            val ours = demuxer.seekIndex.resolve(timeUs)
            assertEquals("${layout.name} 定位偏移 t=$timeUs", media3Point.byteOffset, ours.byteOffset)
            assertEquals("${layout.name} 定位时间 t=$timeUs", media3Point.timeUs, ours.timeUs)
        }
        demuxer.close()
    }

    private data class Layout(
        val name: String,
        val frameCount: Int,
        val payloadSize: Int,
        val samplingFrequencyIndex: Int,
        val channelConfiguration: Int,
        val sampleRate: Int,
        val hasCrc: Boolean = false,
        val id3Prefix: Boolean = false,
        val exactTimestamps: Boolean = false,
    )

    private companion object {
        val LAYOUTS = listOf(
            Layout(
                name = "44.1k 立体声 LC",
                frameCount = 12,
                payloadSize = 200,
                samplingFrequencyIndex = 4,
                channelConfiguration = 2,
                sampleRate = 44_100,
            ),
            Layout(
                name = "32k 单声道 LC",
                frameCount = 12,
                payloadSize = 150,
                samplingFrequencyIndex = 5,
                channelConfiguration = 1,
                sampleRate = 32_000,
                exactTimestamps = true,
            ),
            Layout(
                name = "48k 立体声 CRC",
                frameCount = 10,
                payloadSize = 180,
                samplingFrequencyIndex = 3,
                channelConfiguration = 2,
                sampleRate = 48_000,
                hasCrc = true,
            ),
            Layout(
                name = "32k 单声道带前缀 ID3v2",
                frameCount = 8,
                payloadSize = 150,
                samplingFrequencyIndex = 5,
                channelConfiguration = 1,
                sampleRate = 32_000,
                id3Prefix = true,
                exactTimestamps = true,
            ),
        )
    }
}
