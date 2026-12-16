package com.yichao.evilgodxu.data.music.playback.container.amr

import androidx.media3.extractor.amr.AmrExtractor
import com.yichao.evilgodxu.data.music.playback.container.AmrStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.MemorySource
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.media3Extract
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AmrConformanceTest {

    @Test
    fun `恒定帧长 AMR-NB 与 AMR-WB 流载荷时长定位和 Media3 一致`() {
        for (layout in CONSTANT_LAYOUTS) {
            assertConstantBitrateConforms(layout)
        }
    }

    @Test
    fun `变帧长与临界 20 帧判定和 Media3 一致`() {
        assertVariableConforms(
            name = "NB 混合模式",
            bytes = AmrFixtures.file(wideBand = false, frameTypes = listOf(0, 7, 8, 15, 5, 2, 9)),
        )
        assertVariableConforms(
            name = "WB 混合模式",
            bytes = AmrFixtures.file(wideBand = true, frameTypes = listOf(0, 9, 15, 14, 8, 5)),
        )
        assertConstantBitrateConforms(
            ConstantLayout(
                name = "NB 前 20 帧同长后变长",
                bytes = AmrFixtures.file(
                    wideBand = false,
                    frameTypes = List(20) { 7 } + listOf(5, 7),
                ),
                sampleRate = 8_000,
            ),
        )
    }

    private fun assertConstantBitrateConforms(layout: ConstantLayout) {
        val oracle = media3Extract(
            { AmrExtractor(AmrExtractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING) },
            layout.bytes,
        )
        val demuxer = checkNotNull(AmrContainer.open(MemorySource(layout.bytes)))
        val format = demuxer.info.format as AmrStreamFormat

        assertEquals(layout.name, oracle.sampleRate, format.sampleRate)
        assertEquals(layout.name, 1, format.channelCount)
        assertEquals(layout.name, layout.sampleRate, format.sampleRate)
        assertEquals(layout.name, oracle.durationUs, demuxer.info.durationUs)
        assertTrue(layout.name, demuxer.seekIndex.isSeekable)
        assertTrue(layout.name, demuxer.seekIndex.isEstimated)

        val (collected, times) = readAll(demuxer)
        assertEquals(layout.name, oracle.sampleTimes.size, times.size)
        assertEquals(layout.name, oracle.sampleTimes, times)
        assertArrayEquals(layout.name, oracle.samples, collected)

        val durationUs = demuxer.info.durationUs!!
        val probes = listOf(
            0L,
            10_000L,
            durationUs / 4,
            durationUs / 2,
            durationUs - 1L,
            durationUs,
            durationUs + 5_000L,
        )
        for (timeUs in probes) {
            val media3Point = oracle.seekPoints(timeUs).first()
            val ours = demuxer.seekIndex.resolve(timeUs)
            assertEquals("${layout.name} 定位偏移 t=$timeUs", media3Point.byteOffset, ours.byteOffset)
            assertEquals("${layout.name} 定位时间 t=$timeUs", media3Point.timeUs, ours.timeUs)
        }
        demuxer.close()
    }

    private fun assertVariableConforms(name: String, bytes: ByteArray) {
        val oracle = media3Extract({ AmrExtractor() }, bytes)
        val demuxer = checkNotNull(AmrContainer.open(MemorySource(bytes)))
        val format = demuxer.info.format as AmrStreamFormat

        assertEquals(name, oracle.sampleRate, format.sampleRate)
        assertEquals(name, 1, format.channelCount)
        assertNull(name, demuxer.info.durationUs)
        assertFalse(name, demuxer.seekIndex.isSeekable)

        val (collected, times) = readAll(demuxer)
        assertEquals(name, oracle.sampleTimes, times)
        assertArrayEquals(name, oracle.samples, collected)
        demuxer.close()
    }

    private fun readAll(demuxer: AudioDemuxer): Pair<ByteArray, List<Long>> {
        val packet = PacketBuffer(ByteBuffer.allocateDirect(4_096))
        val collected = ByteArrayOutputStream()
        val times = mutableListOf<Long>()
        while (demuxer.read(packet) == DemuxRead.Packet) {
            times += packet.timeUs
            val chunk = ByteArray(packet.payload.remaining())
            packet.payload.get(chunk)
            collected.write(chunk)
        }
        return collected.toByteArray() to times
    }

    private data class ConstantLayout(
        val name: String,
        val bytes: ByteArray,
        val sampleRate: Int,
    )

    private companion object {
        val CONSTANT_LAYOUTS = listOf(
            ConstantLayout(
                name = "NB 32 字节定长 30 帧",
                bytes = AmrFixtures.uniformFile(wideBand = false, frameType = 7, count = 30),
                sampleRate = 8_000,
            ),
            ConstantLayout(
                name = "WB 61 字节定长 25 帧",
                bytes = AmrFixtures.uniformFile(wideBand = true, frameType = 8, count = 25),
                sampleRate = 16_000,
            ),
            ConstantLayout(
                name = "NB 1 字节静默 40 帧",
                bytes = AmrFixtures.uniformFile(wideBand = false, frameType = 15, count = 40),
                sampleRate = 8_000,
            ),
            ConstantLayout(
                name = "NB 6 字节 SID 定长 8 帧",
                bytes = AmrFixtures.uniformFile(wideBand = false, frameType = 8, count = 8),
                sampleRate = 8_000,
            ),
        )
    }
}