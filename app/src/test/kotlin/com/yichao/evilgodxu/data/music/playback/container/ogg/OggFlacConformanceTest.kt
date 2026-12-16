package com.yichao.evilgodxu.data.music.playback.container.ogg

import androidx.media3.extractor.ogg.OggExtractor
import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.FlacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.MemorySource
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.media3Extract
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OggFlacConformanceTest {

    @Test
    fun `合成 Ogg FLAC 逐帧载荷时间戳时长与 Media3 一致`() {
        for (totalSamples in listOf(TOTAL_SAMPLES, 0L)) {
            assertConforms(totalSamples)
        }
    }

    private fun assertConforms(totalSamplesInHeader: Long) {
        val serial = 0xABCDL
        val specs = FRAME_SPECS
        val frames = specs.mapIndexed { index, (key, blockSize) ->
            OggFixtures.flacFrame(
                blockSizeKey = key,
                blockSize = blockSize,
                payloadSize = 32,
                seed = index,
            )
        }
        val cumulative = specs.runningFold(0L) { acc, (_, block) -> acc + block }.drop(1)
        val pages = mutableListOf<ByteArray>()
        pages += OggFixtures.page(
            serial,
            0,
            OggPageHeader.TYPE_BOS,
            0,
            listOf(
                OggFixtures.oggFlacMappingHeader(
                    sampleRate = 48_000,
                    channels = 2,
                    bitsPerSample = 16,
                    minBlockSize = 192,
                    maxBlockSize = 4_608,
                    totalSamples = totalSamplesInHeader,
                ),
            ),
        )
        pages += OggFixtures.page(
            serial,
            1,
            0,
            0,
            listOf(
                OggFixtures.oggFlacMetadataPacket(4),
                OggFixtures.oggFlacMetadataPacket(1, ByteArray(12)),
            ),
        )
        pages += OggFixtures.page(serial, 2, 0, cumulative[3], frames.subList(0, 4))
        pages += OggFixtures.page(serial, 3, 0, cumulative[7], frames.subList(4, 8))
        pages += OggFixtures.page(
            serial,
            4,
            OggPageHeader.TYPE_EOS,
            cumulative[11],
            frames.subList(8, 12),
        )
        val file = OggFixtures.concat(*pages.toTypedArray())
        val oracle = media3Extract({ OggExtractor() }, file)
        val demuxer = checkNotNull(OggContainer.open(MemorySource(file)))
        val format = demuxer.info.format as FlacStreamFormat

        assertEquals(oracle.sampleRate, format.sampleRate)
        assertEquals(oracle.channelCount, format.channelCount)
        assertEquals(oracle.durationUs, demuxer.info.durationUs)
        assertEquals(totalSamplesInHeader, format.totalSamples)
        assertEquals(16, format.bitsPerSample)
        assertEquals(192, format.minBlockSize)
        assertEquals(4_608, format.maxBlockSize)

        val snapshots = readAll(demuxer, capacity = 256)
        val collected = ByteArrayOutputStream()
        snapshots.forEach { collected.write(it.data) }
        assertEquals(oracle.sampleTimes, snapshots.map { it.timeUs })
        assertArrayEquals(oracle.samples, collected.toByteArray())
        assertEquals(frames.size, snapshots.size)
        frames.forEachIndexed { index, frame ->
            assertArrayEquals(frame, snapshots[index].data)
            val startSample = if (index == 0) 0L else cumulative[index - 1]
            assertEquals(startSample * 1_000_000L / 48_000L, snapshots[index].timeUs)
        }
        assertTrue(snapshots.all { it.isKeyframe })

        for (index in listOf(1, 5, 9)) {
            val expected = snapshots[index]
            val probe = expected.timeUs + expected.durationUs / 2
            val target = demuxer.seek(probe)
            assertTrue(target.timeUs <= probe)
            val first = readOne(demuxer)
            assertEquals(expected.timeUs, first.timeUs)
            assertArrayEquals(expected.data, first.data)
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
        val packet = PacketBuffer(ByteBuffer.allocateDirect(256))
        assertEquals(DemuxRead.Packet, demuxer.read(packet))
        val data = ByteArray(packet.payload.remaining())
        packet.payload.get(data)
        return Snapshot(data, packet.timeUs, packet.durationUs, packet.isKeyframe)
    }

    private companion object {
        const val TOTAL_SAMPLES = 19_968L
        val FRAME_SPECS = listOf(
            1 to 192,
            2 to 576,
            3 to 1_152,
            4 to 2_304,
            5 to 4_608,
            6 to 200,
            7 to 3_000,
            8 to 256,
            9 to 512,
            10 to 1_024,
            11 to 2_048,
            12 to 4_096,
        )
    }
}
