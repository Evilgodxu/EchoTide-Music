package com.yichao.evilgodxu.core.audio.mp4

import com.yichao.evilgodxu.core.audio.MemorySource
import com.yichao.evilgodxu.core.audio.Mp4Fixtures
import com.yichao.evilgodxu.core.audio.container.AacStreamFormat
import com.yichao.evilgodxu.core.audio.container.AlacStreamFormat
import com.yichao.evilgodxu.core.audio.container.AudioDemuxer
import com.yichao.evilgodxu.core.audio.container.DemuxException
import com.yichao.evilgodxu.core.audio.container.DemuxRead
import com.yichao.evilgodxu.core.audio.container.PacketBuffer
import com.yichao.evilgodxu.core.audio.stream.bitDepth
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class Mp4ContainerTest {

    @Test
    fun `基本 AAC 流解析格式与样本范围并交付载荷`() {
        val samples = sampleBytes(listOf(8, 12, 6, 10))
        val entry = Mp4Fixtures.mp4aEntry(
            audioSpecificConfig = byteArrayOf(0x11, 0x90.toByte()),
            channelCount = 2,
            sampleRate = 48_000,
        )
        val bytes = Mp4Fixtures.build(
            samples,
            entry,
            Mp4Fixtures.BuildOptions(
                timescale = 48_000,
                movieTimescale = 1_000,
                stts = listOf(4 to 1_024),
                chunkSamples = listOf(2, 2),
                tkhdDuration = 86L,
            ),
        )
        val source = MemorySource(bytes)
        val demuxer = checkNotNull(Mp4Container.open(source))
        val format = demuxer.info.format as AacStreamFormat

        assertEquals(48_000, format.sampleRate)
        assertEquals(2, format.channelCount)
        assertEquals(2, format.audioObjectType)
        assertEquals(3, format.samplingFrequencyIndex)
        assertEquals(2, format.channelConfiguration)
        assertArrayEquals(byteArrayOf(0x11, 0x90.toByte()), format.audioSpecificConfig)
        assertEquals(86_000L, demuxer.info.durationUs)
        assertEquals(0, demuxer.info.encoderDelaySamples)
        assertEquals(0, demuxer.info.encoderPaddingSamples)
        assertEquals(36L, demuxer.info.dataStartOffset)
        assertEquals(samples.sumOf { it.size }.toLong(), demuxer.info.dataLengthBytes)
        assertTrue(demuxer.seekIndex.isSeekable)
        assertFalse(demuxer.seekIndex.isEstimated)

        val snapshots = readAll(demuxer, capacity = 256)
        assertEquals(samples.size, snapshots.size)
        snapshots.forEachIndexed { index, snapshot ->
            assertArrayEquals(samples[index], snapshot.data)
            assertEquals(index * 1_024L * 1_000_000L / 48_000L, snapshot.timeUs)
            assertEquals(1_024L * 1_000_000L / 48_000L, snapshot.durationUs)
            assertTrue(snapshot.isKeyframe)
        }
        demuxer.close()
        assertTrue(source.closed)
    }

    @Test
    fun `显式 SBR 配置解析扩展采样率并保留原始 ASC`() {
        val asc = byteArrayOf(0x2B, 0x11, 0x88.toByte())
        val format = Mp4Codec.parseAudioSpecificConfig(asc)

        assertEquals(48_000, format.sampleRate)
        assertEquals(2, format.channelCount)
        assertEquals(5, format.audioObjectType)
        assertEquals(6, format.samplingFrequencyIndex)
        assertEquals(2, format.channelConfiguration)
        assertArrayEquals(asc, format.audioSpecificConfig)

        val samples = sampleBytes(listOf(10, 12))
        val entry = Mp4Fixtures.mp4aEntry(
            audioSpecificConfig = asc,
            channelCount = 2,
            sampleRate = 48_000,
        )
        val bytes = Mp4Fixtures.build(
            samples,
            entry,
            Mp4Fixtures.BuildOptions(
                timescale = 48_000,
                movieTimescale = 1_000,
                stts = listOf(2 to 2_048),
                tkhdDuration = 86L,
            ),
        )
        val demuxer = checkNotNull(Mp4Container.open(MemorySource(bytes)))
        val opened = demuxer.info.format as AacStreamFormat
        assertEquals(48_000, opened.sampleRate)
        assertEquals(2, opened.channelCount)
        assertEquals(5, opened.audioObjectType)
        assertArrayEquals(asc, opened.audioSpecificConfig)
        assertEquals(2, readAll(demuxer, capacity = 64).size)
        demuxer.close()
    }

    @Test
    fun `gapless 编辑列表设置时延与填充且时长取编辑时长`() {
        val samples = sampleBytes(listOf(21, 4, 4, 4, 4, 4, 4, 4, 4))
        val entry = Mp4Fixtures.mp4aEntry(byteArrayOf(0x12, 0x08), channelCount = 1, sampleRate = 44_100)
        val bytes = Mp4Fixtures.build(
            samples,
            entry,
            Mp4Fixtures.BuildOptions(
                timescale = 44_100,
                movieTimescale = 1_000,
                stts = listOf(9 to 1_024),
                editList = listOf(185L to 1_024L),
                mdhdDuration = 9_216L,
            ),
        )
        val demuxer = checkNotNull(Mp4Container.open(MemorySource(bytes)))
        assertEquals(185_000L, demuxer.info.durationUs)
        assertEquals(1_024, demuxer.info.encoderDelaySamples)
        assertEquals(34, demuxer.info.encoderPaddingSamples)

        val snapshots = readAll(demuxer, capacity = 64)
        assertEquals(9, snapshots.size)
        val expectedTimes = listOf(0L, 23_219L, 46_439L, 69_659L, 92_879L, 116_099L, 139_319L, 162_539L, 185_759L)
        assertEquals(expectedTimes, snapshots.map { it.timeUs })
        snapshots.forEach { assertEquals(23_219L, it.durationUs) }
        demuxer.close()
    }

    @Test
    fun `多段编辑按呈现时间重排样本且空编辑推进时间轴`() {
        val samples = sampleBytes(listOf(4, 5, 6, 7))
        val entry = Mp4Fixtures.mp4aEntry(byteArrayOf(0x11, 0x90.toByte()))
        val bytes = Mp4Fixtures.build(
            samples,
            entry,
            Mp4Fixtures.BuildOptions(
                timescale = 1_000,
                movieTimescale = 1_000,
                stts = listOf(4 to 1_000),
                editList = listOf(500L to -1L, 2_000L to 1_000L),
            ),
        )
        val demuxer = checkNotNull(Mp4Container.open(MemorySource(bytes)))
        assertEquals(2_500_000L, demuxer.info.durationUs)

        val snapshots = readAll(demuxer, capacity = 64)
        assertEquals(2, snapshots.size)
        assertArrayEquals(samples[1], snapshots[0].data)
        assertArrayEquals(samples[2], snapshots[1].data)
        assertEquals(500_000L, snapshots[0].timeUs)
        assertEquals(1_500_000L, snapshots[1].timeUs)
        assertEquals(1_000_000L, snapshots[0].durationUs)
        demuxer.close()
    }

    @Test
    fun `零时长单编辑按编辑起点平移时间戳`() {
        val samples = sampleBytes(listOf(4, 4, 4, 4, 4, 4))
        val entry = Mp4Fixtures.mp4aEntry(byteArrayOf(0x11, 0x90.toByte()))
        val bytes = Mp4Fixtures.build(
            samples,
            entry,
            Mp4Fixtures.BuildOptions(
                timescale = 1_000,
                movieTimescale = 1_000,
                stts = listOf(6 to 1_000),
                editList = listOf(0L to 5_000L),
            ),
        )
        val demuxer = checkNotNull(Mp4Container.open(MemorySource(bytes)))
        assertEquals(1_000_000L, demuxer.info.durationUs)
        val times = readAll(demuxer, capacity = 64).map { it.timeUs }
        assertEquals(
            listOf(-5_000_000L, -4_000_000L, -3_000_000L, -2_000_000L, -1_000_000L, 0L),
            times,
        )
        demuxer.close()
    }

    @Test
    fun `部分同步样本定位到同步样本并标记关键帧`() {
        val samples = sampleBytes(listOf(4, 4, 4, 4, 4, 4))
        val entry = Mp4Fixtures.mp4aEntry(byteArrayOf(0x11, 0x90.toByte()))
        val bytes = Mp4Fixtures.build(
            samples,
            entry,
            Mp4Fixtures.BuildOptions(
                timescale = 1_000,
                movieTimescale = 1_000,
                stts = listOf(6 to 1_000),
                tkhdDuration = 6_000L,
                syncSamples = listOf(1, 4),
            ),
        )
        val demuxer = checkNotNull(Mp4Container.open(MemorySource(bytes)))
        val snapshots = readAll(demuxer, capacity = 64)
        assertEquals(
            listOf(true, false, false, true, false, false),
            snapshots.map { it.isKeyframe },
        )
        assertEquals(listOf(0L, 1_000_000L, 2_000_000L, 3_000_000L, 4_000_000L, 5_000_000L), snapshots.map { it.timeUs })

        val start = demuxer.seekIndex.resolve(-1L)
        assertEquals(0L, start.timeUs)
        assertEquals(true, start.exact)
        val beforeSync = demuxer.seekIndex.resolve(2_500_000L)
        assertEquals(0L, beforeSync.timeUs)
        assertFalse(beforeSync.exact)
        val exactSync = demuxer.seekIndex.resolve(3_000_000L)
        assertEquals(3_000_000L, exactSync.timeUs)
        assertTrue(exactSync.exact)
        val afterSync = demuxer.seekIndex.resolve(5_900_000L)
        assertEquals(3_000_000L, afterSync.timeUs)
        assertFalse(afterSync.exact)

        val seekTarget = demuxer.seek(3_000_000L)
        assertEquals(3_000_000L, seekTarget.timeUs)
        assertTrue(seekTarget.exact)
        val packet = PacketBuffer(ByteBuffer.allocateDirect(64))
        assertEquals(DemuxRead.Packet, demuxer.read(packet))
        val data = ByteArray(packet.payload.remaining())
        packet.payload.get(data)
        assertArrayEquals(samples[3], data)
        assertEquals(3_000_000L, packet.timeUs)
        assertTrue(packet.isKeyframe)
        assertEquals(DemuxRead.Packet, demuxer.read(packet))
        assertFalse(packet.isKeyframe)
        demuxer.close()
    }

    @Test
    fun `尾部截断样本不交付残缺数据且已有样本完整`() {
        val samples = sampleBytes(listOf(4, 5, 6))
        val entry = Mp4Fixtures.mp4aEntry(byteArrayOf(0x11, 0x90.toByte()))
        val bytes = Mp4Fixtures.build(
            samples,
            entry,
            Mp4Fixtures.BuildOptions(
                timescale = 1_000,
                movieTimescale = 1_000,
                stts = listOf(3 to 1_000),
                tkhdDuration = 3_000L,
                moovFirst = true,
            ),
        )
        val truncated = bytes.copyOf(bytes.size - 2)
        val demuxer = checkNotNull(Mp4Container.open(MemorySource(truncated)))
        val snapshots = readAll(demuxer, capacity = 64)
        assertEquals(2, snapshots.size)
        assertArrayEquals(samples[0], snapshots[0].data)
        assertArrayEquals(samples[1], snapshots[1].data)
        assertEquals(3_000_000L, demuxer.info.durationUs)
        demuxer.close()
    }

    @Test
    fun `缓冲容量不足拒绝读取且短读源完整交付`() {
        val samples = sampleBytes(listOf(64, 32, 48))
        val entry = Mp4Fixtures.mp4aEntry(byteArrayOf(0x11, 0x90.toByte()))
        val bytes = Mp4Fixtures.build(
            samples,
            entry,
            Mp4Fixtures.BuildOptions(
                timescale = 1_000,
                movieTimescale = 1_000,
                stts = listOf(3 to 1_000),
                tkhdDuration = 3_000L,
            ),
        )
        val demuxer = checkNotNull(Mp4Container.open(MemorySource(bytes)))
        val small = PacketBuffer(ByteBuffer.allocateDirect(32))
        assertThrows(IllegalArgumentException::class.java) { demuxer.read(small) }
        demuxer.close()

        val shortReadSource = MemorySource(bytes, maxRead = 1)
        val shortReadDemuxer = checkNotNull(Mp4Container.open(shortReadSource))
        val snapshots = readAll(shortReadDemuxer, capacity = 128)
        assertEquals(3, snapshots.size)
        samples.forEachIndexed { index, sample ->
            assertArrayEquals(sample, snapshots[index].data)
        }
        shortReadDemuxer.close()
        assertTrue(shortReadSource.closed)
    }

    @Test
    fun `非 MP4 与不兼容品牌返回空`() {
        assertNull(Mp4Container.open(MemorySource(ByteArray(32) { 0x5A })))
        assertNull(Mp4Container.open(MemorySource(ByteArray(0))))
        val heic = Mp4Fixtures.ftyp("heic", listOf("heic", "mif1"))
        assertNull(Mp4Container.open(MemorySource(heic)))
        val invalidFirstBox = byteArrayOf(0, 0, 0, 1, 0, 0, 0, 0)
        assertNull(Mp4Container.open(MemorySource(invalidFirstBox)))
    }

    @Test
    fun `缺少 moov 或分片 moov 缺少 mvex 明确拒绝`() {
        val ftypOnly = Mp4Fixtures.ftyp()
        assertThrows(DemuxException.MalformedContainer::class.java) {
            Mp4Container.open(MemorySource(ftypOnly))
        }
        val valid = buildSimpleValidFile()
        val moofWithoutMvex = Mp4Fixtures.concat(valid, Mp4Fixtures.box("moof", ByteArray(8)))
        assertThrows(DemuxException.MalformedContainer::class.java) {
            Mp4Container.open(MemorySource(moofWithoutMvex))
        }
    }

    @Test
    fun `不支持编码与加密样本返回空`() {
        val samples = sampleBytes(listOf(8))
        val unsupportedEntry = Mp4Fixtures.audioSampleEntry("ac-3", 2, 48_000, ByteArray(0))
        val unsupported = Mp4Fixtures.build(
            samples,
            unsupportedEntry,
            Mp4Fixtures.BuildOptions(timescale = 48_000, stts = listOf(1 to 1_024), tkhdDuration = 22L),
        )
        assertNull(Mp4Container.open(MemorySource(unsupported)))
        val encryptedEntry = Mp4Fixtures.mp4aEntry(
            byteArrayOf(0x11, 0x90.toByte()),
            encryptedSinf = true,
        )
        val encrypted = Mp4Fixtures.build(
            samples,
            encryptedEntry,
            Mp4Fixtures.BuildOptions(timescale = 48_000, stts = listOf(1 to 1_024), tkhdDuration = 22L),
        )
        assertNull(Mp4Container.open(MemorySource(encrypted)))
    }

    @Test
    fun `大尺寸 box 头可跳过并打开后续轨道`() {
        val valid = buildSimpleValidFile()
        val withLargeBox = Mp4Fixtures.concat(
            Mp4Fixtures.largeSizeBox("free", ByteArray(16)),
            valid,
        )
        val demuxer = checkNotNull(Mp4Container.open(MemorySource(withLargeBox)))
        assertEquals(2, readAll(demuxer, capacity = 64).size)
        demuxer.close()
    }

    @Test
    fun `畸形样本表与编码配置抛出容器损坏`() {
        val valid = buildSimpleValidFile()
        assertThrows(DemuxException.MalformedContainer::class.java) {
            Mp4Container.open(MemorySource(valid.copyOf().also { replaceAscii(it, "stts", "xxxx") }))
        }
        assertThrows(DemuxException.MalformedContainer::class.java) {
            Mp4Container.open(MemorySource(valid.copyOf().also { replaceAscii(it, "stsz", "xxxx") }))
        }
        val samples = sampleBytes(listOf(8))
        val badEsdsEntry = Mp4Fixtures.mp4aEntryWithRawChildren(
            children = Mp4Fixtures.box(
                "esds",
                Mp4Fixtures.fullBoxPayload(
                    0,
                    byteArrayOf(0x03, 0x01, 0x00),
                ),
            ),
        )
        val badEsds = Mp4Fixtures.build(
            samples,
            badEsdsEntry,
            Mp4Fixtures.BuildOptions(timescale = 48_000, stts = listOf(1 to 1_024), tkhdDuration = 22L),
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            Mp4Container.open(MemorySource(badEsds))
        }
        val badAscEntry = Mp4Fixtures.mp4aEntry(byteArrayOf(0x12, 0x00))
        val badAsc = Mp4Fixtures.build(
            samples,
            badAscEntry,
            Mp4Fixtures.BuildOptions(timescale = 48_000, stts = listOf(1 to 1_024), tkhdDuration = 22L),
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            Mp4Container.open(MemorySource(badAsc))
        }
        val badAlacEntry = Mp4Fixtures.alacEntry(bitDepth = 17)
        val badAlac = Mp4Fixtures.build(
            samples,
            badAlacEntry,
            Mp4Fixtures.BuildOptions(timescale = 48_000, stts = listOf(1 to 4_096), tkhdDuration = 86L),
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            Mp4Container.open(MemorySource(badAlac))
        }
    }

    @Test
    fun `ALAC cookie 采样率失真时回退样本入口采样率`() {
        val entry = Mp4Fixtures.alacEntry(sampleRate = 48_000, cookieSampleRate = 1)
        val bytes = Mp4Fixtures.build(
            sampleBytes(listOf(12)),
            entry,
            Mp4Fixtures.BuildOptions(timescale = 48_000, stts = listOf(1 to 4_096)),
        )
        val demuxer = checkNotNull(Mp4Container.open(MemorySource(bytes)))
        val format = demuxer.info.format as AlacStreamFormat
        assertEquals(48_000, format.sampleRate)
        demuxer.close()
    }

    @Test
    fun `ALAC 合法高采样率配置正常解析`() {
        val entry = Mp4Fixtures.alacEntry(sampleRate = 192_000)
        val bytes = Mp4Fixtures.build(
            sampleBytes(listOf(12)),
            entry,
            Mp4Fixtures.BuildOptions(timescale = 192_000, stts = listOf(1 to 4_096)),
        )
        val demuxer = checkNotNull(Mp4Container.open(MemorySource(bytes)))
        assertEquals(192_000, demuxer.info.format.sampleRate)
        demuxer.close()
    }

    @Test
    fun `ALAC cookie 与样本入口采样率都失真时拒绝打开`() {
        val entry = Mp4Fixtures.alacEntry(sampleRate = 1, cookieSampleRate = 1)
        val bytes = Mp4Fixtures.build(
            sampleBytes(listOf(12)),
            entry,
            Mp4Fixtures.BuildOptions(timescale = 48_000, stts = listOf(1 to 4_096)),
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            Mp4Container.open(MemorySource(bytes))
        }
    }

    @Test
    fun `AAC 显式非法采样率拒绝解析`() {
        // AOT=2、频率索引 15 后显式 24 位采样率=1 Hz、双声道
        val asc = byteArrayOf(0x17, 0x80.toByte(), 0x00, 0x00, 0x90.toByte())
        assertThrows(DemuxException.MalformedContainer::class.java) {
            Mp4Codec.parseAudioSpecificConfig(asc)
        }
    }

    @Test
    fun `不支持的编辑速率抛出未支持容器`() {
        val samples = sampleBytes(listOf(8, 8))
        val entry = Mp4Fixtures.mp4aEntry(byteArrayOf(0x11, 0x90.toByte()))
        val bytes = Mp4Fixtures.build(
            samples,
            entry,
            Mp4Fixtures.BuildOptions(
                timescale = 1_000,
                movieTimescale = 1_000,
                stts = listOf(2 to 1_000),
                editList = listOf(2_000L to 0L),
                editRateInteger = 0,
            ),
        )
        assertThrows(DemuxException.UnsupportedContainer::class.java) {
            Mp4Container.open(MemorySource(bytes))
        }
    }

    private fun buildSimpleValidFile(): ByteArray {
        val entry = Mp4Fixtures.mp4aEntry(byteArrayOf(0x11, 0x90.toByte()))
        return Mp4Fixtures.build(
            sampleBytes(listOf(8, 8)),
            entry,
            Mp4Fixtures.BuildOptions(
                timescale = 48_000,
                stts = listOf(2 to 1_024),
                tkhdDuration = 44L,
            ),
        )
    }

    private fun replaceAscii(bytes: ByteArray, from: String, to: String): Boolean {
        require(from.length == to.length)
        for (index in 0..bytes.size - from.length) {
            var matched = true
            for (offset in from.indices) {
                if (bytes[index + offset] != from[offset].code.toByte()) {
                    matched = false
                    break
                }
            }
            if (matched) {
                for (offset in to.indices) bytes[index + offset] = to[offset].code.toByte()
                return true
            }
        }
        return false
    }

    private fun sampleBytes(sizes: List<Int>): List<ByteArray> = sizes.mapIndexed { index, size ->
        ByteArray(size) { position -> ((index * 41 + position * 17 + 3) % 251).toByte() }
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
}