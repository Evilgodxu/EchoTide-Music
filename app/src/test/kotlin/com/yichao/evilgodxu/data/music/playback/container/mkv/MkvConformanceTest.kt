package com.yichao.evilgodxu.data.music.playback.container.mkv

import androidx.media3.extractor.mkv.MatroskaExtractor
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
import org.junit.Assert.assertTrue
import org.junit.Test

class MkvConformanceTest {

    @Test
    fun `合成 Opus 流逐包载荷时间戳定位点与 Media3 一致`() {
        val payloads = listOf(
            MkvFixtures.payload(32, 0),
            MkvFixtures.payload(40, 1),
            MkvFixtures.payload(36, 2),
            MkvFixtures.payload(48, 3),
            MkvFixtures.payload(44, 4),
        )
        val cluster0 = MkvFixtures.cluster(
            0,
            MkvFixtures.simpleBlockElement(timecode = 0, samples = listOf(payloads[0])),
            MkvFixtures.simpleBlockElement(timecode = 20, samples = listOf(payloads[1])),
            MkvFixtures.simpleBlockElement(timecode = 40, samples = listOf(payloads[2])),
        )
        val cluster1 = MkvFixtures.cluster(
            60,
            MkvFixtures.simpleBlockElement(timecode = 0, samples = listOf(payloads[3])),
            MkvFixtures.simpleBlockElement(timecode = 20, samples = listOf(payloads[4])),
        )
        val bytes = MkvFixtures.standardFile(
            clusters = listOf(cluster0, cluster1),
            durationTicks = 100.0,
            trackEntries = listOf(
                MkvFixtures.audioTrack(
                    codecId = "A_OPUS",
                    codecPrivate = MkvFixtures.opusCodecPrivate(preSkip = 312),
                    codecDelayNs = 6_500_000,
                    seekPreRollNs = 80_000_000,
                    defaultDurationNs = 20_000_000,
                ),
            ),
            cuePoints = listOf(MkvCuePoint(0, 0), MkvCuePoint(60, 1)),
        )
        val oracle = media3Extract({ MatroskaExtractor(androidx.media3.extractor.text.SubtitleParser.Factory.UNSUPPORTED) }, bytes)
        val demuxer = checkNotNull(MkvContainer.open(MemorySource(bytes)))

        assertEquals(48_000, oracle.sampleRate)
        assertEquals(oracle.sampleRate, demuxer.info.format.sampleRate)
        assertEquals(oracle.channelCount, demuxer.info.format.channelCount)
        assertEquals(oracle.durationUs, demuxer.info.durationUs)
        assertEquals(100_000L, demuxer.info.durationUs)
        assertEquals(312, demuxer.info.encoderDelaySamples)

        val snapshots = readAll(demuxer, capacity = 256)
        assertEquals(
            listOf(0L, 20_000L, 40_000L, 60_000L, 80_000L),
            snapshots.map { it.timeUs },
        )
        assertEquals(oracle.sampleTimes, snapshots.map { it.timeUs })
        assertArrayEquals(oracle.samples, concatSnapshots(snapshots))
        snapshots.forEachIndexed { index, snapshot ->
            assertArrayEquals(payloads[index], snapshot.data)
            assertEquals(20_000L, snapshot.durationUs)
            assertTrue(snapshot.isKeyframe)
        }
        val start = demuxer.info.dataStartOffset
        assertArrayEquals(payloads[0], bytes.copyOfRange(start.toInt(), start.toInt() + payloads[0].size))
        assertEquals(bytes.size - start, demuxer.info.dataLengthBytes)
        assertTrue(demuxer.seekIndex.isSeekable)
        assertFalse(demuxer.seekIndex.isEstimated)
        assertSeekPointsMatch(demuxer, oracle, listOf(0L, 10_000L, 20_000L, 45_000L, 60_000L, 79_999L, 99_999L, 100_000L))
        demuxer.close()
    }

    @Test
    fun `合成 Vorbis BlockGroup 流载荷时间戳与 Media3 一致`() {
        val payloads = listOf(
            MkvFixtures.payload(24, 5),
            MkvFixtures.payload(26, 6),
            MkvFixtures.payload(22, 7),
            MkvFixtures.payload(28, 8),
        )
        val cluster = MkvFixtures.cluster(
            0,
            MkvFixtures.blockGroupElement(
                timecode = 0,
                samples = listOf(payloads[0]),
                durationTicks = 21,
                extra = listOf(MkvFixtures.signedElement(0xFB, -1)),
            ),
            MkvFixtures.blockGroupElement(timecode = 21, samples = listOf(payloads[1]), durationTicks = 21),
            MkvFixtures.blockGroupElement(timecode = 42, samples = listOf(payloads[2]), durationTicks = 21),
            MkvFixtures.blockGroupElement(timecode = 63, samples = listOf(payloads[3]), durationTicks = 21),
        )
        val bytes = MkvFixtures.standardFile(
            clusters = listOf(cluster),
            durationTicks = 84.0,
            trackEntries = listOf(
                MkvFixtures.audioTrack(
                    codecId = "A_VORBIS",
                    codecPrivate = MkvFixtures.vorbisCodecPrivate(),
                    codecDelayNs = 2_666_667,
                    defaultDurationNs = 21_333_333,
                    samplingFrequency = 48_000.0,
                    channels = 2,
                    bitDepth = 32,
                ),
            ),
            cuePoints = listOf(MkvCuePoint(0, 0)),
        )
        val oracle = media3Extract({ MatroskaExtractor(androidx.media3.extractor.text.SubtitleParser.Factory.UNSUPPORTED) }, bytes)
        val demuxer = checkNotNull(MkvContainer.open(MemorySource(bytes)))

        assertEquals(oracle.sampleRate, demuxer.info.format.sampleRate)
        assertEquals(oracle.channelCount, demuxer.info.format.channelCount)
        assertEquals(oracle.durationUs, demuxer.info.durationUs)
        assertEquals(128, demuxer.info.encoderDelaySamples)

        val snapshots = readAll(demuxer, capacity = 256)
        assertEquals(oracle.sampleTimes, snapshots.map { it.timeUs })
        assertEquals(listOf(0L, 21_000L, 42_000L, 63_000L), snapshots.map { it.timeUs })
        assertEquals(listOf(21_000L, 21_000L, 21_000L, 21_000L), snapshots.map { it.durationUs })
        // Media3 为 Android MediaCodec 在每包末尾附加 4 字节 num_page_samples(-1)，
        // 本实现保留 Vorbis 裸包，解码层不依赖该适配后缀。
        assertEquals(payloads.sumOf { it.size } + 4 * payloads.size, oracle.samples.size)
        val vorbisSuffix = byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())
        val oracleExpected = java.io.ByteArrayOutputStream()
        snapshots.forEachIndexed { index, snapshot ->
            assertArrayEquals(payloads[index], snapshot.data)
            assertTrue(snapshot.isKeyframe)
            oracleExpected.write(payloads[index])
            oracleExpected.write(vorbisSuffix)
        }
        assertArrayEquals(oracleExpected.toByteArray(), oracle.samples)
        demuxer.close()
    }

    @Test
    fun `合成 PCM 流按样本数计算时长与 Media3 一致`() {
        val frame0 = MkvFixtures.payload(480 * 4, 11)
        val frame1 = MkvFixtures.payload(480 * 4, 12)
        val frame2 = MkvFixtures.payload(240 * 4, 13)
        val cluster = MkvFixtures.cluster(
            0,
            MkvFixtures.simpleBlockElement(timecode = 0, samples = listOf(frame0)),
            MkvFixtures.simpleBlockElement(timecode = 10, samples = listOf(frame1)),
            MkvFixtures.simpleBlockElement(timecode = 20, samples = listOf(frame2)),
        )
        val bytes = MkvFixtures.standardFile(
            clusters = listOf(cluster),
            durationTicks = 25.0,
            trackEntries = listOf(
                MkvFixtures.audioTrack(
                    codecId = "A_PCM/INT/LIT",
                    bitDepth = 16,
                    samplingFrequency = 48_000.0,
                    channels = 2,
                ),
            ),
            cuePoints = listOf(MkvCuePoint(0, 0)),
        )
        val oracle = media3Extract({ MatroskaExtractor(androidx.media3.extractor.text.SubtitleParser.Factory.UNSUPPORTED) }, bytes)
        val demuxer = checkNotNull(MkvContainer.open(MemorySource(bytes)))

        assertEquals(oracle.sampleRate, demuxer.info.format.sampleRate)
        assertEquals(oracle.channelCount, demuxer.info.format.channelCount)
        assertEquals(oracle.durationUs, demuxer.info.durationUs)
        val snapshots = readAll(demuxer, capacity = 4096)
        assertEquals(oracle.sampleTimes, snapshots.map { it.timeUs })
        assertArrayEquals(oracle.samples, concatSnapshots(snapshots))
        assertEquals(listOf(10_000L, 10_000L, 5_000L), snapshots.map { it.durationUs })
        demuxer.close()
    }

    @Test
    fun `合成 AAC ALAC FLAC MP3 流格式与 Media3 一致`() {
        assertCodecConforms(
            name = "AAC",
            codecId = "A_AAC",
            codecPrivate = MkvFixtures.aacCodecPrivate(),
            trackOverrides = { it },
        )
        assertCodecConforms(
            name = "ALAC",
            codecId = "A_ALAC",
            codecPrivate = MkvFixtures.alacCookie(),
            trackOverrides = { it },
        )
        assertCodecConforms(
            name = "FLAC",
            codecId = "A_FLAC",
            codecPrivate = MkvFixtures.flacCodecPrivate(),
            trackOverrides = { it },
        )
        assertCodecConforms(
            name = "MP3",
            codecId = "A_MPEG/L3",
            codecPrivate = null,
            firstPayload = MkvFixtures.mp3Frame(seed = 21),
            trackOverrides = { it },
        )
    }

    @Test
    fun `嵌套 BlockGroup 与交错视频轨仍与 Media3 逐样本一致`() {
        val payloads = listOf(
            MkvFixtures.payload(30, 31),
            MkvFixtures.payload(34, 32),
            MkvFixtures.payload(28, 33),
        )
        val cluster = MkvFixtures.cluster(
            0,
            MkvFixtures.simpleBlockElement(track = 9, timecode = 0, samples = listOf(MkvFixtures.payload(80, 99))),
            MkvFixtures.blockGroupElement(
                track = 1,
                timecode = 0,
                samples = listOf(payloads[0]),
                durationTicks = 20,
                extra = listOf(MkvFixtures.binaryElement(0x75A1, ByteArray(0))),
                blockFirst = false,
            ),
            MkvFixtures.simpleBlockElement(track = 9, timecode = 1, samples = listOf(MkvFixtures.payload(82, 98))),
            MkvFixtures.simpleBlockElement(timecode = 20, samples = listOf(payloads[1])),
            MkvFixtures.simpleBlockElement(timecode = 40, samples = listOf(payloads[2])),
        )
        val bytes = MkvFixtures.standardFile(
            clusters = listOf(cluster),
            durationTicks = 60.0,
            trackEntries = listOf(
                MkvFixtures.videoTrack(number = 9),
                MkvFixtures.audioTrack(
                    number = 1,
                    codecId = "A_FLAC",
                    codecPrivate = MkvFixtures.flacCodecPrivate(),
                    defaultDurationNs = 20_000_000,
                    bitDepth = 16,
                ),
            ),
            cuePoints = listOf(MkvCuePoint(0, 0)),
        )
        val oracle = media3Extract({ MatroskaExtractor(androidx.media3.extractor.text.SubtitleParser.Factory.UNSUPPORTED) }, bytes)
        val demuxer = checkNotNull(MkvContainer.open(MemorySource(bytes)))
        assertEquals(oracle.sampleTimes, readAll(demuxer, capacity = 256).map { it.timeUs })
        val snapshots = readAll(MkvContainer.open(MemorySource(bytes))!!, capacity = 256)
        assertArrayEquals(oracle.samples, concatSnapshots(snapshots))
        assertEquals(listOf(0L, 20_000L, 40_000L), snapshots.map { it.timeUs })
        snapshots.forEachIndexed { index, snapshot -> assertArrayEquals(payloads[index], snapshot.data) }
        demuxer.close()
    }

    @Test
    fun `Opus BlockGroup 时 Media3 附加尺寸前缀与 DiscardPadding 而本实现交付裸包`() {
        val payload0 = MkvFixtures.payload(28, 61)
        val payload1 = MkvFixtures.payload(32, 62)
        val discardPaddingNs = 5_000_000L
        val cluster = MkvFixtures.cluster(
            0,
            MkvFixtures.simpleBlockElement(timecode = 0, samples = listOf(payload0)),
            MkvFixtures.blockGroupElement(
                timecode = 20,
                samples = listOf(payload1),
                durationTicks = 20,
                extra = listOf(MkvFixtures.signedElement(0x75A2, discardPaddingNs, length = 8)),
            ),
        )
        val bytes = MkvFixtures.standardFile(
            clusters = listOf(cluster),
            durationTicks = 40.0,
            trackEntries = listOf(
                MkvFixtures.audioTrack(
                    codecId = "A_OPUS",
                    codecPrivate = MkvFixtures.opusCodecPrivate(),
                    defaultDurationNs = 20_000_000,
                ),
            ),
            cuePoints = listOf(MkvCuePoint(0, 0)),
        )
        val oracle = media3Extract({ MatroskaExtractor(androidx.media3.extractor.text.SubtitleParser.Factory.UNSUPPORTED) }, bytes)
        val demuxer = checkNotNull(MkvContainer.open(MemorySource(bytes)))
        val snapshots = readAll(demuxer, capacity = 256)

        assertEquals(listOf(0L, 20_000L), snapshots.map { it.timeUs })
        assertEquals(oracle.sampleTimes.toList(), snapshots.map { it.timeUs })
        assertArrayEquals(payload0, snapshots[0].data)
        assertArrayEquals(payload1, snapshots[1].data)

        val supplemental = java.nio.ByteBuffer.allocate(8)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putLong(discardPaddingNs)
            .array()
        val expectedOracle = java.io.ByteArrayOutputStream()
        expectedOracle.write(payload0)
        expectedOracle.write(byteArrayOf(0, 0, 0, payload1.size.toByte()))
        expectedOracle.write(payload1)
        expectedOracle.write(supplemental)
        assertArrayEquals(expectedOracle.toByteArray(), oracle.samples)
        demuxer.close()
    }

    private fun assertCodecConforms(
        name: String,
        codecId: String,
        codecPrivate: ByteArray?,
        firstPayload: ByteArray = MkvFixtures.payload(32, 41),
        secondPayload: ByteArray = MkvFixtures.payload(36, 42),
        trackOverrides: (ByteArray) -> ByteArray,
    ) {
        val cluster0 = MkvFixtures.cluster(
            0,
            MkvFixtures.simpleBlockElement(timecode = 0, samples = listOf(firstPayload)),
        )
        val cluster1 = MkvFixtures.cluster(
            20,
            MkvFixtures.simpleBlockElement(timecode = 0, samples = listOf(secondPayload)),
        )
        val track = MkvFixtures.audioTrack(
            codecId = codecId,
            codecPrivate = codecPrivate,
            defaultDurationNs = 20_000_000,
            samplingFrequency = 48_000.0,
            channels = 2,
            bitDepth = if (codecId == "A_ALAC") 16 else null,
        )
        val bytes = MkvFixtures.standardFile(
            clusters = listOf(cluster0, cluster1),
            durationTicks = 40.0,
            trackEntries = listOf(trackOverrides(track)),
            cuePoints = listOf(MkvCuePoint(0, 0), MkvCuePoint(20, 1)),
        )
        val oracle = media3Extract({ MatroskaExtractor(androidx.media3.extractor.text.SubtitleParser.Factory.UNSUPPORTED) }, bytes)
        val demuxer = checkNotNull(MkvContainer.open(MemorySource(bytes)))
        assertEquals(name, oracle.sampleRate, demuxer.info.format.sampleRate)
        assertEquals(name, oracle.channelCount, demuxer.info.format.channelCount)
        assertEquals(name, oracle.durationUs, demuxer.info.durationUs)
        val snapshots = readAll(demuxer, capacity = 512)
        assertEquals(name, oracle.sampleTimes, snapshots.map { it.timeUs })
        assertArrayEquals(name, oracle.samples, concatSnapshots(snapshots))
        assertArrayEquals(name, firstPayload, snapshots[0].data)
        assertArrayEquals(name, secondPayload, snapshots[1].data)
        assertSeekPointsMatch(demuxer, oracle, listOf(0L, 19_999L, 20_000L, 40_000L))
        demuxer.close()
    }

    private fun assertSeekPointsMatch(
        demuxer: AudioDemuxer,
        oracle: com.yichao.evilgodxu.data.music.playback.container.Media3OracleStream,
        probes: List<Long>,
    ) {
        for (probe in probes) {
            val oraclePoint = oracle.seekPoints(probe).first()
            val ours = demuxer.seekIndex.resolve(probe)
            assertEquals("t=$probe 定位时间", oraclePoint.timeUs, ours.timeUs)
            assertEquals("t=$probe 定位偏移", oraclePoint.byteOffset, ours.byteOffset)
            assertEquals("t=$probe exact", ours.timeUs == probe.coerceAtMost(oracle.durationUs), ours.exact)
        }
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