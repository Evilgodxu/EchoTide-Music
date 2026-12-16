package com.yichao.evilgodxu.data.music.playback.container.mp4

import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import com.yichao.evilgodxu.data.music.playback.container.AacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AlacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.MemorySource
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.media3Extract
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Mp4ConformanceTest {

    @Test
    fun `合成 AAC 多种样本表布局与 Media3 逐样本一致`() {
        assertAacLayout(
            name = "stco 多块",
            bytes = buildAacLayout(
                sampleSizes = listOf(8, 12, 6, 10, 14, 9),
                chunks = listOf(2, 3, 1),
                stts = listOf(2 to 1_024, 4 to 960),
                tkhdDuration = 122L,
            ),
            expectedTimes = listOf(0L, 21_333L, 42_666L, 62_666L, 82_666L, 102_666L),
        )
        assertAacLayout(
            name = "co64 moov 前置定长样本",
            bytes = buildAacLayout(
                sampleSizes = listOf(10, 10, 10, 10, 10, 10),
                chunks = listOf(3, 3),
                stts = listOf(6 to 1_024),
                moovFirst = true,
                co64 = true,
                fixedSampleSize = 10,
                tkhdDuration = 128L,
            ),
            expectedTimes = listOf(0L, 21_333L, 42_666L, 64_000L, 85_333L, 106_666L),
        )
        assertAacLayout(
            name = "stz2 8 位",
            bytes = buildAacLayout(
                sampleSizes = listOf(5, 7, 3, 9),
                chunks = listOf(2, 2),
                stts = listOf(4 to 960),
                stz2FieldSize = 8,
                tkhdDuration = 80L,
            ),
            expectedTimes = listOf(0L, 20_000L, 40_000L, 60_000L),
        )
        assertAacLayout(
            name = "ctts 合成偏移",
            bytes = buildAacLayout(
                sampleSizes = listOf(6, 8, 7),
                chunks = listOf(3),
                stts = listOf(3 to 1_024),
                ctts = listOf(1 to 0, 2 to 48),
                tkhdDuration = 64L,
            ),
            expectedTimes = listOf(0L, 22_333L, 43_666L),
        )
    }

    @Test
    fun `合成 ALAC 流与 Media3 逐样本一致`() {
        val samples = sampleBytes(listOf(20, 24, 18))
        val entry = Mp4Fixtures.alacEntry(
            frameLength = 4_096,
            bitDepth = 24,
            channelCount = 2,
            sampleRate = 48_000,
        )
        val options = Mp4Fixtures.BuildOptions(
            timescale = 48_000,
            movieTimescale = 1_000,
            stts = listOf(3 to 4_096),
            chunkSamples = listOf(2, 1),
            tkhdDuration = 256L,
        )
        val bytes = Mp4Fixtures.build(samples, entry, options)
        val oracle = media3Extract({ Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED) }, bytes)
        val demuxer = checkNotNull(Mp4Container.open(MemorySource(bytes)))

        assertFormatAlac(demuxer, oracle.sampleRate, oracle.channelCount)
        assertEquals(oracle.durationUs, demuxer.info.durationUs)
        val snapshots = readAll(demuxer, capacity = 256)
        assertEquals(oracle.sampleTimes, snapshots.map { it.timeUs })
        assertArrayEquals(oracle.samples, concatSnapshots(snapshots))
        assertEquals(samples.size, snapshots.size)
        snapshots.forEachIndexed { index, snapshot ->
            assertArrayEquals(samples[index], snapshot.data)
            assertTrue(snapshot.isKeyframe)
        }
        assertSeekOffsets(demuxer, oracle, listOf(0L, 85_333L, 170_666L, 255_000L))
        demuxer.close()
    }

    @Test
    fun `真实 sample_m4a 与 Media3 逐样本一致并应用 gapless 编辑`() {
        val bytes = File("src/test/resources/audio/sample.m4a").readBytes()
        val oracle = media3Extract({ Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED) }, bytes)
        val demuxer = checkNotNull(Mp4Container.open(MemorySource(bytes)))
        val format = demuxer.info.format as AacStreamFormat

        assertEquals(oracle.sampleRate, format.sampleRate)
        assertEquals(oracle.channelCount, format.channelCount)
        assertEquals(2, format.audioObjectType)
        assertEquals(4, format.samplingFrequencyIndex)
        assertEquals(1, format.channelConfiguration)
        assertArrayEquals(byteArrayOf(0x12, 0x08, 0x56, 0xE5.toByte(), 0), format.audioSpecificConfig)
        assertEquals(oracle.durationUs, demuxer.info.durationUs)
        assertEquals(1024, demuxer.info.encoderDelaySamples)
        assertEquals(34, demuxer.info.encoderPaddingSamples)

        val snapshots = readAll(demuxer, capacity = 256)
        assertEquals(oracle.sampleTimes, snapshots.map { it.timeUs })
        assertArrayEquals(oracle.samples, concatSnapshots(snapshots))
        assertEquals(9, snapshots.size)
        assertEquals(44L, demuxer.info.dataStartOffset)
        assertEquals(53L, demuxer.info.dataLengthBytes)

        val probes = listOf(0L, 23_219L, 50_000L, 100_000L, 162_539L, 186_000L)
        for (probe in probes) {
            val oraclePoint = oracle.seekPoints(probe).first()
            val ours = demuxer.seekIndex.resolve(probe)
            assertEquals("t=$probe 定位偏移", oraclePoint.byteOffset, ours.byteOffset)
            assertTrue("t=$probe 落点不超过目标", ours.timeUs <= probe)
            assertEquals("t=$probe exact", ours.timeUs == probe, ours.exact)
        }
        assertTrue(demuxer.seekIndex.resolve(0L).exact)
        demuxer.close()
    }

    private fun assertAacLayout(
        name: String,
        bytes: ByteArray,
        expectedTimes: List<Long>,
    ) {
        val oracle = media3Extract({ Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED) }, bytes)
        val demuxer = checkNotNull(Mp4Container.open(MemorySource(bytes)))
        val format = demuxer.info.format as AacStreamFormat

        assertEquals(name, oracle.sampleRate, format.sampleRate)
        assertEquals(name, oracle.channelCount, format.channelCount)
        assertEquals(name, oracle.durationUs, demuxer.info.durationUs)
        assertEquals(name, 0, demuxer.info.encoderDelaySamples)
        assertEquals(name, 0, demuxer.info.encoderPaddingSamples)
        assertEquals(name, 2, format.audioObjectType)
        assertArrayEquals(name, byteArrayOf(0x11, 0x90.toByte()), format.audioSpecificConfig)

        val snapshots = readAll(demuxer, capacity = 256)
        assertEquals(name, expectedTimes, snapshots.map { it.timeUs })
        assertEquals(name, oracle.sampleTimes, snapshots.map { it.timeUs })
        assertArrayEquals(name, oracle.samples, concatSnapshots(snapshots))
        assertFalse(name, snapshots.isEmpty())

        val durationUs = checkNotNull(demuxer.info.durationUs)
        assertSeekOffsets(
            demuxer,
            oracle,
            listOf(0L, durationUs / 3, durationUs / 2, durationUs * 2 / 3, durationUs),
        )
        demuxer.close()
    }

    private fun assertSeekOffsets(
        demuxer: AudioDemuxer,
        oracle: com.yichao.evilgodxu.data.music.playback.container.Media3OracleStream,
        probes: List<Long>,
    ) {
        for (probe in probes) {
            val oraclePoint = oracle.seekPoints(probe).first()
            val ours = demuxer.seekIndex.resolve(probe)
            assertEquals("t=$probe 定位偏移", oraclePoint.byteOffset, ours.byteOffset)
            assertTrue("t=$probe 落点不超过目标", ours.timeUs <= probe)
        }
    }

    private fun buildAacLayout(
        sampleSizes: List<Int>,
        chunks: List<Int>,
        stts: List<Pair<Int, Int>>,
        tkhdDuration: Long,
        moovFirst: Boolean = false,
        co64: Boolean = false,
        fixedSampleSize: Int? = null,
        stz2FieldSize: Int? = null,
        ctts: List<Pair<Int, Int>>? = null,
    ): ByteArray {
        val samples = sampleBytes(sampleSizes)
        val entry = Mp4Fixtures.mp4aEntry(
            audioSpecificConfig = byteArrayOf(0x11, 0x90.toByte()),
            channelCount = 2,
            sampleRate = 48_000,
        )
        val options = Mp4Fixtures.BuildOptions(
            timescale = 48_000,
            movieTimescale = 1_000,
            stts = stts,
            ctts = ctts,
            chunkSamples = chunks,
            moovFirst = moovFirst,
            co64 = co64,
            fixedSampleSize = fixedSampleSize,
            stz2FieldSize = stz2FieldSize,
            tkhdDuration = tkhdDuration,
        )
        return Mp4Fixtures.build(samples, entry, options)
    }

    private fun sampleBytes(sizes: List<Int>): List<ByteArray> = sizes.mapIndexed { index, size ->
        ByteArray(size) { position -> ((index * 37 + position * 13 + 5) % 251).toByte() }
    }

    private fun assertFormatAlac(demuxer: AudioDemuxer, sampleRate: Int, channelCount: Int) {
        val format = demuxer.info.format as AlacStreamFormat
        assertEquals(sampleRate, format.sampleRate)
        assertEquals(channelCount, format.channelCount)
        assertEquals(4_096, format.frameLength)
        assertEquals(24, format.bitDepth)
        assertEquals(40, format.pb)
        assertEquals(10, format.mb)
        assertEquals(14, format.kb)
        assertEquals(24_580, format.maxFrameBytes)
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

    private fun concatSnapshots(snapshots: List<Snapshot>): ByteArray {
        val out = ByteArrayOutputStream()
        snapshots.forEach { out.write(it.data) }
        return out.toByteArray()
    }
}
