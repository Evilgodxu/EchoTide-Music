package com.yichao.evilgodxu.core.audio

import com.yichao.evilgodxu.core.audio.automix.AutoMixPairAnalysis
import com.yichao.evilgodxu.core.audio.automix.AutoMixSegmentFeatures
import com.yichao.evilgodxu.core.audio.automix.AutoMixSupport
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
import com.yichao.evilgodxu.core.audio.engine.DecoderAssembly
import com.yichao.evilgodxu.core.audio.engine.OpenedTrack
import com.yichao.evilgodxu.core.audio.engine.OpenedTrackSnapshot
import com.yichao.evilgodxu.core.audio.engine.OutputParameters
import com.yichao.evilgodxu.core.audio.engine.OutputParametersLoader
import com.yichao.evilgodxu.core.audio.engine.PcmOutputSink
import com.yichao.evilgodxu.core.audio.engine.PlaybackCore
import com.yichao.evilgodxu.core.audio.engine.PlaybackPump
import com.yichao.evilgodxu.core.audio.engine.PumpResult
import com.yichao.evilgodxu.core.audio.engine.TimelineEntry
import com.yichao.evilgodxu.core.audio.engine.TrackOpener
import com.yichao.evilgodxu.core.audio.engine.TransitionPlanner
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 自动过渡在泵层的双路重叠、原地交接与异常/禁用回退 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PlaybackAutoMixPumpTest {

    private fun entry(id: String) = TimelineEntry(mediaId = id, sourceKey = "file:///music/$id.flac")

    @Test
    fun `自动过渡重叠完成时原地交接 B 不重配不冲刷写出端且位置连续`() = runTest {
        val planner = TransitionPlanner(OutputParametersLoader { entry ->
            OutputParameters(if (entry.mediaId == "a") 0.8f else 0.5f)
        })
        val core = PlaybackCore(planner)
        val sink = FakeSink()
        val aSpec = trackSpec(sampleRate = 8_000)
        val bSpec = trackSpec(sampleRate = 8_000)
        val openedKeys = mutableListOf<String?>()
        val autoMixEvents = mutableListOf<Boolean>()
        val support = autoMixSupport(analysis = crossfadeAnalysis())
        val pump = PlaybackPump(
            core = core,
            opener = recordingOpener(mapOf("a" to aSpec, "b" to bSpec)),
            sink = sink,
            scope = this,
            onTrackOpened = { openedKeys += it?.mediaIdKey() },
            autoMixSupport = support,
            onAutoMixActiveChanged = { autoMixEvents += it },
        )
        core.load(this, listOf(entry("a"), entry("b")))
        // 把设备侧位置推到重叠起点前 50ms，第一轮拉取即进入重叠
        sink.positionUsValue = 25_990_000L

        var writesBeforeSwitch = 0
        var iterations = 0
        while (core.current?.mediaId != "b" && iterations < 2_000) {
            pump.pump()
            sink.positionUsValue += 20_000L
            if (core.current?.mediaId == "a") writesBeforeSwitch++
            iterations++
        }

        assertEquals("b", core.current?.mediaId)
        assertTrue(writesBeforeSwitch in 20..1_000)
        // 写出端只配置过一次 A，交接与重叠全程无重配、无 flush、无关闭回调穿插
        assertEquals(listOf(Triple(8_000, 2, PcmEncoding.INT16)), sink.configures)
        assertEquals(0, sink.flushCount)
        assertEquals(listOf("a", "b"), openedKeys)
        // B lane 先按重叠起点 seek 一次，交接再 seek 到最后混音对应的 B 源位置约 4s
        assertTrue(bSpec.demuxer.seekCalls.size >= 2)
        assertTrue(abs(bSpec.demuxer.seekCalls.last() - 4_000_000L) < 200_000L)
        val baseOverride = pump.consumePositionBaseOverrideUs()
        assertNotNull(baseOverride)
        assertTrue(abs((baseOverride!! + sink.positionUs()) - 4_000_000L) < 50_000L)
        pump.close()
        assertEquals(listOf(true, false), autoMixEvents)
    }

    @Test
    fun `自动过渡开关关闭时按原路自然推进不提前打开下一首`() = runTest {
        val planner = TransitionPlanner(OutputParametersLoader { OutputParameters(1f) })
        val core = PlaybackCore(planner)
        val sink = FakeSink()
        val aSpec = trackSpec()
        val bSpec = trackSpec()
        var aReadsWhenBOpened = -1
        val baseOpener = recordingOpener(mapOf("a" to aSpec, "b" to bSpec))
        val opener = TrackOpener { e ->
            if (e.mediaId == "b" && aReadsWhenBOpened < 0) aReadsWhenBOpened = aSpec.demuxer.readCount
            baseOpener.open(e)
        }
        var enabled = true
        val support = autoMixSupport(enabled = { enabled }, analysis = crossfadeAnalysis())
        val pump = PlaybackPump(core, opener, sink, this, autoMixSupport = support)
        core.load(this, listOf(entry("a"), entry("b")))
        enabled = false
        sink.positionUsValue = 25_950_000L

        var iterations = 0
        while (core.current?.mediaId != "b" && iterations < 2_000) {
            pump.pump()
            sink.positionUsValue += 20_000L
            iterations++
        }

        assertEquals("b", core.current?.mediaId)
        assertTrue(aReadsWhenBOpened >= PACKET_COUNT)
        assertEquals(2, sink.configures.size)
        assertTrue(supportRequests.isEmpty())
        pump.close()
    }

    @Test
    fun `重叠期间定位中止混音关闭临时 B 路并继续播放 A`() = runTest {
        val planner = TransitionPlanner(OutputParametersLoader { OutputParameters(1f) })
        val core = PlaybackCore(planner)
        val sink = FakeSink()
        val aSpec = trackSpec()
        val bSpec = trackSpec()
        val autoMixEvents = mutableListOf<Boolean>()
        val pump = PlaybackPump(
            core,
            recordingOpener(mapOf("a" to aSpec, "b" to bSpec)),
            sink,
            this,
            autoMixSupport = autoMixSupport(analysis = crossfadeAnalysis()),
            onAutoMixActiveChanged = { autoMixEvents += it },
        )
        core.load(this, listOf(entry("a"), entry("b")))
        sink.positionUsValue = 25_990_000L
        repeat(10) { pump.pump() }
        assertEquals("a", core.current?.mediaId)
        val bWritesBeforeAbort = bSpec.demuxer.readCount
        assertTrue(bWritesBeforeAbort > 0)

        assertTrue(pump.seekTo(12_000_000L))
        sink.positionUsValue = 12_000_000L
        assertEquals(PumpResult.PROGRESS, pump.pump())
        assertEquals("a", core.current?.mediaId)
        assertTrue(bSpec.demuxer.closeCount > 0)
        assertEquals(1, sink.flushCount)
        pump.close()
        assertEquals(listOf(true, false), autoMixEvents)
    }

    @Test
    fun `路由不允许自动过渡时不混音并走自然接续`() = runTest {
        val planner = TransitionPlanner(OutputParametersLoader { OutputParameters(1f) })
        val core = PlaybackCore(planner)
        val sink = FakeSink()
        val aSpec = trackSpec()
        val bSpec = trackSpec()
        var aReadsWhenBOpened = -1
        val baseOpener = recordingOpener(mapOf("a" to aSpec, "b" to bSpec))
        val opener = TrackOpener { e ->
            if (e.mediaId == "b" && aReadsWhenBOpened < 0) aReadsWhenBOpened = aSpec.demuxer.readCount
            baseOpener.open(e)
        }
        val pump = PlaybackPump(
            core,
            opener,
            sink,
            this,
            autoMixSupport = autoMixSupport(routeAllowed = { false }, analysis = crossfadeAnalysis()),
        )
        core.load(this, listOf(entry("a"), entry("b")))
        sink.positionUsValue = 25_950_000L

        var iterations = 0
        while (core.current?.mediaId != "b" && iterations < 2_000) {
            pump.pump()
            sink.positionUsValue += 20_000L
            iterations++
        }

        assertEquals("b", core.current?.mediaId)
        assertTrue(aReadsWhenBOpened >= PACKET_COUNT)
        assertEquals(2, sink.configures.size)
        pump.close()
    }

    @Test
    fun `AB 采样率不一致时放弃重叠并在 A 自然播完后换曲`() = runTest {
        val planner = TransitionPlanner(OutputParametersLoader { OutputParameters(1f) })
        val core = PlaybackCore(planner)
        val sink = FakeSink()
        val aSpec = trackSpec(sampleRate = 8_000)
        val bSpec = trackSpec(sampleRate = 16_000)
        val baseOpener = recordingOpener(mapOf("a" to aSpec, "b" to bSpec))
        val bOpenCount = intArrayOf(0)
        val opener = TrackOpener { e ->
            if (e.mediaId == "b") bOpenCount[0]++
            baseOpener.open(e)
        }
        val pump = PlaybackPump(
            core,
            opener,
            sink,
            this,
            autoMixSupport = autoMixSupport(analysis = crossfadeAnalysis()),
        )
        core.load(this, listOf(entry("a"), entry("b")))
        sink.positionUsValue = 25_950_000L

        var iterations = 0
        while (core.current?.mediaId != "b" && iterations < 2_000) {
            pump.pump()
            sink.positionUsValue += 20_000L
            iterations++
        }

        assertEquals("b", core.current?.mediaId)
        assertEquals(2, sink.configures.size)
        assertTrue(bOpenCount[0] >= 2)
        pump.close()
    }

    private val supportRequests = mutableListOf<Pair<String, String>>()

    private fun autoMixSupport(
        enabled: () -> Boolean = { true },
        routeAllowed: () -> Boolean = { true },
        analysis: AutoMixPairAnalysis,
    ): AutoMixSupport {
        val analyzer = object : com.yichao.evilgodxu.core.audio.automix.AutoMixAnalyzer {
            override fun request(
                a: TimelineEntry,
                b: TimelineEntry,
                durationAUs: Long,
                enabled: Boolean,
            ) {
                if (enabled) supportRequests += a.mediaId to b.mediaId
            }

            override fun peek(a: TimelineEntry, b: TimelineEntry): AutoMixPairAnalysis = analysis

            override fun close() = Unit
        }
        return AutoMixSupport(
            analyzer = analyzer,
            enabled = enabled,
            pairAllowed = { a, b -> a.entryKey != b.entryKey },
            routeAllowed = routeAllowed,
        )
    }

    @Test
    fun `人声交接重叠越过 A 静音边界裁切仍能完成交接`() = runTest {
        val planner = TransitionPlanner(OutputParametersLoader { entry ->
            OutputParameters(if (entry.mediaId == "a") 0.8f else 0.5f)
        })
        val core = PlaybackCore(planner)
        val sink = FakeSink()
        val aSpec = trackSpec(sampleRate = 8_000)
        val bSpec = trackSpec(sampleRate = 8_000)
        val openedKeys = mutableListOf<String?>()
        val autoMixEvents = mutableListOf<Boolean>()
        val baseA = segmentFeatures(durationUs = 30_000_000L)
        val baseB = segmentFeatures(durationUs = 30_000_000L)
        // A 尾段后 4s 为低能量混响尾，末句在 25.7s 结束；B 人声在 0.15s 开口
        // 人声交接重叠会延伸到 25.7s + 3.8s = 29.5s，远超 26s 的 -45dB 静音边界
        val analysis = AutoMixPairAnalysis(
            outgoingTail = baseA.copy(trailingSilenceUs = 4_000_000L, lastPhraseEndUs = 25_700_000L),
            incomingHead = baseB.copy(firstVocalOnsetUs = 150_000L, firstVocalCueConfidence = 0.8f),
            incomingDurationUs = 30_000_000L,
            incomingGain = 0.5f,
        )
        val pump = PlaybackPump(
            core = core,
            opener = recordingOpener(mapOf("a" to aSpec, "b" to bSpec)),
            sink = sink,
            scope = this,
            onTrackOpened = { openedKeys += it?.mediaIdKey() },
            autoMixSupport = autoMixSupport(analysis = analysis),
            onAutoMixActiveChanged = { autoMixEvents += it },
        )
        core.load(this, listOf(entry("a"), entry("b")))
        // 先在预分析窗口内算出并缓存过渡计划（重叠起点约 25.55s），再推进 sink 时钟到切点触发重叠
        sink.positionUsValue = 8_000_000L
        pump.pump()
        pump.pump()
        sink.positionUsValue = 25_500_000L

        var iterations = 0
        while (core.current?.mediaId != "b" && iterations < 2_000) {
            pump.pump()
            sink.positionUsValue += 20_000L
            iterations++
        }

        assertEquals("b", core.current?.mediaId)
        assertEquals(0, sink.flushCount)
        assertEquals(listOf("a", "b"), openedKeys)
        assertEquals(listOf(true, false), autoMixEvents)
        assertTrue(bSpec.demuxer.seekCalls.isNotEmpty())
        assertTrue(abs(bSpec.demuxer.seekCalls.last() - 3_950_000L) < 300_000L)
        pump.close()
    }

    @Test
    fun `人声交接重叠略过 A 文件末尾仍由补零完成交接`() = runTest {
        val planner = TransitionPlanner(OutputParametersLoader { entry ->
            OutputParameters(if (entry.mediaId == "a") 0.8f else 0.5f)
        })
        val core = PlaybackCore(planner)
        val sink = FakeSink()
        val aSpec = trackSpec(sampleRate = 8_000)
        val bSpec = trackSpec(sampleRate = 8_000)
        val openedKeys = mutableListOf<String?>()
        val autoMixEvents = mutableListOf<Boolean>()
        val baseA = segmentFeatures(durationUs = 30_000_000L)
        val baseB = segmentFeatures(durationUs = 30_000_000L)
        // A 末句 28.8s 唱完、文件 30s 结束；重叠计划 2.2s 会延伸到约 30.85s 越过文件末尾
        val analysis = AutoMixPairAnalysis(
            outgoingTail = baseA.copy(trailingSilenceUs = 600_000L, lastPhraseEndUs = 28_800_000L),
            incomingHead = baseB.copy(firstVocalOnsetUs = 150_000L, firstVocalCueConfidence = 0.8f),
            incomingDurationUs = 30_000_000L,
            incomingGain = 0.5f,
        )
        val pump = PlaybackPump(
            core = core,
            opener = recordingOpener(mapOf("a" to aSpec, "b" to bSpec)),
            sink = sink,
            scope = this,
            onTrackOpened = { openedKeys += it?.mediaIdKey() },
            autoMixSupport = autoMixSupport(analysis = analysis),
            onAutoMixActiveChanged = { autoMixEvents += it },
        )
        core.load(this, listOf(entry("a"), entry("b")))
        sink.positionUsValue = 8_000_000L
        pump.pump()
        pump.pump()
        sink.positionUsValue = 28_600_000L

        var iterations = 0
        while (core.current?.mediaId != "b" && iterations < 2_000) {
            pump.pump()
            sink.positionUsValue += 20_000L
            iterations++
        }

        assertEquals("b", core.current?.mediaId)
        assertEquals(0, sink.flushCount)
        assertEquals(listOf("a", "b"), openedKeys)
        assertEquals(listOf(true, false), autoMixEvents)
        assertTrue(bSpec.demuxer.seekCalls.isNotEmpty())
        assertTrue(abs(bSpec.demuxer.seekCalls.last() - 2_200_000L) < 300_000L)
        pump.close()
    }

    @Test
    fun `界面预览提前给出 B 不推进时间线且中止撤销而交接保留`() = runTest {
        suspend fun runOnce(abortBeforeHandoff: Boolean): Pair<List<String?>, String?> {
            val core = PlaybackCore(TransitionPlanner(OutputParametersLoader { OutputParameters(1f) }))
            val sink = FakeSink()
            val previewEvents = mutableListOf<String?>()
            val pump = PlaybackPump(
                core = core,
                opener = recordingOpener(mapOf("a" to trackSpec(sampleRate = 8_000), "b" to trackSpec(sampleRate = 8_000))),
                sink = sink,
                scope = this@runTest,
                autoMixSupport = autoMixSupport(analysis = crossfadeAnalysis()),
                onAutoMixPreviewChanged = { previewEvents += it?.mediaId },
            )
            core.load(this@runTest, listOf(entry("a"), entry("b")))
            sink.positionUsValue = 25_990_000L
            var iterations = 0
            while (previewEvents.isEmpty() && iterations < 2_000) {
                pump.pump()
                sink.positionUsValue += 20_000L
                iterations++
            }
            assertEquals(listOf("b"), previewEvents)
            // 预览发出时底层时间线仍在 A
            assertEquals("a", core.current?.mediaId)
            if (abortBeforeHandoff) {
                pump.seekTo(12_000_000L)
            } else {
                while (core.current?.mediaId != "b" && iterations < 4_000) {
                    pump.pump()
                    sink.positionUsValue += 20_000L
                    iterations++
                }
            }
            val current = core.current?.mediaId
            pump.close()
            return previewEvents to current
        }

        val aborted = runOnce(abortBeforeHandoff = true)
        assertEquals(listOf("b", null), aborted.first)
        assertEquals("a", aborted.second)

        val handedOff = runOnce(abortBeforeHandoff = false)
        assertEquals(listOf("b"), handedOff.first)
        assertEquals("b", handedOff.second)
    }

    @Test
    fun `混音提示在切点前约两秒点亮且预览位置只读可随后续位置推进`() = runTest {
        val core = PlaybackCore(TransitionPlanner(OutputParametersLoader { OutputParameters(1f) }))
        val sink = FakeSink()
        val hintEvents = mutableListOf<Boolean>()
        var hintPositionUs = 0L
        var previewPositionUs = 0L
        val pump = PlaybackPump(
            core = core,
            opener = recordingOpener(mapOf("a" to trackSpec(sampleRate = 8_000), "b" to trackSpec(sampleRate = 8_000))),
            sink = sink,
            scope = this,
            autoMixSupport = autoMixSupport(analysis = crossfadeAnalysis()),
            onAutoMixPreviewChanged = { entry ->
                if (entry != null && previewPositionUs == 0L) previewPositionUs = sink.positionUsValue
            },
            onAutoMixHintChanged = { active ->
                hintEvents += active
                if (active && hintPositionUs == 0L) hintPositionUs = sink.positionUsValue
            },
        )
        core.load(this, listOf(entry("a"), entry("b")))
        sink.positionUsValue = 23_000_000L
        var iterations = 0
        while (previewPositionUs == 0L && iterations < 2_000) {
            pump.pump()
            sink.positionUsValue += 20_000L
            iterations++
        }

        assertEquals(true, hintEvents.firstOrNull())
        assertTrue(hintPositionUs > 0L)
        // 提示比重叠建立早约 2s，且提示建立后一直持续到混音开始
        assertTrue(previewPositionUs - hintPositionUs in 1_000_000L..2_500_000L)
        assertEquals(hintEvents.last(), true)
        assertEquals("a", core.current?.mediaId)
        assertTrue(pump.overlapPreviewPositionMs() != null)

        // 接缝后继续推进播放头，预览位置随之单调增长而不改引擎当前项
        val posBefore = pump.overlapPreviewPositionMs() ?: 0L
        sink.positionUsValue += 600_000L
        pump.pump()
        val posAfter = pump.overlapPreviewPositionMs() ?: 0L
        assertTrue(posAfter >= posBefore + 500L)

        pump.seekTo(12_000_000L)
        assertNull(pump.overlapPreviewPositionMs())
        assertEquals(false, hintEvents.last())
        pump.close()
    }

    @Test
    fun `输出规格不一致的相邻对子不点亮混音提示且只在曲末淡出一次后自然换曲`() = runTest {
        val core = PlaybackCore(TransitionPlanner(OutputParametersLoader { OutputParameters(1f) }))
        val sink = FakeSink()
        val hintEvents = mutableListOf<Boolean>()
        val base = crossfadeAnalysis()
        val unsupported = AutoMixPairAnalysis(
            outgoingTail = base.outgoingTail,
            incomingHead = base.incomingHead,
            incomingDurationUs = base.incomingDurationUs,
            incomingGain = base.incomingGain,
            overlapSupported = false,
            overlapUnsupportedReason = "输出规格不一致（A 48000Hz/2ch，B 44100Hz/2ch）",
        )
        val pump = PlaybackPump(
            core = core,
            opener = recordingOpener(mapOf("a" to trackSpec(sampleRate = 8_000), "b" to trackSpec(sampleRate = 8_000))),
            sink = sink,
            scope = this,
            autoMixSupport = autoMixSupport(analysis = unsupported),
            onAutoMixHintChanged = { active -> hintEvents += active },
        )
        core.load(this, listOf(entry("a"), entry("b")))
        sink.positionUsValue = 23_000_000L

        var iterations = 0
        while (core.current?.mediaId != "b" && iterations < 2_000) {
            pump.pump()
            sink.positionUsValue += 20_000L
            iterations++
        }

        assertEquals("b", core.current?.mediaId)
        assertTrue(hintEvents.none { it })
        assertEquals(1, sink.fadeOuts.size)
        assertTrue(sink.fadeOuts.single() in 400..1_500)
        assertEquals(2, sink.configures.size)
        pump.close()
    }

    private fun crossfadeAnalysis(): AutoMixPairAnalysis {
        val aFeatures = segmentFeatures(durationUs = 30_000_000L)
        val bFeatures = segmentFeatures(durationUs = 30_000_000L)
        // 构造约 26.0s 起、长 4.0s 的人声交接：A 末句 26.2s 唱完，B 气口 0.2s（人声起点 0.2s），
        // 接缝约 26.0s、B 播后源落点约 4.0s，供泵层路由与回退测试复用。
        return AutoMixPairAnalysis(
            outgoingTail = aFeatures.copy(trailingSilenceUs = 1_000_000L, lastPhraseEndUs = 26_200_000L),
            incomingHead = bFeatures.copy(firstVocalOnsetUs = 200_000L, firstVocalCueConfidence = 0.9f),
            incomingDurationUs = 30_000_000L,
            incomingGain = 0.5f,
        )
    }

    private fun segmentFeatures(durationUs: Long) = AutoMixSegmentFeatures(
        startUs = 0L,
        segmentDurationUs = durationUs,
        leadingSilenceUs = 0L,
        trailingSilenceUs = 0L,
        tempoBpm = 0f,
        tempoConfidence = 0f,
        beatPeriodUs = 0L,
        beatOffsetUs = 0L,
        barOffsetUs = 0L,
        key = null,
        chroma = FloatArray(12),
        featureStepUs = 50_000L,
        rmsDb = FloatArray((durationUs / 50_000L).toInt()) { -18f },
        bassRatio = FloatArray((durationUs / 50_000L).toInt()) { 0.2f },
        midRatio = FloatArray((durationUs / 50_000L).toInt()) { 0.5f },
    )

    private class TrackSpec(
        val demuxer: FakeDemuxer,
        val channelCount: Int,
        val sampleRate: Int,
        val framesPerPacket: Int,
    )

    private fun trackSpec(channelCount: Int = 2, sampleRate: Int = 8_000): TrackSpec {
        val durationUs = PACKET_COUNT * PACKET_DURATION_US
        val info = AudioStreamInfo(
            format = PcmStreamFormat(PcmSampleFormat.Signed16, sampleRate, channelCount),
            dataStartOffset = 0L,
            dataLengthBytes = 0L,
            durationUs = durationUs,
            encoderDelaySamples = 0,
            encoderPaddingSamples = 0,
        )
        return TrackSpec(
            demuxer = FakeDemuxer(info, durationUs, PACKET_COUNT, PACKET_DURATION_US),
            channelCount = channelCount,
            sampleRate = sampleRate,
            framesPerPacket = (PACKET_DURATION_US * sampleRate / 1_000_000L).toInt(),
        )
    }

    private fun recordingOpener(specs: Map<String, TrackSpec>): TrackOpener = TrackOpener { entry ->
        val spec = specs.getValue(entry.mediaId)
        val channelCount = spec.channelCount
        val sampleRate = spec.sampleRate
        val framesPerPacket = spec.framesPerPacket
        OpenedTrack(
            demuxer = spec.demuxer,
            decoder = FakePcmDecoder(channelCount, sampleRate, framesPerPacket),
            outputEncoding = PcmEncoding.INT16,
            packetCapacity = 64,
            decoderFactory = {
                DecoderAssembly(FakePcmDecoder(channelCount, sampleRate, framesPerPacket), PcmEncoding.INT16)
            },
        )
    }

    private class FakeDemuxer(
        override val info: AudioStreamInfo,
        private val totalDurationUs: Long,
        private val packetCount: Int,
        private val packetDurationUs: Long,
    ) : AudioDemuxer {
        override val seekIndex: SeekIndex = UnseekableIndex(0L)
        var readCount = 0
            private set
        var closeCount = 0
            private set
        val seekCalls = mutableListOf<Long>()

        override fun seek(timeUs: Long): SeekTarget {
            seekCalls += timeUs
            readCount = (timeUs.coerceAtLeast(0L) / packetDurationUs).toInt().coerceIn(0, packetCount)
            return SeekTarget(0L, timeUs, true)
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
            val header = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(index).array()
            packet.payload.put(header)
            packet.payload.flip()
            packet.timeUs = index * packetDurationUs
            packet.durationUs = packetDurationUs
            return DemuxRead.Packet
        }

        override fun close() {
            closeCount++
        }
    }

    /** 每个包输出固定幅度的连续 PCM，样本值随包序号变化以便区分来源与定位结果 */
    private class FakePcmDecoder(
        override val channelCount: Int,
        override val sampleRate: Int,
        private val framesPerPacket: Int,
    ) : InProcessDecoder {
        private var currentTag = 0
        private var pendingBytes = 0

        override val sampleCount: Int
            get() = framesPerPacket * channelCount

        override fun decode(data: ByteArray, length: Int) {
            currentTag = if (length >= 4) {
                (data[0].toInt() and 0xFF) or
                    ((data[1].toInt() and 0xFF) shl 8) or
                    ((data[2].toInt() and 0xFF) shl 16) or
                    ((data[3].toInt() and 0xFF) shl 24)
            } else {
                0
            }
            pendingBytes = framesPerPacket * channelCount * 2
        }

        override fun frameByteCount(encoding: PcmEncoding): Int = pendingBytes

        override fun writePcm(out: ByteBuffer, encoding: PcmEncoding): Int {
            val sampleValue = (200 + currentTag).coerceIn(0, Short.MAX_VALUE.toInt()).toShort()
            repeat(framesPerPacket) {
                repeat(channelCount) { out.putShort(sampleValue) }
            }
            pendingBytes = 0
            return framesPerPacket * channelCount * 2
        }

        override fun close() = Unit
    }

    private class FakeSink : PcmOutputSink {
        val configures = mutableListOf<Triple<Int, Int, PcmEncoding>>()
        val fadeOuts = mutableListOf<Int>()
        var flushCount = 0
            private set
        var positionUsValue = 0L

        override fun configure(sampleRate: Int, channelCount: Int, encoding: PcmEncoding) {
            configures += Triple(sampleRate, channelCount, encoding)
        }

        override fun beginFadeOut(durationMs: Int): Int {
            fadeOuts += durationMs
            return durationMs
        }

        override fun write(pcm: ByteBuffer, gain: Float): Int {
            val count = pcm.remaining()
            pcm.position(pcm.limit())
            return count
        }

        override fun positionUs(): Long = positionUsValue

        override fun play() = Unit
        override fun pause() = Unit
        override fun flush() {
            flushCount++
        }

        override fun close() = Unit
    }

    private fun OpenedTrackSnapshot.mediaIdKey(): String = entryKey.substringBefore('|')

    private companion object {
        const val PACKET_DURATION_US = 100_000L
        const val PACKET_COUNT = 300
    }
}