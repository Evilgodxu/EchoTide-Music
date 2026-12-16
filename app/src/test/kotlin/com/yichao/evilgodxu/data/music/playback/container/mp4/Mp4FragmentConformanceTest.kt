package com.yichao.evilgodxu.data.music.playback.container.mp4

import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import com.yichao.evilgodxu.data.music.playback.container.AacStreamFormat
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

class Mp4FragmentConformanceTest {

    @Test
    fun `无 sidx 的分片流样本与 Media3 一致且不可定位回起点`() {
        val fragments = listOf(
            fragment(
                tfdt = 48_000L,
                truns = listOf(
                    Mp4FragmentFixtures.TrunSpec(
                        samples = listOf(
                            sample(101, duration = 1_024),
                            sample(102, duration = 1_024),
                        ),
                        sampleDurationPresent = false,
                    ),
                ),
            ),
            fragment(
                tfdt = null,
                truns = listOf(
                    Mp4FragmentFixtures.TrunSpec(
                        samples = listOf(sample(103, duration = 1_024)),
                        sampleDurationPresent = false,
                    ),
                ),
            ),
        )
        val options = Mp4FragmentFixtures.BuildOptions(
            timescale = 48_000,
            movieTimescale = 1_000,
            trexDefaultDuration = 1_024,
            tkhdDuration = 85L,
            mdhdDuration = 4_096,
        )
        val bytes = Mp4FragmentFixtures.build(fragments, options)
        val oracle = media3Extract({ FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED) }, bytes)
        val demuxer = checkNotNull(Mp4Container.open(MemorySource(bytes)))
        val format = demuxer.info.format as AacStreamFormat

        assertEquals(oracle.sampleRate, format.sampleRate)
        assertEquals(oracle.channelCount, format.channelCount)
        assertArrayEquals(byteArrayOf(0x11, 0x90.toByte()), format.audioSpecificConfig)
        assertEquals(oracle.durationUs, demuxer.info.durationUs)
        assertFalse(demuxer.seekIndex.isSeekable)

        val snapshots = readAll(demuxer, 256)
        assertEquals(oracle.sampleTimes, snapshots.map { it.timeUs })
        assertArrayEquals(oracle.samples, concatSnapshots(snapshots))
        snapshots.forEach { assertEquals(21_333L, it.durationUs) }
        assertTrue(snapshots.all { it.isKeyframe })

        val firstMoof = indexOfType(bytes, "moof")
        val firstSeek = oracle.seekPoints(0L).first()
        assertEquals(0L, firstSeek.timeUs)
        assertEquals(firstSeek.byteOffset, demuxer.seekIndex.resolve(0L).byteOffset)
        assertEquals(firstMoof.toLong(), demuxer.seekIndex.resolve(0L).byteOffset)
        assertEquals(0L, demuxer.seekIndex.resolve(50_000L).timeUs)
        assertTrue(demuxer.seekIndex.resolve(0L).exact)
        assertFalse(demuxer.seekIndex.resolve(50_000L).exact)
        demuxer.close()
    }

    @Test
    fun `带 sidx 的分片按 Media3 分片索引定位并续读对应样本`() {
        val fragments = listOf(
            fragment(
                tfdt = 0L,
                truns = listOf(
                    Mp4FragmentFixtures.TrunSpec(
                        samples = listOf(sample(201, 1_024), sample(202, 1_024)),
                    ),
                ),
            ),
            fragment(
                tfdt = 2_048L,
                truns = listOf(
                    Mp4FragmentFixtures.TrunSpec(
                        samples = listOf(sample(203, 1_024), sample(204, 1_024)),
                    ),
                ),
            ),
        )
        val options = Mp4FragmentFixtures.BuildOptions(
            timescale = 48_000,
            movieTimescale = 1_000,
            trexDefaultDuration = 1_024,
            tkhdDuration = 85L,
            sidx = Mp4FragmentFixtures.SidxSpec(),
        )
        val bytes = Mp4FragmentFixtures.build(fragments, options)
        val oracle = media3Extract({ FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED) }, bytes)
        val demuxer = checkNotNull(Mp4Container.open(MemorySource(bytes)))

        assertEquals(oracle.durationUs, demuxer.info.durationUs)
        assertTrue(demuxer.seekIndex.isSeekable)
        for (probe in listOf(0L, 10_000L, 42_666L, 50_000L, 85_333L, 200_000L)) {
            val point = oracle.seekPoints(probe).first()
            val ours = demuxer.seekIndex.resolve(probe)
            assertEquals("t=$probe 定位时间", point.timeUs, ours.timeUs)
            assertEquals("t=$probe 定位偏移", point.byteOffset, ours.byteOffset)
            assertEquals("t=$probe exact", point.timeUs == probe, ours.exact)
        }
        val snapshots = readAll(demuxer, 256)
        assertEquals(oracle.sampleTimes, snapshots.map { it.timeUs })
        assertArrayEquals(oracle.samples, concatSnapshots(snapshots))

        val landed = demuxer.seek(50_000L)
        assertEquals(42_666L, landed.timeUs)
        val fromSecond = readAll(demuxer, 256)
        assertEquals(listOf(203, 204), fromSecond.map { it.data[0].toInt() and 0xFF })
        assertEquals(oracle.sampleTimes.drop(2), fromSecond.map { it.timeUs })
        demuxer.close()
    }

    @Test
    fun `多 trun 多 traf 与 tfhd 默认值及合成偏移与 Media3 一致`() {
        val foreignTraf = Mp4FragmentFixtures.TrafSpec(
            tfhd = Mp4FragmentFixtures.TfhdSpec(trackId = 2, defaultSampleDuration = 1_024),
            tfdt = 0L,
            truns = listOf(Mp4FragmentFixtures.TrunSpec(samples = emptyList(), sampleDurationPresent = false)),
        )
        val ownTraf = Mp4FragmentFixtures.TrafSpec(
            tfhd = Mp4FragmentFixtures.TfhdSpec(
                defaultSampleDuration = 1_024,
                defaultSampleFlags = 0,
            ),
            tfdt = 0L,
            truns = listOf(
                Mp4FragmentFixtures.TrunSpec(
                    samples = listOf(sample(11, 1_024), sample(12, 1_024)),
                    sampleDurationPresent = false,
                    firstSampleFlags = 0x0001_0000,
                ),
                Mp4FragmentFixtures.TrunSpec(
                    samples = listOf(
                        Mp4FragmentFixtures.SampleSpec(byteArrayOf(13), duration = 960, cto = 48),
                        Mp4FragmentFixtures.SampleSpec(byteArrayOf(14), duration = 960, cto = 0),
                    ),
                    sampleDurationPresent = true,
                ),
            ),
        )
        val bytes = Mp4FragmentFixtures.build(
            listOf(Mp4FragmentFixtures.FragmentSpec(trafs = listOf(foreignTraf, ownTraf))),
            Mp4FragmentFixtures.BuildOptions(
                timescale = 48_000,
                tkhdDuration = 64L,
            ),
        )
        val oracle = media3Extract({ FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED) }, bytes)
        val demuxer = checkNotNull(Mp4Container.open(MemorySource(bytes)))

        assertEquals(oracle.durationUs, demuxer.info.durationUs)
        val snapshots = readAll(demuxer, 256)
        assertEquals(oracle.sampleTimes, snapshots.map { it.timeUs })
        assertArrayEquals(oracle.samples, concatSnapshots(snapshots))
        assertEquals(4, snapshots.size)
        assertEquals(11, snapshots[0].data[0].toInt())
        assertFalse(snapshots[0].isKeyframe)
        assertTrue(snapshots[1].isKeyframe)
        assertTrue(snapshots[2].isKeyframe)
        assertEquals(listOf(20_000L, 20_000L), snapshots.drop(2).map { it.durationUs })
        demuxer.close()
    }

    @Test
    fun `tfhd 显式 base_data_offset 与 mehd 时长优先级对齐 Media3`() {
        val traf = Mp4FragmentFixtures.TrafSpec(
            tfhd = Mp4FragmentFixtures.TfhdSpec(
                defaultBaseIsMoof = false,
                explicitBaseDataOffset = true,
                defaultSampleDuration = 1_024,
            ),
            tfdt = 0L,
            truns = listOf(
                Mp4FragmentFixtures.TrunSpec(
                    samples = listOf(sample(21), sample(22)),
                    sampleDurationPresent = false,
                ),
            ),
        )
        val bytes = Mp4FragmentFixtures.build(
            listOf(Mp4FragmentFixtures.FragmentSpec(trafs = listOf(traf))),
            Mp4FragmentFixtures.BuildOptions(
                timescale = 48_000,
                movieTimescale = 1_000,
                trexDefaultDuration = 1_024,
                mehdDuration = 90L,
                mdhdDuration = 4_096,
                tkhdDuration = 85L,
            ),
        )
        val oracle = media3Extract({ FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED) }, bytes)
        val demuxer = checkNotNull(Mp4Container.open(MemorySource(bytes)))

        assertEquals(90_000L, oracle.durationUs)
        assertEquals(oracle.durationUs, demuxer.info.durationUs)
        val snapshots = readAll(demuxer, 256)
        assertEquals(oracle.sampleTimes, snapshots.map { it.timeUs })
        assertArrayEquals(oracle.samples, concatSnapshots(snapshots))
        demuxer.close()
    }

    @Test
    fun `单条零时长编辑平移分片时间轴对齐 Media3`() {
        val bytes = Mp4FragmentFixtures.build(
            listOf(
                fragment(
                    tfdt = 1_024L,
                    truns = listOf(
                        Mp4FragmentFixtures.TrunSpec(
                            samples = listOf(sample(31), sample(32)),
                            sampleDurationPresent = false,
                        ),
                    ),
                ),
            ),
            Mp4FragmentFixtures.BuildOptions(
                timescale = 48_000,
                movieTimescale = 1_000,
                trexDefaultDuration = 1_024,
                tkhdDuration = 85L,
                editList = listOf(0L to 1_024L),
            ),
        )
        val oracle = media3Extract({ FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED) }, bytes)
        val demuxer = checkNotNull(Mp4Container.open(MemorySource(bytes)))

        assertEquals(oracle.durationUs, demuxer.info.durationUs)
        val snapshots = readAll(demuxer, 256)
        assertEquals(oracle.sampleTimes, snapshots.map { it.timeUs })
        assertArrayEquals(oracle.samples, concatSnapshots(snapshots))
        assertEquals(0L, snapshots[0].timeUs)
        demuxer.close()
    }

    private fun fragment(
        tfdt: Long?,
        truns: List<Mp4FragmentFixtures.TrunSpec>,
    ): Mp4FragmentFixtures.FragmentSpec = Mp4FragmentFixtures.FragmentSpec(
        trafs = listOf(
            Mp4FragmentFixtures.TrafSpec(
                truns = truns,
                tfdt = tfdt,
            ),
        ),
    )

    private fun sample(tag: Int, duration: Int = 1_024) = Mp4FragmentFixtures.SampleSpec(
        data = byteArrayOf(tag.toByte()),
        duration = duration,
    )

    private fun indexOfType(bytes: ByteArray, type: String): Int {
        val target = type.toByteArray(Charsets.US_ASCII)
        for (index in 0..bytes.size - 4) {
            if (bytes[index] == target[0] && bytes[index + 1] == target[1] &&
                bytes[index + 2] == target[2] && bytes[index + 3] == target[3]
            ) {
                return index - 4
            }
        }
        error("未找到 box $type")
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