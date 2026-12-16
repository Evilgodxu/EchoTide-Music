package com.yichao.evilgodxu.data.music.playback.container.mp4

import com.yichao.evilgodxu.data.music.playback.container.DemuxException
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.MemorySource
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class Mp4FragmentTest {

    @Test
    fun `时长按 sidx 或 mehd 优先再退回 tkhd mdhd 与样本表末尾`() {
        val fragment = oneFragment(
            tfdt = 0L,
            samples = listOf(tagSample(31, 1_024), tagSample(32, 1_024)),
        )
        val mdhdOnly = Mp4FragmentFixtures.build(
            listOf(fragment),
            Mp4FragmentFixtures.BuildOptions(timescale = 48_000, tkhdDuration = null, mdhdDuration = 4_096),
        )
        val mdhdDemuxer = checkNotNull(Mp4Container.open(MemorySource(mdhdOnly)))
        assertEquals(85_333L, mdhdDemuxer.info.durationUs)
        mdhdDemuxer.close()

        val none = Mp4FragmentFixtures.build(
            listOf(fragment),
            Mp4FragmentFixtures.BuildOptions(timescale = 48_000, tkhdDuration = null, mdhdDuration = null),
        )
        val noneDemuxer = checkNotNull(Mp4Container.open(MemorySource(none)))
        assertEquals(42_666L, noneDemuxer.info.durationUs)
        val snapshots = readAll(noneDemuxer, 64)
        assertEquals(listOf(0L, 21_333L), snapshots.map { it.timeUs })
        assertEquals(2L, noneDemuxer.info.dataLengthBytes)
        assertArrayEquals(byteArrayOf(31, 32), concat(snapshots))
        noneDemuxer.close()
    }

    @Test
    fun `moof 位于 mdat 之后时负 data_offset 仍可读取`() {
        val bytes = Mp4FragmentFixtures.build(
            listOf(
                Mp4FragmentFixtures.FragmentSpec(
                    trafs = listOf(
                        Mp4FragmentFixtures.TrafSpec(
                            truns = listOf(
                                Mp4FragmentFixtures.TrunSpec(
                                    samples = listOf(tagSample(41), tagSample(42)),
                                ),
                            ),
                            tfdt = 0L,
                        ),
                    ),
                    moofAfterMdat = true,
                ),
            ),
            Mp4FragmentFixtures.BuildOptions(timescale = 48_000, tkhdDuration = 85L),
        )
        val demuxer = checkNotNull(Mp4Container.open(MemorySource(bytes)))
        val snapshots = readAll(demuxer, 64)
        assertEquals(listOf(41, 42), snapshots.map { it.data[0].toInt() and 0xFF })
        assertEquals(listOf(0L, 21_333L), snapshots.map { it.timeUs })
        demuxer.close()
    }

    @Test
    fun `后续 trun 省略 data_offset 时接在上一 trun 末尾`() {
        val bytes = Mp4FragmentFixtures.build(
            listOf(
                Mp4FragmentFixtures.FragmentSpec(
                    trafs = listOf(
                        Mp4FragmentFixtures.TrafSpec(
                            truns = listOf(
                                Mp4FragmentFixtures.TrunSpec(
                                    samples = listOf(tagSample(51), tagSample(52)),
                                    sampleDurationPresent = false,
                                ),
                                Mp4FragmentFixtures.TrunSpec(
                                    samples = listOf(tagSample(53)),
                                    dataOffsetPresent = false,
                                    sampleDurationPresent = false,
                                ),
                            ),
                            tfdt = 0L,
                        ),
                    ),
                ),
            ),
            Mp4FragmentFixtures.BuildOptions(
                timescale = 48_000,
                tkhdDuration = 85L,
                trexDefaultDuration = 1_024,
            ),
        )
        val demuxer = checkNotNull(Mp4Container.open(MemorySource(bytes)))
        val snapshots = readAll(demuxer, 64)
        assertEquals(listOf(51, 52, 53), snapshots.map { it.data[0].toInt() and 0xFF })
        assertEquals(listOf(0L, 21_333L, 42_666L), snapshots.map { it.timeUs })
        demuxer.close()
    }

    @Test
    fun `空 trun 与 duration_is_empty 不产出样本`() {
        val bytes = Mp4FragmentFixtures.build(
            listOf(
                Mp4FragmentFixtures.FragmentSpec(
                    trafs = listOf(
                        Mp4FragmentFixtures.TrafSpec(
                            truns = listOf(
                                Mp4FragmentFixtures.TrunSpec(samples = emptyList()),
                                Mp4FragmentFixtures.TrunSpec(samples = listOf(tagSample(61))),
                            ),
                            tfdt = 0L,
                        ),
                    ),
                ),
                Mp4FragmentFixtures.FragmentSpec(
                    trafs = listOf(
                        Mp4FragmentFixtures.TrafSpec(
                            tfhd = Mp4FragmentFixtures.TfhdSpec(durationIsEmpty = true),
                            truns = listOf(Mp4FragmentFixtures.TrunSpec(samples = listOf(tagSample(62)))),
                            tfdt = 1_024L,
                        ),
                    ),
                ),
            ),
            Mp4FragmentFixtures.BuildOptions(timescale = 48_000, tkhdDuration = 85L),
        )
        val demuxer = checkNotNull(Mp4Container.open(MemorySource(bytes)))
        val snapshots = readAll(demuxer, 64)
        assertEquals(listOf(61), snapshots.map { it.data[0].toInt() and 0xFF })
        demuxer.close()
    }

    @Test
    fun `尾部 moof 截断时保留此前完整分片`() {
        val bytes = Mp4FragmentFixtures.build(
            listOf(
                oneFragment(0L, listOf(tagSample(71))),
                oneFragment(1_024L, listOf(tagSample(72))),
            ),
            Mp4FragmentFixtures.BuildOptions(timescale = 48_000, tkhdDuration = 85L),
        )
        val firstMoof = typeOffsets(bytes, "moof")[0]
        val secondMoof = typeOffsets(bytes, "moof")[1]
        assertTrue(secondMoof > firstMoof)
        val truncated = bytes.copyOf(secondMoof + 12)
        val demuxer = checkNotNull(Mp4Container.open(MemorySource(truncated)))
        val snapshots = readAll(demuxer, 64)
        assertEquals(listOf(71), snapshots.map { it.data[0].toInt() and 0xFF })
        demuxer.close()
    }

    @Test
    fun `缺 tfhd 或缺样本默认时长大小判为畸形`() {
        val missingTfhd = Mp4FragmentFixtures.build(
            listOf(
                Mp4FragmentFixtures.FragmentSpec(
                    trafs = listOf(
                        Mp4FragmentFixtures.TrafSpec(
                            truns = listOf(Mp4FragmentFixtures.TrunSpec(samples = listOf(tagSample(81)))),
                            includeTfhd = false,
                        ),
                    ),
                ),
            ),
            Mp4FragmentFixtures.BuildOptions(timescale = 48_000, tkhdDuration = 85L),
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            Mp4Container.open(MemorySource(missingTfhd))
        }

        val missingDurationDefault = Mp4FragmentFixtures.build(
            listOf(
                Mp4FragmentFixtures.FragmentSpec(
                    trafs = listOf(
                        Mp4FragmentFixtures.TrafSpec(
                            truns = listOf(
                                Mp4FragmentFixtures.TrunSpec(
                                    samples = listOf(tagSample(82)),
                                    sampleDurationPresent = false,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
            Mp4FragmentFixtures.BuildOptions(
                timescale = 48_000,
                tkhdDuration = 85L,
                includeTrex = false,
            ),
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            Mp4Container.open(MemorySource(missingDurationDefault))
        }
    }

    @Test
    fun `trun 样本数越过 box 末尾判为畸形`() {
        val bytes = Mp4FragmentFixtures.build(
            listOf(oneFragment(0L, listOf(tagSample(91)))),
            Mp4FragmentFixtures.BuildOptions(timescale = 48_000, tkhdDuration = 85L),
        )
        val trunStart = typeOffsets(bytes, "trun")[0] - 4
        // 8 字节 box 头 + 4 字节 fullbox 之后是 sample_count
        val countOffset = trunStart + 12
        bytes[countOffset] = 0
        bytes[countOffset + 1] = 0
        bytes[countOffset + 2] = 0
        bytes[countOffset + 3] = 5
        assertThrows(DemuxException.MalformedContainer::class.java) {
            Mp4Container.open(MemorySource(bytes))
        }
    }

    @Test
    fun `加密分片与带初始样本的分片判为不支持`() {
        val sencBytes = Mp4FragmentFixtures.build(
            listOf(
                Mp4FragmentFixtures.FragmentSpec(
                    trafs = listOf(
                        Mp4FragmentFixtures.TrafSpec(
                            truns = listOf(Mp4FragmentFixtures.TrunSpec(samples = listOf(tagSample(101)))),
                            tfdt = 0L,
                            extraLeaves = Mp4Fixtures.box("senc", ByteArray(8)),
                        ),
                    ),
                ),
            ),
            Mp4FragmentFixtures.BuildOptions(timescale = 48_000, tkhdDuration = 85L),
        )
        assertThrows(DemuxException.UnsupportedContainer::class.java) {
            Mp4Container.open(MemorySource(sencBytes))
        }

        val withInitial = Mp4FragmentFixtures.build(
            listOf(oneFragment(0L, listOf(tagSample(102)))),
            Mp4FragmentFixtures.BuildOptions(timescale = 48_000, tkhdDuration = 85L),
        )
        val stszStart = typeOffsets(withInitial, "stsz")[0] - 4
        // box 头 8 + fullbox 4 + sample_size 4 之后是 sample_count
        val countOffset = stszStart + 16
        withInitial[countOffset + 3] = 1
        assertThrows(DemuxException.UnsupportedContainer::class.java) {
            Mp4Container.open(MemorySource(withInitial))
        }
    }

    @Test
    fun `短读源完整交付且包缓冲不足明确拒绝`() {
        val twoByteSamples = listOf(
            Mp4FragmentFixtures.SampleSpec(byteArrayOf(111, 1)),
            Mp4FragmentFixtures.SampleSpec(byteArrayOf(112, 2)),
        )
        val bytes = Mp4FragmentFixtures.build(
            listOf(oneFragment(0L, twoByteSamples)),
            Mp4FragmentFixtures.BuildOptions(timescale = 48_000, tkhdDuration = 85L),
        )
        val tight = checkNotNull(Mp4Container.open(MemorySource(bytes)))
        val small = PacketBuffer(ByteBuffer.allocateDirect(1))
        assertThrows(IllegalArgumentException::class.java) { tight.read(small) }
        tight.close()

        val source = MemorySource(bytes, maxRead = 1)
        val demuxer = checkNotNull(Mp4Container.open(source))
        val snapshots = readAll(demuxer, 64)
        assertEquals(listOf(111, 112), snapshots.map { it.data[0].toInt() and 0xFF })
        demuxer.close()
        assertTrue(source.closed)
    }

    @Test
    fun `不可定位的分片流 seek 回首个 moof 并从头读取`() {
        val bytes = Mp4FragmentFixtures.build(
            listOf(oneFragment(0L, listOf(tagSample(121), tagSample(122)))),
            Mp4FragmentFixtures.BuildOptions(timescale = 48_000, tkhdDuration = 85L),
        )
        val demuxer = checkNotNull(Mp4Container.open(MemorySource(bytes)))
        val firstMoof = typeOffsets(bytes, "moof")[0] - 4
        val landed = demuxer.seek(50_000L)
        assertEquals(0L, landed.timeUs)
        assertEquals(firstMoof.toLong(), landed.byteOffset)
        assertFalse(landed.exact)
        val snapshots = readAll(demuxer, 64)
        assertEquals(listOf(121, 122), snapshots.map { it.data[0].toInt() and 0xFF })
        demuxer.close()
    }

    private fun oneFragment(
        tfdt: Long?,
        samples: List<Mp4FragmentFixtures.SampleSpec>,
    ): Mp4FragmentFixtures.FragmentSpec = Mp4FragmentFixtures.FragmentSpec(
        trafs = listOf(
            Mp4FragmentFixtures.TrafSpec(
                truns = listOf(Mp4FragmentFixtures.TrunSpec(samples = samples)),
                tfdt = tfdt,
            ),
        ),
    )

    private fun tagSample(tag: Int, duration: Int = 1_024) = Mp4FragmentFixtures.SampleSpec(
        data = byteArrayOf(tag.toByte()),
        duration = duration,
    )

    private fun typeOffsets(bytes: ByteArray, type: String): List<Int> {
        val target = type.toByteArray(Charsets.US_ASCII)
        val result = ArrayList<Int>()
        for (index in 0..bytes.size - 4) {
            if (bytes[index] == target[0] && bytes[index + 1] == target[1] &&
                bytes[index + 2] == target[2] && bytes[index + 3] == target[3]
            ) {
                result += index
            }
        }
        return result
    }

    private data class Snapshot(
        val data: ByteArray,
        val timeUs: Long,
        val durationUs: Long,
        val isKeyframe: Boolean,
    )

    private fun readAll(demuxer: com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer, capacity: Int): List<Snapshot> {
        val packet = PacketBuffer(ByteBuffer.allocateDirect(capacity))
        val out = mutableListOf<Snapshot>()
        while (demuxer.read(packet) == DemuxRead.Packet) {
            val data = ByteArray(packet.payload.remaining())
            packet.payload.get(data)
            out += Snapshot(data, packet.timeUs, packet.durationUs, packet.isKeyframe)
        }
        return out
    }

    private fun concat(snapshots: List<Snapshot>): ByteArray {
        val out = ByteArrayOutputStream()
        snapshots.forEach { out.write(it.data) }
        return out.toByteArray()
    }
}