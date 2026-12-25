package com.yichao.evilgodxu.data.music.playback.container.mkv

import com.yichao.evilgodxu.data.music.playback.audio.bitDepth
import com.yichao.evilgodxu.data.music.playback.container.AacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AlacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.DemuxException
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.FlacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.MemorySource
import com.yichao.evilgodxu.data.music.playback.container.Mp3StreamFormat
import com.yichao.evilgodxu.data.music.playback.container.MpegLayer
import com.yichao.evilgodxu.data.music.playback.container.MpegVersion
import com.yichao.evilgodxu.data.music.playback.container.OpusStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.PcmSampleFormat
import com.yichao.evilgodxu.data.music.playback.container.PcmStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.VorbisStreamFormat
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MkvContainerTest {

    // ---- 基本流与格式 ----

    @Test
    fun `基本 Opus 流解析格式交付样本并关闭源`() {
        val payloads = listOf(
            MkvFixtures.payload(32, 0),
            MkvFixtures.payload(40, 1),
            MkvFixtures.payload(36, 2),
        )
        val cluster = MkvFixtures.cluster(
            0,
            MkvFixtures.simpleBlockElement(timecode = 0, samples = listOf(payloads[0])),
            MkvFixtures.simpleBlockElement(timecode = 20, samples = listOf(payloads[1])),
            MkvFixtures.simpleBlockElement(timecode = 40, samples = listOf(payloads[2])),
        )
        val bytes = MkvFixtures.standardFile(
            clusters = listOf(cluster),
            durationTicks = 60.0,
            trackEntries = listOf(
                MkvFixtures.audioTrack(
                    codecId = "A_OPUS",
                    codecPrivate = MkvFixtures.opusCodecPrivate(preSkip = 312),
                    codecDelayNs = 6_500_000,
                    seekPreRollNs = 80_000_000,
                    defaultDurationNs = 20_000_000,
                ),
            ),
            cuePoints = listOf(MkvCuePoint(0, 0)),
        )
        val source = MemorySource(bytes)
        val demuxer = checkNotNull(MkvContainer.open(source))
        val format = demuxer.info.format as OpusStreamFormat

        assertEquals(48_000, format.sampleRate)
        assertEquals(2, format.channelCount)
        assertEquals(312, format.preSkipSamples)
        assertEquals(48_000L, format.inputSampleRate)
        assertEquals(312, demuxer.info.encoderDelaySamples)
        assertEquals(0, demuxer.info.encoderPaddingSamples)
        assertEquals(60_000L, demuxer.info.durationUs)
        assertTrue(demuxer.seekIndex.isSeekable)
        assertFalse(demuxer.seekIndex.isEstimated)
        val start = demuxer.info.dataStartOffset
        assertArrayEquals(payloads[0], bytes.copyOfRange(start.toInt(), start.toInt() + payloads[0].size))
        assertEquals(bytes.size - start, demuxer.info.dataLengthBytes)

        val snapshots = readAll(demuxer, capacity = 256)
        assertEquals(listOf(0L, 20_000L, 40_000L), snapshots.map { it.timeUs })
        assertEquals(listOf(20_000L, 20_000L, 20_000L), snapshots.map { it.durationUs })
        snapshots.forEachIndexed { index, snapshot ->
            assertArrayEquals(payloads[index], snapshot.data)
            assertTrue(snapshot.isKeyframe)
        }
        assertEquals(DemuxRead.EndOfStream, demuxer.read(PacketBuffer(ByteBuffer.allocateDirect(64))))
        demuxer.close()
        assertTrue(source.closed)
    }

    @Test
    fun `Opus 无 CodecDelay 时编码延迟取 OpusHead preSkip`() {
        val demuxer = openOpusFile(
            track = MkvFixtures.audioTrack(
                codecId = "A_OPUS",
                codecPrivate = MkvFixtures.opusCodecPrivate(preSkip = 384),
            ),
        )
        assertEquals(384, demuxer.info.encoderDelaySamples)
        demuxer.close()
    }

    @Test
    fun `WebM DocType 与未知长度 Cluster 均可打开并连续交付`() {
        val payloads = List(4) { MkvFixtures.payload(24 + it * 4, it) }
        val cluster0 = MkvFixtures.cluster(
            0,
            MkvFixtures.simpleBlockElement(timecode = 0, samples = listOf(payloads[0])),
            MkvFixtures.simpleBlockElement(timecode = 20, samples = listOf(payloads[1])),
            unknownSize = true,
        )
        val cluster1 = MkvFixtures.cluster(
            40,
            MkvFixtures.simpleBlockElement(timecode = 0, samples = listOf(payloads[2])),
            MkvFixtures.simpleBlockElement(timecode = 20, samples = listOf(payloads[3])),
            unknownSize = true,
        )
        val bytes = MkvFixtures.standardFile(
            clusters = listOf(cluster0, cluster1),
            docType = MkvFixtures.WEBM,
            durationTicks = 80.0,
            trackEntries = listOf(opusTrack(defaultDurationNs = 20_000_000)),
            cuePoints = listOf(MkvCuePoint(0, 0), MkvCuePoint(40, 1)),
        )
        val demuxer = checkNotNull(MkvContainer.open(MemorySource(bytes)))
        assertEquals(80_000L, demuxer.info.durationUs)
        val snapshots = readAll(demuxer, capacity = 256)
        assertEquals(listOf(0L, 20_000L, 40_000L, 60_000L), snapshots.map { it.timeUs })
        snapshots.forEachIndexed { index, snapshot ->
            assertArrayEquals(payloads[index], snapshot.data)
            assertEquals(20_000L, snapshot.durationUs)
        }
        assertEquals(40_000L, demuxer.seekIndex.resolve(45_000L).timeUs)
        demuxer.close()
    }

    @Test
    fun `忽略 Void CRC 与非目标轨道块`() {
        val payload0 = MkvFixtures.payload(30, 1)
        val payload1 = MkvFixtures.payload(32, 2)
        val cluster = MkvFixtures.cluster(
            0,
            MkvFixtures.simpleBlockElement(track = 9, timecode = 0, samples = listOf(MkvFixtures.payload(20, 9))),
            MkvFixtures.simpleBlockElement(track = 1, timecode = 0, samples = listOf(payload0)),
            MkvFixtures.simpleBlockElement(track = 9, timecode = 5, samples = listOf(MkvFixtures.payload(24, 8))),
            MkvFixtures.simpleBlockElement(track = 1, timecode = 20, samples = listOf(payload1)),
            extraBeforeTimestamp = listOf(
                MkvFixtures.element(MkvId.CRC32, byteArrayOf(1, 2, 3, 4)),
                MkvFixtures.element(MkvId.VOID, ByteArray(12)),
            ),
        )
        val bytes = MkvFixtures.file(
            MkvFixtures.element(MkvId.VOID, ByteArray(8)),
            MkvFixtures.info(timecodeScale = 1_000_000L, durationTicks = 40.0),
            MkvFixtures.tracks(
                MkvFixtures.videoTrack(number = 9),
                MkvFixtures.audioTrack(
                    number = 1,
                    codecId = "A_OPUS",
                    codecPrivate = MkvFixtures.opusCodecPrivate(),
                    defaultDurationNs = 20_000_000,
                ),
            ),
            cluster,
        )
        val demuxer = checkNotNull(MkvContainer.open(MemorySource(bytes)))
        val snapshots = readAll(demuxer, capacity = 256)
        assertEquals(listOf(0L, 20_000L), snapshots.map { it.timeUs })
        assertArrayEquals(payload0, snapshots[0].data)
        assertArrayEquals(payload1, snapshots[1].data)
        demuxer.close()
    }

    // ---- lacing 与时长 ----

    @Test
    fun `三种 lacing 按默认帧时长推进时间线并切分载荷`() {
        val xiphSamples = listOf(
            MkvFixtures.payload(300, 0),
            MkvFixtures.payload(12, 1),
            MkvFixtures.payload(40, 2),
        )
        val fixedSamples = listOf(
            MkvFixtures.payload(16, 3),
            MkvFixtures.payload(16, 4),
        )
        val ebmlSamples = listOf(
            MkvFixtures.payload(24, 5),
            MkvFixtures.payload(18, 6),
            MkvFixtures.payload(30, 7),
            MkvFixtures.payload(12, 8),
        )
        val cluster = MkvFixtures.cluster(
            0,
            MkvFixtures.simpleBlockElement(timecode = 0, lacing = MkvLacing.Xiph, samples = xiphSamples),
            MkvFixtures.simpleBlockElement(timecode = 30, lacing = MkvLacing.Fixed, samples = fixedSamples),
            MkvFixtures.simpleBlockElement(timecode = 50, lacing = MkvLacing.Ebml, samples = ebmlSamples),
        )
        val bytes = MkvFixtures.standardFile(
            clusters = listOf(cluster),
            durationTicks = 100.0,
            trackEntries = listOf(opusTrack(defaultDurationNs = 10_000_000)),
            cuePoints = listOf(MkvCuePoint(0, 0)),
        )
        val demuxer = checkNotNull(MkvContainer.open(MemorySource(bytes)))
        val snapshots = readAll(demuxer, capacity = 512)
        val expectedSamples = xiphSamples + fixedSamples + ebmlSamples
        assertEquals(expectedSamples.size, snapshots.size)
        assertEquals(
            listOf(0L, 10_000L, 20_000L, 30_000L, 40_000L, 50_000L, 60_000L, 70_000L, 80_000L),
            snapshots.map { it.timeUs },
        )
        snapshots.forEachIndexed { index, snapshot ->
            assertArrayEquals("样本 $index", expectedSamples[index], snapshot.data)
            assertEquals(10_000L, snapshot.durationUs)
        }
        demuxer.close()
    }

    @Test
    fun `BlockGroup 时长优先于 DefaultDuration 且 Block 可位于子元素末尾`() {
        val payloads = listOf(
            MkvFixtures.payload(28, 0),
            MkvFixtures.payload(30, 1),
            MkvFixtures.payload(26, 2),
        )
        val cluster = MkvFixtures.cluster(
            10,
            MkvFixtures.blockGroupElement(
                timecode = 0,
                samples = listOf(payloads[0]),
                durationTicks = 33,
                extra = listOf(
                    MkvFixtures.signedElement(0xFB, -1),
                    MkvFixtures.uintElement(0x75A2, 12),
                ),
                blockFirst = false,
            ),
            MkvFixtures.blockGroupElement(
                timecode = 33,
                samples = listOf(payloads[1]),
                durationTicks = 17,
            ),
            MkvFixtures.simpleBlockElement(timecode = 50, samples = listOf(payloads[2])),
        )
        val bytes = MkvFixtures.standardFile(
            clusters = listOf(cluster),
            durationTicks = 70.0,
            trackEntries = listOf(opusTrack(defaultDurationNs = 20_000_000)),
            cuePoints = listOf(MkvCuePoint(10, 0)),
        )
        val demuxer = checkNotNull(MkvContainer.open(MemorySource(bytes)))
        val snapshots = readAll(demuxer, capacity = 128)
        assertEquals(listOf(10_000L, 43_000L, 60_000L), snapshots.map { it.timeUs })
        assertEquals(listOf(33_000L, 17_000L, 20_000L), snapshots.map { it.durationUs })
        snapshots.forEachIndexed { index, snapshot ->
            assertArrayEquals(payloads[index], snapshot.data)
        }
        demuxer.close()
    }

    @Test
    fun `PCM 按载荷样本数计算时长`() {
        val frame0 = MkvFixtures.payload(480 * 4, 1)
        val frame1 = MkvFixtures.payload(240 * 4, 2)
        val cluster = MkvFixtures.cluster(
            0,
            MkvFixtures.simpleBlockElement(timecode = 0, samples = listOf(frame0)),
            MkvFixtures.simpleBlockElement(timecode = 10, samples = listOf(frame1)),
        )
        val bytes = MkvFixtures.standardFile(
            clusters = listOf(cluster),
            durationTicks = 30.0,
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
        val demuxer = checkNotNull(MkvContainer.open(MemorySource(bytes)))
        val format = demuxer.info.format as PcmStreamFormat
        assertEquals(PcmSampleFormat.Signed16, format.sampleFormat)
        assertEquals(4, format.frameSize)
        val snapshots = readAll(demuxer, capacity = 4096)
        assertEquals(listOf(0L, 10_000L), snapshots.map { it.timeUs })
        assertEquals(listOf(10_000L, 5_000L), snapshots.map { it.durationUs })
        assertArrayEquals(frame0, snapshots[0].data)
        assertArrayEquals(frame1, snapshots[1].data)
        demuxer.close()
    }

    @Test
    fun `非默认 TimestampScale 换算时间戳时长与 Cues`() {
        val payloads = listOf(MkvFixtures.payload(24, 0), MkvFixtures.payload(24, 1))
        val cluster0 = MkvFixtures.cluster(
            4,
            MkvFixtures.simpleBlockElement(timecode = 0, samples = listOf(payloads[0])),
        )
        val cluster1 = MkvFixtures.cluster(
            12,
            MkvFixtures.blockGroupElement(
                timecode = 2,
                samples = listOf(payloads[1]),
                durationTicks = 4,
            ),
        )
        val bytes = MkvFixtures.standardFile(
            clusters = listOf(cluster0, cluster1),
            timecodeScale = 2_500_000L,
            durationTicks = 24.0,
            trackEntries = listOf(opusTrack()),
            cuePoints = listOf(MkvCuePoint(4, 0), MkvCuePoint(12, 1)),
        )
        val demuxer = checkNotNull(MkvContainer.open(MemorySource(bytes)))
        assertEquals(60_000L, demuxer.info.durationUs)
        val snapshots = readAll(demuxer, capacity = 64)
        assertEquals(listOf(10_000L, 35_000L), snapshots.map { it.timeUs })
        assertEquals(listOf(0L, 10_000L), snapshots.map { it.durationUs })
        assertArrayEquals(payloads[0], snapshots[0].data)

        val beforeCue = demuxer.seekIndex.resolve(20_000L)
        assertEquals(10_000L, beforeCue.timeUs)
        assertFalse(beforeCue.exact)
        val resolved = demuxer.seekIndex.resolve(35_000L)
        assertEquals(30_000L, resolved.timeUs)
        assertFalse(resolved.exact)
        val cluster0Offset = demuxer.seekIndex.resolve(10_000L).byteOffset
        val cluster1Offset = demuxer.seekIndex.resolve(30_000L).byteOffset
        assertEquals(cluster0Offset, beforeCue.byteOffset)
        assertEquals(cluster1Offset, resolved.byteOffset)
        assertTrue(cluster1Offset > cluster0Offset)
        demuxer.close()
    }

    @Test
    fun `Info 缺省 TimestampScale 按 1 毫秒换算`() {
        val cluster = MkvFixtures.cluster(
            0,
            MkvFixtures.simpleBlockElement(timecode = 25, samples = listOf(MkvFixtures.payload(16, 0))),
        )
        val bytes = MkvFixtures.standardFile(
            clusters = listOf(cluster),
            timecodeScale = null,
            durationTicks = 50.0,
            durationAsFloat32 = true,
            trackEntries = listOf(opusTrack()),
            cuePoints = listOf(MkvCuePoint(0, 0)),
        )
        val demuxer = checkNotNull(MkvContainer.open(MemorySource(bytes)))
        assertEquals(50_000L, demuxer.info.durationUs)
        val snapshots = readAll(demuxer, capacity = 64)
        assertEquals(listOf(25_000L), snapshots.map { it.timeUs })
        demuxer.close()
    }

    @Test
    fun `块内负时间码回退到 Cluster 之前`() {
        val cluster = MkvFixtures.cluster(
            100,
            MkvFixtures.simpleBlockElement(timecode = -30, samples = listOf(MkvFixtures.payload(16, 0))),
            MkvFixtures.simpleBlockElement(timecode = 10, samples = listOf(MkvFixtures.payload(16, 1))),
        )
        val bytes = MkvFixtures.standardFile(
            clusters = listOf(cluster),
            durationTicks = 120.0,
            trackEntries = listOf(opusTrack(defaultDurationNs = 20_000_000)),
            cuePoints = listOf(MkvCuePoint(0, 0)),
        )
        val demuxer = checkNotNull(MkvContainer.open(MemorySource(bytes)))
        val snapshots = readAll(demuxer, capacity = 64)
        assertEquals(listOf(70_000L, 110_000L), snapshots.map { it.timeUs })
        demuxer.close()
    }

    // ---- Cues 索引与 seek ----

    @Test
    fun `Cues 定位逐 Cluster 交付并处理精确与非精确落点`() {
        val payloads = List(6) { MkvFixtures.payload(24 + it, it) }
        val cluster0 = MkvFixtures.cluster(
            0,
            MkvFixtures.simpleBlockElement(timecode = 0, samples = listOf(payloads[0])),
            MkvFixtures.simpleBlockElement(timecode = 20, samples = listOf(payloads[1])),
        )
        val cluster1 = MkvFixtures.cluster(
            40,
            MkvFixtures.simpleBlockElement(timecode = 0, samples = listOf(payloads[2])),
            MkvFixtures.simpleBlockElement(timecode = 20, samples = listOf(payloads[3])),
        )
        val cluster2 = MkvFixtures.cluster(
            80,
            MkvFixtures.simpleBlockElement(timecode = 0, samples = listOf(payloads[4])),
            MkvFixtures.simpleBlockElement(timecode = 20, samples = listOf(payloads[5])),
        )
        val bytes = MkvFixtures.standardFile(
            clusters = listOf(cluster0, cluster1, cluster2),
            durationTicks = 120.0,
            trackEntries = listOf(opusTrack(defaultDurationNs = 20_000_000)),
            cuePoints = listOf(MkvCuePoint(0, 0), MkvCuePoint(40, 1), MkvCuePoint(80, 2)),
        )
        val demuxer = checkNotNull(MkvContainer.open(MemorySource(bytes)))
        val cue0 = demuxer.seekIndex.resolve(0L)
        val cue1 = demuxer.seekIndex.resolve(40_000L)
        val cue2 = demuxer.seekIndex.resolve(80_000L)
        assertTrue(cue0.exact)
        assertTrue(cue1.exact)
        assertTrue(cue2.exact)
        assertTrue(cue0.byteOffset < cue1.byteOffset && cue1.byteOffset < cue2.byteOffset)

        val middle = demuxer.seekIndex.resolve(50_000L)
        assertEquals(cue1.timeUs, middle.timeUs)
        assertEquals(cue1.byteOffset, middle.byteOffset)
        assertFalse(middle.exact)
        assertEquals(cue1.byteOffset, demuxer.seekIndex.resolve(79_999L).byteOffset)
        assertEquals(cue0.byteOffset, demuxer.seekIndex.resolve(-5_000L).byteOffset)

        // 非精确定位：从 Cue 所在 Cluster 起扫，丢弃完全早于目标的样本，交付首个跨越目标的样本
        val target = demuxer.seek(50_000L)
        assertEquals(40_000L, target.timeUs)
        assertEquals(cue1.byteOffset, target.byteOffset)
        assertFalse(target.exact)
        val afterMiddle = readAll(demuxer, capacity = 64)
        assertEquals(listOf(40_000L, 60_000L, 80_000L, 100_000L), afterMiddle.map { it.timeUs })
        assertArrayEquals(payloads[2], afterMiddle[0].data)

        // 目标恰好等于下一 Cluster 起点时跳过前一 Cluster 剩余帧
        demuxer.seek(60_000L)
        val exactSample = readAll(demuxer, capacity = 64)
        assertEquals(listOf(60_000L, 80_000L, 100_000L), exactSample.map { it.timeUs })

        // 定位到末尾或超出范围：直接流结束
        val endTarget = demuxer.seek(120_000L)
        assertEquals(80_000L, endTarget.timeUs)
        assertFalse(endTarget.exact)
        assertEquals(DemuxRead.EndOfStream, demuxer.read(PacketBuffer(ByteBuffer.allocateDirect(64))))
        demuxer.seek(999_000L)
        assertEquals(DemuxRead.EndOfStream, demuxer.read(PacketBuffer(ByteBuffer.allocateDirect(64))))

        // 回到开头可重新读取
        demuxer.seek(0L)
        val replayed = readAll(demuxer, capacity = 64)
        assertEquals(6, replayed.size)
        assertEquals(0L, replayed[0].timeUs)
        assertArrayEquals(payloads[0], replayed[0].data)
        demuxer.close()
    }

    @Test
    fun `目标早于首个 Cue 时落到首个 Cue 并交付该 Cluster 首个样本`() {
        val payloads = listOf(MkvFixtures.payload(20, 0), MkvFixtures.payload(22, 1))
        val cluster0 = MkvFixtures.cluster(
            0,
            MkvFixtures.simpleBlockElement(timecode = 0, samples = listOf(payloads[0])),
        )
        val cluster1 = MkvFixtures.cluster(
            80,
            MkvFixtures.simpleBlockElement(timecode = 0, samples = listOf(payloads[1])),
        )
        val bytes = MkvFixtures.standardFile(
            clusters = listOf(cluster0, cluster1),
            durationTicks = 100.0,
            trackEntries = listOf(opusTrack(defaultDurationNs = 20_000_000)),
            cuePoints = listOf(MkvCuePoint(80, 1)),
        )
        val demuxer = checkNotNull(MkvContainer.open(MemorySource(bytes)))
        val target = demuxer.seek(10_000L)
        assertEquals(80_000L, target.timeUs)
        assertFalse(target.exact)
        val snapshots = readAll(demuxer, capacity = 64)
        assertEquals(1, snapshots.size)
        assertEquals(80_000L, snapshots[0].timeUs)
        assertArrayEquals(payloads[1], snapshots[0].data)
        demuxer.close()
    }

    @Test
    fun `Cue 时间不小于总时长的尾部点被丢弃且至少保留首个`() {
        val index = MkvSeekIndex(
            longArrayOf(0L, 50_000L, 100_000L),
            longArrayOf(10L, 20L, 30L),
            durationUs = 100_000L,
        )
        assertEquals(50_000L, index.resolve(99_999L).timeUs)
        assertEquals(20L, index.resolve(99_999L).byteOffset)
        assertFalse(index.resolve(99_999L).exact)
        assertEquals(50_000L, index.resolve(100_000L).timeUs)
        assertEquals(0L, index.resolve(0L).timeUs)
        assertTrue(index.resolve(0L).exact)

        val single = MkvSeekIndex(longArrayOf(0L), longArrayOf(10L), durationUs = 0L)
        assertEquals(0L, single.resolve(500L).timeUs)
        assertEquals(10L, single.resolve(500L).byteOffset)
        assertThrows(IllegalArgumentException::class.java) {
            MkvSeekIndex(LongArray(0), LongArray(0), durationUs = 1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            MkvSeekIndex(longArrayOf(0L), longArrayOf(10L, 20L), durationUs = 1L)
        }
    }

    @Test
    fun `缺少 Cues 或缺少 Duration 时不可定位且 seek 回到首 Cluster`() {
        val payloads = listOf(MkvFixtures.payload(20, 0), MkvFixtures.payload(22, 1))
        val cluster = MkvFixtures.cluster(
            0,
            MkvFixtures.simpleBlockElement(timecode = 0, samples = listOf(payloads[0])),
            MkvFixtures.simpleBlockElement(timecode = 20, samples = listOf(payloads[1])),
        )
        val noCuesBytes = MkvFixtures.standardFile(
            clusters = listOf(cluster),
            durationTicks = 40.0,
            trackEntries = listOf(opusTrack(defaultDurationNs = 20_000_000)),
            cuePoints = null,
        )
        val noCues = checkNotNull(MkvContainer.open(MemorySource(noCuesBytes)))
        assertFalse(noCues.seekIndex.isSeekable)
        val clusterOffset = indexOfSubarray(noCuesBytes, cluster).toLong()
        assertTrue(clusterOffset > 0L)
        val target = noCues.seekIndex.resolve(20_000L)
        assertEquals(0L, target.timeUs)
        assertFalse(target.exact)
        assertEquals(clusterOffset, target.byteOffset)
        assertTrue(target.byteOffset < noCues.info.dataStartOffset)

        readAll(noCues, capacity = 64)
        val seekTarget = noCues.seek(20_000L)
        assertEquals(target.byteOffset, seekTarget.byteOffset)
        val replayed = readAll(noCues, capacity = 64)
        assertEquals(listOf(0L, 20_000L), replayed.map { it.timeUs })
        assertArrayEquals(payloads[0], replayed[0].data)
        noCues.close()

        val noDurationBytes = MkvFixtures.standardFile(
            clusters = listOf(cluster),
            durationTicks = null,
            trackEntries = listOf(opusTrack(defaultDurationNs = 20_000_000)),
            cuePoints = listOf(MkvCuePoint(0, 0)),
        )
        val noDuration = checkNotNull(MkvContainer.open(MemorySource(noDurationBytes)))
        assertFalse(noDuration.seekIndex.isSeekable)
        assertNull(noDuration.info.durationUs)
        val samples = readAll(noDuration, capacity = 64)
        assertEquals(listOf(0L, 20_000L), samples.map { it.timeUs })
        noDuration.close()
    }

    @Test
    fun `Cues 只含其它轨道时不作为音频定位索引`() {
        val cluster = MkvFixtures.cluster(
            0,
            MkvFixtures.simpleBlockElement(timecode = 0, samples = listOf(MkvFixtures.payload(20, 0))),
        )
        val bytes = MkvFixtures.standardFile(
            clusters = listOf(cluster),
            durationTicks = 20.0,
            trackEntries = listOf(opusTrack(defaultDurationNs = 20_000_000)),
            cuePoints = listOf(MkvCuePoint(0, 0, track = 9)),
        )
        val demuxer = checkNotNull(MkvContainer.open(MemorySource(bytes)))
        assertFalse(demuxer.seekIndex.isSeekable)
        assertEquals(1, readAll(demuxer, capacity = 64).size)
        demuxer.close()
    }

    // ---- 编码映射 ----

    @Test
    fun `Vorbis FLAC AAC ALAC MP3 格式映射`() {
        val vorbisSetup = MkvFixtures.vorbisSetupHeader(12)
        val vorbis = checkNotNull(MkvContainer.open(MemorySource(standardSingle(
            MkvFixtures.audioTrack(
                codecId = "A_VORBIS",
                codecPrivate = MkvFixtures.vorbisCodecPrivate(setup = vorbisSetup),
                defaultDurationNs = 21_333_333,
                samplingFrequency = 44_100.0,
                channels = 1,
            ),
        ))))
        val vorbisFormat = vorbis.info.format as VorbisStreamFormat
        assertEquals(48_000, vorbisFormat.sampleRate)
        assertEquals(2, vorbisFormat.channelCount)
        assertEquals(256, vorbisFormat.blockSize0)
        assertEquals(2_048, vorbisFormat.blockSize1)
        assertEquals(128_000, vorbisFormat.bitrateNominal)
        assertEquals(30, vorbisFormat.identificationHeader.size)
        assertArrayEquals(vorbisSetup, vorbisFormat.setupHeader)
        vorbis.close()

        val flac = checkNotNull(MkvContainer.open(MemorySource(standardSingle(
            MkvFixtures.audioTrack(
                codecId = "A_FLAC",
                codecPrivate = MkvFixtures.flacCodecPrivate(MkvFixtures.flacStreamInfo(
                    sampleRate = 44_100,
                    channels = 1,
                    bitsPerSample = 24,
                    totalSamples = 88_200L,
                )),
                bitDepth = 24,
            ),
        ))))
        val flacFormat = flac.info.format as FlacStreamFormat
        assertEquals(44_100, flacFormat.sampleRate)
        assertEquals(1, flacFormat.channelCount)
        assertEquals(24, flacFormat.bitsPerSample)
        assertEquals(4_096, flacFormat.minBlockSize)
        assertEquals(4_096, flacFormat.maxBlockSize)
        assertEquals(88_200L, flacFormat.totalSamples)
        flac.close()

        val bareFlac = checkNotNull(MkvContainer.open(MemorySource(standardSingle(
            MkvFixtures.audioTrack(
                codecId = "A_FLAC",
                codecPrivate = MkvFixtures.flacCodecPrivate(withFlacMarker = false),
            ),
        ))))
        assertEquals(48_000, (bareFlac.info.format as FlacStreamFormat).sampleRate)
        bareFlac.close()

        val aac = checkNotNull(MkvContainer.open(MemorySource(standardSingle(
            MkvFixtures.audioTrack(
                codecId = "A_AAC",
                codecPrivate = MkvFixtures.aacCodecPrivate(),
                samplingFrequency = 44_100.0,
                channels = 1,
            ),
        ))))
        val aacFormat = aac.info.format as AacStreamFormat
        assertEquals(48_000, aacFormat.sampleRate)
        assertEquals(2, aacFormat.channelCount)
        assertEquals(2, aacFormat.audioObjectType)
        assertEquals(3, aacFormat.samplingFrequencyIndex)
        assertEquals(2, aacFormat.channelConfiguration)
        assertArrayEquals(byteArrayOf(0x11, 0x90.toByte()), aacFormat.audioSpecificConfig)
        aac.close()

        val alac = checkNotNull(MkvContainer.open(MemorySource(standardSingle(
            MkvFixtures.audioTrack(
                codecId = "A_ALAC",
                codecPrivate = MkvFixtures.alacCookie(),
                bitDepth = 16,
            ),
        ))))
        val alacFormat = alac.info.format as AlacStreamFormat
        assertEquals(4_096, alacFormat.frameLength)
        assertEquals(16, alacFormat.bitDepth)
        assertEquals(40, alacFormat.pb)
        assertEquals(10, alacFormat.mb)
        assertEquals(14, alacFormat.kb)
        assertEquals(2, alacFormat.channelCount)
        assertEquals(16_388, alacFormat.maxFrameBytes)
        assertEquals(48_000, alacFormat.sampleRate)
        alac.close()

        val mp3 = checkNotNull(MkvContainer.open(MemorySource(standardSingle(
            MkvFixtures.audioTrack(
                codecId = "A_MPEG/L3",
                samplingFrequency = 48_000.0,
                channels = 2,
            ),
            firstPayload = MkvFixtures.mp3Frame(seed = 5),
        ))))
        val mp3Format = mp3.info.format as Mp3StreamFormat
        assertEquals(48_000, mp3Format.sampleRate)
        assertEquals(2, mp3Format.channelCount)
        assertEquals(MpegVersion.Mpeg1, mp3Format.version)
        assertEquals(MpegLayer.Layer3, mp3Format.layer)
        assertEquals(1_152, mp3Format.samplesPerFrame)
        mp3.close()

        val mp2Header = MkvFixtures.mp3Frame(seed = 6).also { it[1] = 0xFD.toByte() }
        val mp2 = checkNotNull(MkvContainer.open(MemorySource(standardSingle(
            MkvFixtures.audioTrack(codecId = "A_MPEG/L2", samplingFrequency = 48_000.0, channels = 2),
            firstPayload = mp2Header,
        ))))
        val mp2Format = mp2.info.format as Mp3StreamFormat
        assertEquals(MpegLayer.Layer2, mp2Format.layer)
        assertEquals(MpegVersion.Mpeg1, mp2Format.version)
        mp2.close()
    }

    @Test
    fun `PCM 位深与浮点格式映射`() {
        val cases = listOf(
            Triple("A_PCM/INT/LIT", 8, PcmSampleFormat.Unsigned8),
            Triple("A_PCM/INT/LIT", 24, PcmSampleFormat.Signed24),
            Triple("A_PCM/INT/LIT", 32, PcmSampleFormat.Signed32),
            Triple("A_PCM/FLOAT/IEEE", 32, PcmSampleFormat.Float32),
            Triple("A_PCM/FLOAT/IEEE", 64, PcmSampleFormat.Float64),
        )
        for ((codecId, bitDepth, expected) in cases) {
            val demuxer = checkNotNull(MkvContainer.open(MemorySource(standardSingle(
                MkvFixtures.audioTrack(
                    codecId = codecId,
                    bitDepth = bitDepth,
                    samplingFrequency = 96_000.0,
                    channels = 6,
                ),
            ))))
            val format = demuxer.info.format as PcmStreamFormat
            assertEquals("$codecId/$bitDepth", expected, format.sampleFormat)
            assertEquals(96_000, format.sampleRate)
            assertEquals(6, format.channelCount)
            assertEquals(expected.bytesPerSample * 6, format.frameSize)
            demuxer.close()
        }
    }

    @Test
    fun `编码延迟按 CodecDelay 四舍五入到采样帧数`() {
        val flacTrack = MkvFixtures.audioTrack(
            codecId = "A_FLAC",
            codecPrivate = MkvFixtures.flacCodecPrivate(
                MkvFixtures.flacStreamInfo(sampleRate = 44_100, channels = 2),
            ),
            codecDelayNs = 10_000_000,
            samplingFrequency = 44_100.0,
            channels = 2,
        )
        val bytes = MkvFixtures.standardFile(
            clusters = listOf(singlePayloadCluster()),
            durationTicks = 20.0,
            trackEntries = listOf(flacTrack),
            cuePoints = listOf(MkvCuePoint(0, 0)),
        )
        val demuxer = checkNotNull(MkvContainer.open(MemorySource(bytes)))
        assertEquals(441, demuxer.info.encoderDelaySamples)
        demuxer.close()
    }

    // ---- 不识别与畸形输入 ----

    @Test
    fun `未知编码 非 EBML 非 Matroska WebM 及无音频轨返回 null`() {
        assertNull(MkvContainer.open(MemorySource(ByteArray(64) { 0x11 })))
        assertNull(MkvContainer.open(MemorySource(ByteArray(0))))
        assertNull(MkvContainer.open(MemorySource(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x80.toByte()))))
        assertNull(MkvContainer.open(MemorySource(MkvFixtures.concat(MkvFixtures.ebmlHeader("other"), MkvFixtures.file()))))

        val unknownCodec = MkvFixtures.standardFile(
            clusters = listOf(singlePayloadCluster()),
            durationTicks = 20.0,
            trackEntries = listOf(
                MkvFixtures.audioTrack(codecId = "A_AC3", samplingFrequency = 48_000.0, channels = 6),
            ),
            cuePoints = listOf(MkvCuePoint(0, 0)),
        )
        assertNull(MkvContainer.open(MemorySource(unknownCodec)))

        val bigEndianPcm = MkvFixtures.standardFile(
            clusters = listOf(singlePayloadCluster()),
            durationTicks = 20.0,
            trackEntries = listOf(
                MkvFixtures.audioTrack(codecId = "A_PCM/INT/BIG", bitDepth = 16),
            ),
            cuePoints = listOf(MkvCuePoint(0, 0)),
        )
        assertNull(MkvContainer.open(MemorySource(bigEndianPcm)))

        val videoOnly = MkvFixtures.standardFile(
            clusters = listOf(singlePayloadCluster()),
            durationTicks = 20.0,
            trackEntries = listOf(MkvFixtures.videoTrack(number = 1)),
            cuePoints = listOf(MkvCuePoint(0, 0)),
        )
        assertNull(MkvContainer.open(MemorySource(videoOnly)))
    }

    @Test
    fun `加密或压缩内容编码判不支持`() {
        val baseTrack = MkvFixtures.audioTrack(
            codecId = "A_OPUS",
            codecPrivate = MkvFixtures.opusCodecPrivate(),
            defaultDurationNs = 20_000_000,
        )
        val encrypted = MkvFixtures.standardFile(
            clusters = listOf(singlePayloadCluster()),
            durationTicks = 20.0,
            trackEntries = listOf(
                MkvFixtures.audioTrack(
                    codecId = "A_OPUS",
                    codecPrivate = MkvFixtures.opusCodecPrivate(),
                    defaultDurationNs = 20_000_000,
                    encrypted = true,
                ),
            ),
            cuePoints = listOf(MkvCuePoint(0, 0)),
        )
        assertThrows(DemuxException.UnsupportedContainer::class.java) {
            MkvContainer.open(MemorySource(encrypted))
        }
        val compressed = MkvFixtures.standardFile(
            clusters = listOf(singlePayloadCluster()),
            durationTicks = 20.0,
            trackEntries = listOf(
                MkvFixtures.audioTrack(
                    codecId = "A_OPUS",
                    codecPrivate = MkvFixtures.opusCodecPrivate(),
                    defaultDurationNs = 20_000_000,
                    compressed = true,
                ),
            ),
            cuePoints = listOf(MkvCuePoint(0, 0)),
        )
        assertThrows(DemuxException.UnsupportedContainer::class.java) {
            MkvContainer.open(MemorySource(compressed))
        }
        // 基准轨未声明内容编码时正常打开
        val plain = MkvFixtures.standardFile(
            clusters = listOf(singlePayloadCluster()),
            durationTicks = 20.0,
            trackEntries = listOf(baseTrack),
            cuePoints = listOf(MkvCuePoint(0, 0)),
        )
        checkNotNull(MkvContainer.open(MemorySource(plain))).close()
    }

    @Test
    fun `结构缺失或版本不支持判畸形容器`() {
        // EBML 头之后没有 Segment
        assertMalformed(MkvFixtures.concat(MkvFixtures.ebmlHeader(), MkvFixtures.element(MkvId.VOID, byteArrayOf(1, 2))))

        val cluster = singlePayloadCluster()
        val track = opusTrack(defaultDurationNs = 20_000_000)
        // 缺 Info
        assertMalformed(MkvFixtures.file(MkvFixtures.tracks(track), cluster))
        // 缺 Tracks
        assertMalformed(MkvFixtures.file(MkvFixtures.info(durationTicks = 20.0), cluster))
        // 缺 Cluster
        assertMalformed(MkvFixtures.file(MkvFixtures.info(durationTicks = 20.0), MkvFixtures.tracks(track)))
        // EBMLReadVersion 非 1
        assertMalformed(
            MkvFixtures.concat(
                MkvFixtures.master(
                    MkvId.EBML,
                    MkvFixtures.uintElement(MkvId.EBML_READ_VERSION, 2),
                    MkvFixtures.stringElement(MkvId.DOC_TYPE, "matroska"),
                    MkvFixtures.uintElement(MkvId.DOC_TYPE_READ_VERSION, 2),
                ),
                MkvFixtures.file(MkvFixtures.info(durationTicks = 20.0), MkvFixtures.tracks(track), cluster),
            ),
        )
        // DocTypeReadVersion 超范围
        assertMalformed(
            MkvFixtures.concat(
                MkvFixtures.master(
                    MkvId.EBML,
                    MkvFixtures.uintElement(MkvId.EBML_READ_VERSION, 1),
                    MkvFixtures.stringElement(MkvId.DOC_TYPE, "matroska"),
                    MkvFixtures.uintElement(MkvId.DOC_TYPE_READ_VERSION, 3),
                ),
                MkvFixtures.file(MkvFixtures.info(durationTicks = 20.0), MkvFixtures.tracks(track), cluster),
            ),
        )
        // 轨道缺 TrackNumber / CodecID / 采样率 / 声道
        assertMalformed(MkvFixtures.file(MkvFixtures.info(durationTicks = 20.0), MkvFixtures.tracks(
            MkvFixtures.audioTrack(number = 0, codecId = "A_OPUS", codecPrivate = MkvFixtures.opusCodecPrivate()),
        ), cluster))
        assertMalformed(MkvFixtures.file(MkvFixtures.info(durationTicks = 20.0), MkvFixtures.tracks(
            MkvFixtures.audioTrack(number = 1, codecId = "", codecPrivate = MkvFixtures.opusCodecPrivate()),
        ), cluster))
        assertMalformed(MkvFixtures.file(MkvFixtures.info(durationTicks = 20.0), MkvFixtures.tracks(
            MkvFixtures.audioTrack(codecId = "A_OPUS", codecPrivate = MkvFixtures.opusCodecPrivate(), samplingFrequency = 0.0),
        ), cluster))
        assertMalformed(MkvFixtures.file(MkvFixtures.info(durationTicks = 20.0), MkvFixtures.tracks(
            MkvFixtures.audioTrack(codecId = "A_OPUS", codecPrivate = MkvFixtures.opusCodecPrivate(), channels = 0),
        ), cluster))
        // Info TimestampScale 为 0 或 Duration 非法
        assertMalformed(MkvFixtures.file(
            MkvFixtures.info(timecodeScale = 0L, durationTicks = 20.0), MkvFixtures.tracks(track), cluster,
        ))
        assertMalformed(MkvFixtures.file(
            MkvFixtures.info(timecodeScale = 1_000_000L, durationTicks = -5.0), MkvFixtures.tracks(track), cluster,
        ))
        assertMalformed(MkvFixtures.file(
            MkvFixtures.info(timecodeScale = 1_000_000L, durationTicks = Double.NaN), MkvFixtures.tracks(track), cluster,
        ))
    }

    @Test
    fun `损坏的编码私有数据与首帧判畸形容器`() {
        // Opus 缺私有数据 / 私有数据非 OpusHead
        assertMalformed(standardSingle(MkvFixtures.audioTrack(codecId = "A_OPUS")))
        assertMalformed(standardSingle(MkvFixtures.audioTrack(
            codecId = "A_OPUS",
            codecPrivate = "NotOpusHead123456".toByteArray(Charsets.US_ASCII),
        )))
        // Vorbis 私有数据缺 0x02 / 缺 setup 0x05 / ident 长度越界
        assertMalformed(standardSingle(MkvFixtures.audioTrack(
            codecId = "A_VORBIS",
            codecPrivate = ByteArray(40) { 0x07 },
        )))
        val badSetup = MkvFixtures.concat(
            byteArrayOf(0x02, 30, 16),
            MkvFixtures.vorbisIdentification(),
            MkvFixtures.vorbisCommentHeader(),
            byteArrayOf(0x07, 1, 2, 3),
        )
        assertMalformed(standardSingle(MkvFixtures.audioTrack(
            codecId = "A_VORBIS",
            codecPrivate = badSetup,
        )))
        assertMalformed(standardSingle(MkvFixtures.audioTrack(
            codecId = "A_VORBIS",
            codecPrivate = MkvFixtures.concat(byteArrayOf(0x02, 127, 16, 0x01), ByteArray(8)),
        )))
        // FLAC 私有数据过短 / 含非 STREAMINFO 块
        assertMalformed(standardSingle(MkvFixtures.audioTrack(
            codecId = "A_FLAC",
            codecPrivate = byteArrayOf(1, 2, 3),
        )))
        assertMalformed(standardSingle(MkvFixtures.audioTrack(
            codecId = "A_FLAC",
            codecPrivate = MkvFixtures.concat(
                "fLaC".toByteArray(Charsets.US_ASCII),
                byteArrayOf(0x81.toByte(), 0x00, 0x00, 0x04),
                ByteArray(4),
            ),
        )))
        // AAC 空私有数据
        assertMalformed(standardSingle(MkvFixtures.audioTrack(
            codecId = "A_AAC",
            codecPrivate = ByteArray(0),
        )))
        // ALAC 私有数据不足 cookie 长度
        assertMalformed(standardSingle(MkvFixtures.audioTrack(
            codecId = "A_ALAC",
            codecPrivate = ByteArray(10),
        )))
        // PCM 不支持的位深
        assertMalformed(standardSingle(MkvFixtures.audioTrack(
            codecId = "A_PCM/INT/LIT",
            bitDepth = 12,
        )))
        assertMalformed(standardSingle(MkvFixtures.audioTrack(
            codecId = "A_PCM/FLOAT/IEEE",
            bitDepth = 16,
        )))
        // MPEG 首帧帧头非法 / 层与 CodecID 不一致
        assertMalformed(standardSingle(
            MkvFixtures.audioTrack(codecId = "A_MPEG/L3", samplingFrequency = 48_000.0, channels = 2),
            firstPayload = ByteArray(384),
        ))
        assertMalformed(standardSingle(
            MkvFixtures.audioTrack(codecId = "A_MPEG/L3", samplingFrequency = 48_000.0, channels = 2),
            firstPayload = MkvFixtures.mp3Frame(seed = 2).also { it[1] = 0xFD.toByte() },
        ))
    }

    @Test
    fun `畸形 EBML 长度非法或元数据截断判畸形容器`() {
        // 元素 ID 首字节 0x00 非法
        val badId = MkvFixtures.concat(
            MkvFixtures.ebmlHeader(),
            byteArrayOf(0x18, 0x53, 0x80.toByte(), 0x67, 0x80.toByte(), 0x00),
        )
        assertMalformed(badId)
        // Segment 内 Info 声明的长度越过源末尾
        val truncatedInfo = MkvFixtures.concat(
            MkvFixtures.ebmlHeader(),
            MkvFixtures.idBytes(MkvId.SEGMENT),
            MkvFixtures.sizeBytes(16),
            MkvFixtures.idBytes(MkvId.INFO),
            MkvFixtures.sizeBytes(64),
            ByteArray(8),
        )
        assertMalformed(truncatedInfo)
        // 块轨号首字节 0x00 非法
        val badBlock = MkvFixtures.standardFile(
            clusters = listOf(
                MkvFixtures.cluster(
                    0,
                    MkvFixtures.binaryElement(MkvId.SIMPLE_BLOCK, byteArrayOf(0x00, 0x00, 0x00, 0x00, 0x01, 0x02)),
                ),
            ),
            durationTicks = 20.0,
            trackEntries = listOf(opusTrack()),
            cuePoints = listOf(MkvCuePoint(0, 0)),
        )
        assertMalformed(badBlock)
    }

    // ---- 边界与读取健壮性 ----

    @Test
    fun `短读数据源仍可完整打开与读取`() {
        val payloads = List(3) { MkvFixtures.payload(30, it) }
        val cluster = MkvFixtures.cluster(
            0,
            MkvFixtures.simpleBlockElement(timecode = 0, lacing = MkvLacing.Xiph, samples = payloads),
        )
        val bytes = MkvFixtures.standardFile(
            clusters = listOf(cluster),
            durationTicks = 30.0,
            trackEntries = listOf(opusTrack(defaultDurationNs = 10_000_000)),
            cuePoints = listOf(MkvCuePoint(0, 0)),
        )
        val source = MemorySource(bytes, maxRead = 3)
        val demuxer = checkNotNull(MkvContainer.open(source))
        val snapshots = readAll(demuxer, capacity = 128)
        assertEquals(listOf(0L, 10_000L, 20_000L), snapshots.map { it.timeUs })
        snapshots.forEachIndexed { index, snapshot ->
            assertArrayEquals(payloads[index], snapshot.data)
        }
        demuxer.close()
        assertTrue(source.closed)
    }

    @Test
    fun `包缓冲容量不足时抛出明确异常`() {
        val demuxer = openOpusFile(
            track = opusTrack(defaultDurationNs = 20_000_000),
            payloadSize = 64,
        )
        val packet = PacketBuffer(ByteBuffer.allocateDirect(16))
        val error = assertThrows(IllegalArgumentException::class.java) { demuxer.read(packet) }
        assertTrue(error.message.orEmpty().contains("包缓冲容量"))
        demuxer.close()
    }

    @Test
    fun `截断块与其后数据止停且不交付残缺样本`() {
        val payload0 = MkvFixtures.payload(24, 0)
        val payload1 = MkvFixtures.payload(48, 1)
        val cluster = MkvFixtures.cluster(
            0,
            MkvFixtures.simpleBlockElement(timecode = 0, samples = listOf(payload0)),
            MkvFixtures.simpleBlockElement(timecode = 20, samples = listOf(payload1)),
        )
        val full = MkvFixtures.file(
            MkvFixtures.info(durationTicks = 40.0),
            MkvFixtures.tracks(opusTrack(defaultDurationNs = 20_000_000)),
            cluster,
        )
        // 定位第二个块的载荷并截掉一半
        val payload1Start = indexOfSubarray(full, payload1)
        assertTrue(payload1Start > 0)
        val truncated = full.copyOfRange(0, payload1Start + payload1.size / 2)
        val demuxer = checkNotNull(MkvContainer.open(MemorySource(truncated)))
        val snapshots = readAll(demuxer, capacity = 64)
        assertEquals(1, snapshots.size)
        assertEquals(0L, snapshots[0].timeUs)
        assertArrayEquals(payload0, snapshots[0].data)
        demuxer.close()
    }

    @Test
    fun `仅有首个样本之前的块头被截断时入口判畸形`() {
        val payload = MkvFixtures.payload(24, 0)
        val cluster = MkvFixtures.cluster(
            0,
            MkvFixtures.simpleBlockElement(timecode = 0, samples = listOf(payload)),
        )
        val full = MkvFixtures.file(
            MkvFixtures.info(durationTicks = 20.0),
            MkvFixtures.tracks(opusTrack()),
            cluster,
        )
        val payloadStart = indexOfSubarray(full, payload)
        assertTrue(payloadStart > 0)
        val truncated = full.copyOfRange(0, payloadStart + 4)
        assertMalformed(truncated)
    }

    // ---- 辅助 ----

    private fun opusTrack(
        number: Long = 1,
        defaultDurationNs: Long? = null,
    ): ByteArray = MkvFixtures.audioTrack(
        number = number,
        codecId = "A_OPUS",
        codecPrivate = MkvFixtures.opusCodecPrivate(),
        defaultDurationNs = defaultDurationNs,
    )

    private fun singlePayloadCluster(payloadSize: Int = 24): ByteArray = MkvFixtures.cluster(
        0,
        MkvFixtures.simpleBlockElement(timecode = 0, samples = listOf(MkvFixtures.payload(payloadSize, 0))),
    )

    private fun standardSingle(
        track: ByteArray,
        firstPayload: ByteArray = MkvFixtures.payload(16, 0),
    ): ByteArray = MkvFixtures.standardFile(
        clusters = listOf(MkvFixtures.cluster(
            0,
            MkvFixtures.simpleBlockElement(timecode = 0, samples = listOf(firstPayload)),
        )),
        durationTicks = 20.0,
        trackEntries = listOf(track),
        cuePoints = listOf(MkvCuePoint(0, 0)),
    )

    private fun openOpusFile(
        track: ByteArray,
        payloadSize: Int = 32,
    ): AudioDemuxer {
        val bytes = MkvFixtures.standardFile(
            clusters = listOf(singlePayloadCluster(payloadSize)),
            durationTicks = 20.0,
            trackEntries = listOf(track),
            cuePoints = listOf(MkvCuePoint(0, 0)),
        )
        return checkNotNull(MkvContainer.open(MemorySource(bytes)))
    }

    private fun assertMalformed(bytes: ByteArray) {
        assertThrows(DemuxException.MalformedContainer::class.java) {
            MkvContainer.open(MemorySource(bytes))
        }
    }

    private fun indexOfSubarray(haystack: ByteArray, needle: ByteArray): Int {
        outer@ for (start in 0..haystack.size - needle.size) {
            for (offset in needle.indices) {
                if (haystack[start + offset] != needle[offset]) continue@outer
            }
            return start
        }
        return -1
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