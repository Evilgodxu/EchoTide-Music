package com.yichao.evilgodxu.core.audio.engine

import com.yichao.evilgodxu.core.audio.codec.InProcessDecoder
import com.yichao.evilgodxu.core.audio.codec.PcmEncoding
import com.yichao.evilgodxu.core.audio.container.AudioDemuxer
import com.yichao.evilgodxu.core.audio.container.AudioStreamInfo
import com.yichao.evilgodxu.core.audio.container.DemuxRead
import com.yichao.evilgodxu.core.audio.container.PacketBuffer
import com.yichao.evilgodxu.core.audio.container.PcmSampleFormat
import com.yichao.evilgodxu.core.audio.container.PcmStreamFormat
import com.yichao.evilgodxu.core.audio.container.SeekIndex
import com.yichao.evilgodxu.core.audio.container.SeekTarget
import com.yichao.evilgodxu.core.audio.container.UnseekableIndex
import java.nio.ByteBuffer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 核心输出拉取循环：硬闸门、自然接续换增益、写出阻塞与首尾裁剪 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PlaybackPumpTest {

    private fun entry(id: String) = TimelineEntry(mediaId = id, sourceKey = "file:///music/$id.flac")

    private fun entries(vararg ids: String) = ids.map { entry(it) }

    private fun plannerWith(
        vararg gains: Pair<String, Float>,
        loader: OutputParametersLoader? = null,
    ): TransitionPlanner {
        if (loader != null) return TransitionPlanner(loader)
        val table = gains.toMap()
        return TransitionPlanner(OutputParametersLoader { OutputParameters(table.getValue(it.mediaId)) })
    }

    @Test
    fun `首个输出块前等待当前项参数落定`() = runTest {
        val release = CompletableDeferred<Unit>()
        val planner = TransitionPlanner(OutputParametersLoader {
            release.await()
            OutputParameters(0.5f)
        })
        val core = PlaybackCore(planner)
        val sink = FakeSink()
        val pump = PlaybackPump(core, openerWith("a" to trackSpec()), sink, this)
        val loadJob = async { core.load(this@runTest, entries("a")) }
        val pending = async { pump.pump() }
        runCurrent()
        assertFalse(loadJob.isCompleted)
        assertFalse(pending.isCompleted)
        assertTrue(sink.writes.isEmpty())

        release.complete(Unit)
        advanceUntilIdle()
        loadJob.await()
        assertEquals(PumpResult.PROGRESS, pending.await())
        assertEquals(0.5f, sink.writes.single().gain, 0f)
        assertEquals(listOf(1, 2, 3, 4), sink.writes.single().bytes.map { it.toInt() })
    }

    @Test
    fun `自然接续首块即新曲增益`() = runTest {
        val planner = plannerWith("a" to 0.5f, "b" to 2f)
        val core = PlaybackCore(planner)
        val sink = FakeSink()
        val a = trackSpec(decoded = listOf(byteArrayOf(1, 2, 3, 4)))
        val b = trackSpec(decoded = listOf(byteArrayOf(5, 6, 7, 8)))
        val pump = PlaybackPump(core, openerWith("a" to a, "b" to b), sink, this)
        core.load(this, entries("a", "b"))
        advanceUntilIdle()

        assertEquals(PumpResult.PROGRESS, pump.pump())
        assertEquals(0.5f, sink.writes.last().gain, 0f)
        // 曲末自动推进到 b，首个输出块直接带新曲增益，不沿用上一首的 0.5
        assertEquals(PumpResult.PROGRESS, pump.pump())
        assertEquals("b", core.current?.mediaId)
        assertEquals(2f, sink.writes.last().gain, 0f)
        assertEquals(listOf(5, 6, 7, 8), sink.writes.last().bytes.map { it.toInt() })
        assertEquals(listOf(0.5f, 2f), sink.writes.map { it.gain })
        // 两条目各按自己的规格配置一次
        assertEquals(2, sink.configures.size)
    }

    @Test
    fun `输出端写不进时保留余量且不重复读取`() = runTest {
        val planner = plannerWith("a" to 0.5f)
        val core = PlaybackCore(planner)
        val sink = FakeSink().apply { blockNext = 1 }
        val spec = trackSpec(decoded = listOf(byteArrayOf(1, 2, 3, 4)))
        val pump = PlaybackPump(core, openerWith("a" to spec), sink, this)
        core.load(this, entries("a"))
        advanceUntilIdle()

        assertEquals(PumpResult.WOULD_BLOCK, pump.pump())
        assertTrue(sink.writes.isEmpty())
        assertEquals(1, spec.demuxer.readCount)

        assertEquals(PumpResult.PROGRESS, pump.pump())
        assertEquals(1, spec.demuxer.readCount)
        assertEquals(listOf(1, 2, 3, 4), sink.writes.single().bytes.map { it.toInt() })
    }

    @Test
    fun `写出端部分接受时余下字节下次续写`() = runTest {
        val planner = plannerWith("a" to 0.5f)
        val core = PlaybackCore(planner)
        val sink = FakeSink().apply { maxPerWrite = 2 }
        val spec = trackSpec(decoded = listOf(byteArrayOf(1, 2, 3, 4)))
        val pump = PlaybackPump(core, openerWith("a" to spec), sink, this)
        core.load(this, entries("a"))
        advanceUntilIdle()

        assertEquals(PumpResult.PROGRESS, pump.pump())
        assertEquals(PumpResult.PROGRESS, pump.pump())
        assertEquals(listOf(1, 2, 3, 4), sink.writes.flatMap { it.bytes.toList() }.map { it.toInt() })
        assertEquals(1, spec.demuxer.readCount)
    }

    @Test
    fun `参数失效后下一次出块前重新落定`() = runTest {
        var gain = 0.5f
        val planner = TransitionPlanner(OutputParametersLoader { OutputParameters(gain) })
        val core = PlaybackCore(planner)
        val sink = FakeSink()
        val spec = trackSpec(decoded = listOf(byteArrayOf(1, 2, 3, 4), byteArrayOf(5, 6, 7, 8)))
        val pump = PlaybackPump(core, openerWith("a" to spec), sink, this)
        core.load(this, entries("a"))
        advanceUntilIdle()

        assertEquals(PumpResult.PROGRESS, pump.pump())
        assertEquals(0.5f, sink.writes.last().gain, 0f)

        // 增益开关/标签改写：参数失效，闸门关闭直到重新落定
        gain = 0.8f
        planner.invalidateAll()
        assertEquals(OutputGate.NotPrepared, core.outputGate())
        assertEquals(PumpResult.PROGRESS, pump.pump())
        assertEquals(0.8f, sink.writes.last().gain, 0f)
    }

    @Test
    fun `队列播完返回结束并关闭条目`() = runTest {
        val planner = plannerWith("a" to 0.5f)
        val core = PlaybackCore(planner)
        val sink = FakeSink()
        val spec = trackSpec(decoded = listOf(byteArrayOf(1, 2, 3, 4)))
        val pump = PlaybackPump(core, openerWith("a" to spec), sink, this)
        core.load(this, entries("a"))
        advanceUntilIdle()

        assertEquals(PumpResult.PROGRESS, pump.pump())
        assertEquals(PumpResult.ENDED, pump.pump())
        assertTrue(spec.demuxer.closed)
        assertTrue(spec.decoder.closed)
        assertEquals("a", core.current?.mediaId)
        assertEquals(1, sink.writes.size)
    }

    @Test
    fun `解码不出样本的包跳过不写出`() = runTest {
        val planner = plannerWith("a" to 0.5f)
        val core = PlaybackCore(planner)
        val sink = FakeSink()
        val spec = trackSpec(decoded = listOf(ByteArray(0), byteArrayOf(1, 2, 3, 4)))
        val pump = PlaybackPump(core, openerWith("a" to spec), sink, this)
        core.load(this, entries("a"))
        advanceUntilIdle()

        assertEquals(PumpResult.PROGRESS, pump.pump())
        assertEquals(listOf(1, 2, 3, 4), sink.writes.single().bytes.map { it.toInt() })
        assertEquals(2, spec.demuxer.readCount)
    }

    @Test
    fun `坏帧经容错解码补静音后继续播放`() = runTest {
        val planner = plannerWith("a" to 0.5f)
        val core = PlaybackCore(planner)
        val sink = FakeSink()
        val spec = trackSpec(
            decoded = listOf(byteArrayOf(1, 2, 3, 4), byteArrayOf(9, 9, 9, 9), byteArrayOf(5, 6, 7, 8)),
            corruptFrames = setOf(1),
        )
        val pump = PlaybackPump(core, openerWith("a" to spec), sink, this)
        core.load(this, entries("a"))
        advanceUntilIdle()

        assertEquals(PumpResult.PROGRESS, pump.pump())
        assertEquals(PumpResult.PROGRESS, pump.pump())
        assertEquals(PumpResult.PROGRESS, pump.pump())
        assertEquals(PumpResult.ENDED, pump.pump())
        // 坏帧走容错解码：按上一帧块长补等长静音，前后好帧原样写出，播放不中断
        assertEquals(1, spec.decoder.skippedCorrupt)
        assertEquals(listOf(1, 2, 3, 4), sink.writes[0].bytes.map { it.toInt() })
        assertEquals(listOf(0, 0, 0, 0), sink.writes[1].bytes.map { it.toInt() })
        assertEquals(listOf(5, 6, 7, 8), sink.writes[2].bytes.map { it.toInt() })
    }

    @Test
    fun `首部编码延迟样本与尾部填充在写出前裁剪`() = runTest {
        val planner = plannerWith("a" to 0.5f)
        val core = PlaybackCore(planner)
        val sink = FakeSink()
        val spec = trackSpec(
            channelCount = 1,
            decoded = listOf(byteArrayOf(1, 2, 3, 4, 5, 6)),
            encoderDelaySamples = 1,
            encoderPaddingSamples = 1,
        )
        val pump = PlaybackPump(core, openerWith("a" to spec), sink, this)
        core.load(this, entries("a"))
        advanceUntilIdle()

        assertEquals(PumpResult.PROGRESS, pump.pump())
        // 起裁 1 样本（2 字节），尾裁滞留 1 样本，只交出中间 2 字节
        assertEquals(listOf(3, 4), sink.writes.single().bytes.map { it.toInt() })
        // 曲末滞留的填充样本整块丢弃，不写出
        assertEquals(PumpResult.ENDED, pump.pump())
        assertEquals(1, sink.writes.size)
    }

    @Test
    fun `定位冲刷写出端并重建解码器从落点续播`() = runTest {
        val planner = plannerWith("a" to 0.5f)
        val core = PlaybackCore(planner)
        val sink = FakeSink()
        val spec = trackSpec(
            decoded = listOf(byteArrayOf(1, 2, 3, 4), byteArrayOf(5, 6, 7, 8), byteArrayOf(9, 10, 11, 12)),
            packetTimesUs = listOf(0L, 100_000L, 200_000L),
            packetDurationsUs = listOf(100_000L, 100_000L, 100_000L),
            seekToIndex = { 2 },
        )
        val pump = PlaybackPump(core, openerWith("a" to spec), sink, this)
        core.load(this, entries("a"))
        advanceUntilIdle()
        assertEquals(PumpResult.PROGRESS, pump.pump())

        assertTrue(pump.seekTo(150_000L))
        assertEquals(listOf(150_000L), spec.demuxer.seekCalls)
        assertEquals(1, sink.flushCount)
        assertTrue(spec.decoder.closed)
        assertEquals(1, spec.rebuildCount)

        assertEquals(PumpResult.PROGRESS, pump.pump())
        // 新解码器从落点包（第 3 包）开始解
        assertEquals("a", core.current?.mediaId)
        assertEquals(3, spec.demuxer.readCount)
        assertEquals(listOf(1, 2, 3, 4), sink.writes.last().bytes.map { it.toInt() })
        // 规格未变不重配写出端
        assertEquals(1, sink.configures.size)
    }

    @Test
    fun `定位落点早于目标时丢弃结束不晚于目标的包`() = runTest {
        val planner = plannerWith("a" to 0.5f)
        val core = PlaybackCore(planner)
        val sink = FakeSink()
        val spec = trackSpec(
            decoded = listOf(byteArrayOf(1, 2, 3, 4), byteArrayOf(5, 6, 7, 8), byteArrayOf(9, 10, 11, 12)),
            packetTimesUs = listOf(0L, 100_000L, 200_000L),
            packetDurationsUs = listOf(100_000L, 100_000L, 100_000L),
            seekToIndex = { 0 },
        )
        val pump = PlaybackPump(core, openerWith("a" to spec), sink, this)
        core.load(this, entries("a"))
        advanceUntilIdle()
        assertEquals(PumpResult.PROGRESS, pump.pump())

        assertTrue(pump.seekTo(150_000L))
        assertEquals(PumpResult.PROGRESS, pump.pump())
        // 第 1 包结束于 100ms 被丢弃，第 2 包跨越目标被解码写出
        assertEquals(2, spec.demuxer.readCount)
        assertEquals(2, sink.writes.size)
        assertEquals(1, spec.rebuildCount)
    }

    @Test
    fun `响度均衡增益施加与关闭按变化回报`() = runTest {
        var gain = 0.5f
        val planner = TransitionPlanner(OutputParametersLoader { OutputParameters(gain) })
        val core = PlaybackCore(planner)
        val sink = FakeSink()
        val spec = trackSpec(decoded = listOf(byteArrayOf(1, 2, 3, 4), byteArrayOf(5, 6, 7, 8)))
        val applied = mutableListOf<Boolean>()
        val pump = PlaybackPump(
            core,
            openerWith("a" to spec),
            sink,
            this,
            onVolumeGainAppliedChanged = { applied += it },
        )
        core.load(this, entries("a"))
        advanceUntilIdle()

        assertEquals(PumpResult.PROGRESS, pump.pump())
        assertEquals(listOf(true), applied)

        // 关闭响度均衡：参数失效后按满幅重新落定
        gain = 1f
        planner.invalidateAll()
        assertEquals(PumpResult.PROGRESS, pump.pump())
        assertEquals(listOf(true, false), applied)
    }

    @Test
    fun `条目播完关闭时复位响度均衡生效状态`() = runTest {
        val planner = plannerWith("a" to 0.5f)
        val core = PlaybackCore(planner)
        val sink = FakeSink()
        val spec = trackSpec(decoded = listOf(byteArrayOf(1, 2, 3, 4)))
        val applied = mutableListOf<Boolean>()
        val pump = PlaybackPump(
            core,
            openerWith("a" to spec),
            sink,
            this,
            onVolumeGainAppliedChanged = { applied += it },
        )
        core.load(this, entries("a"))
        advanceUntilIdle()

        assertEquals(PumpResult.PROGRESS, pump.pump())
        assertEquals(PumpResult.ENDED, pump.pump())
        assertEquals(listOf(true, false), applied)
    }

    private class TrackSpec(
        val demuxer: FakeDemuxer,
        val decoder: FakeDecoder,
        val encoding: PcmEncoding,
        val channelCount: Int,
        val sampleRate: Int,
        val decoded: List<ByteArray>,
    ) {
        var rebuildCount = 0
    }

    private fun trackSpec(
        channelCount: Int = 2,
        decoded: List<ByteArray> = listOf(byteArrayOf(1, 2, 3, 4)),
        encoderDelaySamples: Int = 0,
        encoderPaddingSamples: Int = 0,
        encoding: PcmEncoding = PcmEncoding.INT16,
        sampleRate: Int = 44_100,
        packetTimesUs: List<Long>? = null,
        packetDurationsUs: List<Long>? = null,
        seekToIndex: (Long) -> Int = { 0 },
        corruptFrames: Set<Int> = emptySet(),
    ): TrackSpec {
        val info = AudioStreamInfo(
            format = PcmStreamFormat(PcmSampleFormat.Signed16, sampleRate, channelCount),
            dataStartOffset = 0L,
            dataLengthBytes = 0L,
            durationUs = null,
            encoderDelaySamples = encoderDelaySamples,
            encoderPaddingSamples = encoderPaddingSamples,
        )
        return TrackSpec(
            demuxer = FakeDemuxer(
                info,
                packetCount = decoded.size,
                packetTimesUs = packetTimesUs,
                packetDurationsUs = packetDurationsUs,
                seekToIndex = seekToIndex,
            ),
            decoder = FakeDecoder(channelCount, sampleRate, decoded, corruptFrames),
            encoding = encoding,
            channelCount = channelCount,
            sampleRate = sampleRate,
            decoded = decoded,
        )
    }

    private fun openerWith(vararg tracks: Pair<String, TrackSpec>): TrackOpener {
        val table = tracks.toMap()
        return TrackOpener { entry ->
            val spec = table.getValue(entry.mediaId)
            OpenedTrack(
                spec.demuxer,
                spec.decoder,
                spec.encoding,
                packetCapacity = 64,
                decoderFactory = {
                    spec.rebuildCount++
                    DecoderAssembly(
                        FakeDecoder(spec.channelCount, spec.sampleRate, spec.decoded),
                        spec.encoding,
                    )
                },
            )
        }
    }

    private class FakeDemuxer(
        override val info: AudioStreamInfo,
        private val packetCount: Int,
        private val packetTimesUs: List<Long>? = null,
        private val packetDurationsUs: List<Long>? = null,
        private val seekToIndex: (Long) -> Int = { 0 },
    ) : AudioDemuxer {
        override val seekIndex: SeekIndex = UnseekableIndex(0L)
        var readCount = 0
        var closed = false
        val seekCalls = mutableListOf<Long>()

        override fun seek(timeUs: Long): SeekTarget {
            seekCalls += timeUs
            readCount = seekToIndex(timeUs)
            return SeekTarget(0L, 0L, true)
        }

        override fun read(packet: PacketBuffer): DemuxRead {
            val index = readCount
            if (index >= packetCount) {
                packet.payload.clear()
                packet.payload.limit(0)
                return DemuxRead.EndOfStream
            }
            readCount++
            packet.payload.clear()
            packet.payload.put((index + 1).toByte())
            packet.payload.flip()
            packet.timeUs = packetTimesUs?.getOrNull(index) ?: 0L
            packet.durationUs = packetDurationsUs?.getOrNull(index) ?: 0L
            return DemuxRead.Packet
        }

        override fun close() {
            closed = true
        }
    }

    private class FakeDecoder(
        override val channelCount: Int,
        override val sampleRate: Int,
        private val frames: List<ByteArray>,
        private val corruptFrames: Set<Int> = emptySet(),
    ) : InProcessDecoder {
        private var index = 0
        private var current: ByteArray = ByteArray(0)
        var closed = false
        var skippedCorrupt = 0

        override val sampleCount: Int
            get() = current.size / (2 * channelCount)

        override fun decode(data: ByteArray, length: Int) {
            val frameIndex = index
            current = frames.getOrElse(frameIndex) { ByteArray(0) }
            index++
            if (frameIndex in corruptFrames) throw IllegalArgumentException("帧内容校验失败")
        }

        override fun decodeSkippingCorrupt(data: ByteArray, length: Int) {
            val frameIndex = index
            if (frameIndex !in corruptFrames) {
                decode(data, length)
                return
            }
            index++
            skippedCorrupt++
            // 模拟解码核的补静音：块长与上一好帧相同、样本全零
            current = ByteArray(frames.getOrElse(frameIndex) { ByteArray(4) }.size)
        }

        override fun frameByteCount(encoding: PcmEncoding): Int = current.size

        override fun writePcm(out: ByteBuffer, encoding: PcmEncoding): Int {
            out.put(current)
            return current.size
        }

        override fun close() {
            closed = true
        }
    }

    private class FakeSink : PcmOutputSink {
        class Written(val bytes: ByteArray, val gain: Float)

        val configures = mutableListOf<Triple<Int, Int, PcmEncoding>>()
        val writes = mutableListOf<Written>()
        var blockNext = 0
        var maxPerWrite = Int.MAX_VALUE
        var closed = false
        var flushCount = 0

        override fun configure(sampleRate: Int, channelCount: Int, encoding: PcmEncoding) {
            configures += Triple(sampleRate, channelCount, encoding)
        }

        override fun write(pcm: ByteBuffer, gain: Float): Int {
            if (blockNext > 0) {
                blockNext--
                return 0
            }
            val count = minOf(pcm.remaining(), maxPerWrite)
            if (count <= 0) return 0
            val bytes = ByteArray(count)
            pcm.get(bytes)
            writes += Written(bytes, gain)
            return count
        }

        override fun play() = Unit

        override fun pause() = Unit

        override fun flush() {
            flushCount++
        }

        override fun close() {
            closed = true
        }
    }
}