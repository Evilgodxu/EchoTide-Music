package com.yichao.evilgodxu.data.music.playback.container.ogg

import androidx.media3.extractor.ogg.OggExtractor
import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.MemorySource
import com.yichao.evilgodxu.data.music.playback.container.OpusStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.media3Extract
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OggOpusConformanceTest {

    @Test
    fun `真实 Opus 夹具逐包载荷时间戳时长与格式和 Media3 一致`() {
        for (name in FIXTURES) {
            assertConforms(name)
        }
    }

    private fun assertConforms(name: String) {
        val bytes = File("src/test/resources/audio/$name").readBytes()
        val oracle = media3Extract({ OggExtractor() }, bytes)
        val demuxer = checkNotNull(OggContainer.open(MemorySource(bytes)))
        val format = demuxer.info.format as OpusStreamFormat

        assertEquals(name, oracle.sampleRate, format.sampleRate)
        assertEquals(name, oracle.channelCount, format.channelCount)
        assertEquals(name, oracle.durationUs, demuxer.info.durationUs)
        assertTrue(name, format.preSkipSamples in 1..65_535)
        assertEquals(name, format.preSkipSamples, demuxer.info.encoderDelaySamples)

        val snapshots = readAll(demuxer, capacity = 1_024)
        val collected = ByteArrayOutputStream()
        snapshots.forEach { collected.write(it.data) }
        assertEquals(name, oracle.sampleTimes, snapshots.map { it.timeUs })
        assertArrayEquals(name, oracle.samples, collected.toByteArray())
        assertTrue(name, snapshots.all { it.isKeyframe })

        for (index in listOf(snapshots.size / 4, snapshots.size / 2, snapshots.size * 3 / 4)) {
            val expected = snapshots[index]
            val probe = expected.timeUs + expected.durationUs / 2
            val target = demuxer.seek(probe)
            assertTrue("$name t=$probe 落点不超过目标", target.timeUs <= probe)
            val first = readOne(demuxer)
            assertEquals("$name t=$probe 首包起点", expected.timeUs, first.timeUs)
            assertArrayEquals("$name t=$probe 首包载荷", expected.data, first.data)
        }
        demuxer.close()
    }

    private data class Snapshot(
        val data: ByteArray,
        val timeUs: Long,
        val durationUs: Long,
        val isKeyframe: Boolean,
    )

    private fun readAll(demuxer: AudioDemuxer, capacity: Int): List<Snapshot> {
        val packet = PacketBuffer(ByteBuffer.allocateDirect(capacity))
        val out = mutableListOf<Snapshot>()
        while (demuxer.read(packet) == DemuxRead.Packet) {
            val data = ByteArray(packet.payload.remaining())
            packet.payload.get(data)
            out += Snapshot(data, packet.timeUs, packet.durationUs, packet.isKeyframe)
        }
        return out
    }

    private fun readOne(demuxer: AudioDemuxer): Snapshot {
        val packet = PacketBuffer(ByteBuffer.allocateDirect(1_024))
        assertEquals(DemuxRead.Packet, demuxer.read(packet))
        val data = ByteArray(packet.payload.remaining())
        packet.payload.get(data)
        return Snapshot(data, packet.timeUs, packet.durationUs, packet.isKeyframe)
    }

    private companion object {
        val FIXTURES = listOf(
            "sample.opus",
            "opus-celt-stereo-128k.opus",
            "opus-silk-mono-12k.opus",
            "opus-silk-stereo-32k.opus",
        )
    }
}
