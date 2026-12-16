package com.yichao.evilgodxu.data.music.playback.container.ogg

import androidx.media3.extractor.ogg.OggExtractor
import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.MemorySource
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.VorbisStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.media3Extract
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OggVorbisConformanceTest {

    @Test
    fun `真实 Vorbis 夹具逐包载荷时间戳时长与格式和 Media3 一致`() {
        val name = "sample.ogg"
        val bytes = File("src/test/resources/audio/$name").readBytes()
        val oracle = media3Extract({ OggExtractor() }, bytes)
        val demuxer = checkNotNull(OggContainer.open(MemorySource(bytes)))
        val format = demuxer.info.format as VorbisStreamFormat

        assertEquals(name, oracle.sampleRate, format.sampleRate)
        assertEquals(name, oracle.channelCount, format.channelCount)
        assertEquals(name, oracle.durationUs, demuxer.info.durationUs)
        assertEquals(name, 256, format.blockSize0)
        assertEquals(name, 2_048, format.blockSize1)
        assertEquals(name, 30, format.identificationHeader.size)
        assertEquals(name, 3_460, format.setupHeader.size)
        assertEquals(name, 0, demuxer.info.encoderDelaySamples)
        assertEquals(name, 0, demuxer.info.encoderPaddingSamples)

        val snapshots = readAll(demuxer, capacity = 8 * 1024)
        val collected = ByteArrayOutputStream()
        snapshots.forEach { collected.write(it.data) }
        assertEquals(name, oracle.sampleTimes, snapshots.map { it.timeUs })
        assertArrayEquals(name, oracle.samples, collected.toByteArray())
        assertTrue(name, snapshots.all { it.isKeyframe })

        for (index in snapshots.indices) {
            val expected = snapshots[index]
            if (expected.durationUs <= 0L) continue
            val probe = expected.timeUs + expected.durationUs / 2
            if (probe >= demuxer.info.durationUs!!) continue
            val target = demuxer.seek(probe)
            assertTrue(name, target.timeUs <= probe)
            val first = readOne(demuxer)
            assertEquals(name, expected.timeUs, first.timeUs)
            assertArrayEquals(name, expected.data, first.data)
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
        val packet = PacketBuffer(ByteBuffer.allocateDirect(8 * 1024))
        assertEquals(DemuxRead.Packet, demuxer.read(packet))
        val data = ByteArray(packet.payload.remaining())
        packet.payload.get(data)
        return Snapshot(data, packet.timeUs, packet.durationUs, packet.isKeyframe)
    }
}
