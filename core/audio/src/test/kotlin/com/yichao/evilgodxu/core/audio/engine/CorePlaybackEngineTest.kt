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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 播放引擎：命令串行、起播暂停、写不进等待、定位、曲末暂停与错误回报 */
@OptIn(ExperimentalCoroutinesApi::class)
class CorePlaybackEngineTest {

    private fun entry(id: String) = TimelineEntry(mediaId = id, sourceKey = "file:///music/$id.flac")

    private fun entries(vararg ids: String) = ids.map { entry(it) }

    private fun plannerWith(vararg gains: Pair<String, Float>): TransitionPlanner {
        val table = gains.toMap()
        return TransitionPlanner(OutputParametersLoader { OutputParameters(table.getValue(it.mediaId)) })
    }

    private class Harness(
        val core: PlaybackCore,
        val engine: CorePlaybackEngine,
        val sink: FakeSink,
        val events: EventLog,
        val opens: MutableMap<String, Int>,
    )

    private suspend fun kotlinx.coroutines.test.TestScope.harness(
        sink: FakeSink = FakeSink(),
        vararg tracks: Pair<String, TrackModel>,
        fadeEnabled: Boolean = false,
    ): Harness {
        val table = tracks.toMap()
        val opens = mutableMapOf<String, Int>()
        val core = PlaybackCore(TransitionPlanner(OutputParametersLoader { OutputParameters(gainOf(it.mediaId, table)) }))
        val opener = TrackOpener { item ->
            val model = table.getValue(item.mediaId)
            opens[item.mediaId] = (opens[item.mediaId] ?: 0) + 1
            OpenedTrack(
                demuxer = FakeDemuxer(model),
                decoder = FakeDecoder(model.pcmSize),
                outputEncoding = PcmEncoding.INT16,
                packetCapacity = 64,
                decoderFactory = { DecoderAssembly(FakeDecoder(model.pcmSize), PcmEncoding.INT16) },
            )
        }
        val events = EventLog()
        val engine = CorePlaybackEngine(core, opener, sink, backgroundScope, fadeEnabled = { fadeEnabled })
        engine.addListener(events)
        return Harness(core, engine, sink, events, opens)
    }

    private fun gainOf(id: String, table: Map<String, TrackModel>): Float = table.getValue(id).gain

    private class TrackModel(
        val packetCount: Int = 1,
        val gain: Float = 1f,
        val packetTimesUs: List<Long>? = null,
        val packetDurationsUs: List<Long>? = null,
        val seekToPacket: (Long) -> Int = { 0 },
        val pcmSize: Int = 4,
    )

    @Test
    fun `起播回报缓冲就绪并在写出端排空后结束`() = runTest {
        val sink = FakeSink().apply { pendingPolls = 2 }
        val harness = harness(sink, "a" to TrackModel(packetCount = 2, gain = 0.5f))
        val core = harness.core
        val engine = harness.engine
        val events = harness.events

        assertTrue(engine.load(entries("a")))
        assertEquals(listOf(CoreEngineState.BUFFERING), events.states)

        engine.play()
        assertEquals(listOf(CoreEngineState.BUFFERING, CoreEngineState.READY), events.states)
        assertTrue(events.playWhenReady.any { it.first && it.second == PlayWhenReadyReason.USER })
        assertEquals(1, sink.endOfStreamMarks)
        assertEquals(2, sink.writes.size)
        assertTrue("尚在排空，未到结束态", CoreEngineState.ENDED !in events.states)

        advanceTimeBy(20)
        assertEquals("排空轮询期间每轮都续送收尾", 3, sink.endOfStreamMarks)
        assertEquals(CoreEngineState.ENDED, events.states.last())
        assertEquals(false to PlayWhenReadyReason.END_OF_MEDIA_ITEM, events.playWhenReady.last())
        assertEquals("a", core.current?.mediaId)
    }

    @Test
    fun `收尾时写出端异常按失败处理且循环仍可继续使用`() = runTest {
        val sink = FakeSink().apply { markFailure = IllegalStateException("设备已断开") }
        val harness = harness(sink, "a" to TrackModel(packetCount = 1))
        val engine = harness.engine

        assertTrue(engine.load(entries("a")))
        engine.play()
        advanceTimeBy(20)
        assertEquals(CoreEngineState.IDLE, harness.events.states.last())
        assertTrue(harness.events.errors.any { it is IllegalStateException })

        sink.markFailure = null
        assertTrue(engine.load(entries("a")))
        engine.play()
        advanceTimeBy(20)
        assertEquals(CoreEngineState.ENDED, harness.events.states.last())
    }

    @Test
    fun `暂停后不再出块恢复后继续拉取`() = runTest {
        val sink = FakeSink()
        val harness = harness(sink, "a" to TrackModel(packetCount = 3))
        val engine = harness.engine

        assertTrue(engine.load(entries("a")))
        sink.blocked = true
        engine.play()
        advanceTimeBy(10)
        assertTrue(sink.writes.isEmpty())
        assertEquals(listOf(CoreEngineState.BUFFERING), harness.events.states)

        engine.pause()
        assertFalse(harness.events.playWhenReady.last().first)
        assertEquals(1, sink.pauseCount)
        sink.blocked = false
        advanceTimeBy(50)
        assertTrue("暂停期间不写块", sink.writes.isEmpty())

        engine.play()
        assertEquals(3, sink.writes.size)
        assertEquals(CoreEngineState.ENDED, harness.events.states.last())
        assertTrue(sink.playCount >= 2)
    }

    @Test
    fun `淡入淡出开启时暂停先等淡出走完恢复时重新武装淡入`() = runTest {
        val sink = FakeSink().apply { fadeOutMs = 150; blockAfterWrites = 1 }
        val harness = harness(sink, "a" to TrackModel(packetCount = 3), fadeEnabled = true)
        val engine = harness.engine
        assertTrue(engine.load(entries("a")))
        engine.play()
        advanceTimeBy(5)
        assertEquals("新轨起播武装淡入", PlaybackFade.IN_MS, sink.fadeInCalls.first())
        assertTrue(sink.fadeInCalls.isNotEmpty())

        val pausing = launch { engine.pause() }
        runCurrent()
        assertEquals(1, sink.fadeOutCalls)
        assertEquals("淡出未走完不落暂停", 0, sink.pauseCount)
        advanceTimeBy(PlaybackFade.OUT_MS + 20L)
        assertEquals("等斜坡走完才停轨", 1, sink.pauseCount)
        pausing.join()
        assertFalse(harness.events.playWhenReady.last().first)

        sink.blockAfterWrites = null
        val armsBeforeResume = sink.fadeInCalls.size
        engine.play()
        assertTrue("恢复起播再武装淡入", sink.fadeInCalls.size > armsBeforeResume)
        advanceTimeBy(20)
    }

    @Test
    fun `淡入淡出开启时手动切歌先淡出再冲刷换项`() = runTest {
        val sink = FakeSink().apply { fadeOutMs = 150; blockAfterWrites = 1 }
        val harness = harness(
            sink,
            "a" to TrackModel(packetCount = 3),
            "b" to TrackModel(packetCount = 1),
            fadeEnabled = true,
        )
        val engine = harness.engine
        assertTrue(engine.load(entries("a", "b")))
        engine.play()
        advanceTimeBy(5)
        val flushesBefore = sink.flushCount

        val skipping = launch { engine.skipNext() }
        runCurrent()
        assertEquals(1, sink.fadeOutCalls)
        assertEquals("淡出未走完不冲刷旧曲", flushesBefore, sink.flushCount)
        advanceTimeBy(PlaybackFade.OUT_MS + 20L)
        skipping.join()
        assertEquals("淡走后冲刷并换项", flushesBefore + 1, sink.flushCount)
        assertEquals(1, engine.currentIndex)
    }

    @Test
    fun `关闭淡入淡出时暂停与切歌立即执行`() = runTest {
        val sink = FakeSink().apply { fadeOutMs = 150; blockAfterWrites = 1 }
        val harness = harness(sink, "a" to TrackModel(packetCount = 3), fadeEnabled = false)
        val engine = harness.engine
        assertTrue(engine.load(entries("a")))
        engine.play()
        advanceTimeBy(5)

        engine.pause()
        assertEquals("未等待淡出即停", 1, sink.pauseCount)
        assertEquals(0, sink.fadeOutCalls)
        assertTrue(sink.fadeInCalls.isEmpty())
    }

    @Test
    fun `写出端写不进时短暂让出可写后继续`() = runTest {
        val sink = FakeSink()
        val harness = harness(sink, "a" to TrackModel(packetCount = 2))
        val engine = harness.engine
        assertTrue(engine.load(entries("a")))
        sink.blocked = true
        engine.play()
        advanceTimeBy(10)
        assertTrue(sink.writes.isEmpty())
        assertEquals(CoreEngineState.BUFFERING, harness.events.states.last())

        sink.blocked = false
        advanceTimeBy(2)
        assertEquals(2, sink.writes.size)
        assertEquals(CoreEngineState.ENDED, harness.events.states.last())
    }

    @Test
    fun `定位冲刷写出端并从落点续写`() = runTest {
        val sink = FakeSink().apply { blockAfterWrites = 1 }
        val harness = harness(
            sink,
            "a" to TrackModel(packetCount = 3, packetTimesUs = listOf(0L, 100_000L, 200_000L), seekToPacket = { 2 }),
        )
        val engine = harness.engine
        assertTrue(engine.load(entries("a")))
        engine.play()
        advanceTimeBy(5)
        assertEquals(1, sink.writes.size)
        assertEquals(listOf(1, 1, 1, 1), sink.writes.single().bytes.map { it.toInt() })

        val flushesBeforeSeek = sink.flushCount
        assertTrue(engine.seekTo(150_000L))
        assertEquals("定位再冲刷一次", flushesBeforeSeek + 1, sink.flushCount)
        assertEquals(CoreEngineState.BUFFERING, harness.events.states.last())
        sink.blockAfterWrites = null
        advanceTimeBy(5)

        val written = sink.writes.last().bytes.map { it.toInt() }
        assertEquals("从第 3 包续写", listOf(3, 3, 3, 3), written)
        assertEquals(CoreEngineState.ENDED, harness.events.states.last())
    }

    @Test
    fun `曲末暂停停在当前项再次起播才推进下一项`() = runTest {
        val sink = FakeSink()
        val harness = harness(sink, "a" to TrackModel(gain = 0.5f), "b" to TrackModel(gain = 2f))
        val engine = harness.engine

        assertTrue(engine.load(entries("a", "b")))
        engine.setHoldAtItemEnd(true)
        runCurrent()
        engine.play()
        advanceUntilIdle()
        assertEquals(0, engine.currentIndex)
        assertEquals("b 未打开", null, harness.opens["b"])
        assertEquals(listOf(0.5f), sink.writes.map { it.gain })
        assertEquals(CoreEngineState.READY, harness.events.states.last())
        assertEquals(false to PlayWhenReadyReason.END_OF_MEDIA_ITEM, harness.events.playWhenReady.last())

        engine.setHoldAtItemEnd(false)
        runCurrent()
        engine.play()
        advanceUntilIdle()
        assertEquals(1, engine.currentIndex)
        assertEquals(listOf(0.5f, 2f), sink.writes.map { it.gain })
        assertEquals(CoreEngineState.ENDED, harness.events.states.last())
        assertEquals(listOf(0, 1), harness.events.entries.map { it.first })
    }

    @Test
    fun `手动切歌换项重新配置写出端并按新曲增益出块`() = runTest {
        val sink = FakeSink().apply { blockAfterWrites = 1 }
        val harness = harness(sink, "a" to TrackModel(packetCount = 2, gain = 0.5f), "b" to TrackModel(gain = 2f))
        val engine = harness.engine
        assertTrue(engine.load(entries("a", "b")))
        engine.play()
        advanceTimeBy(5)
        assertEquals(listOf(0.5f), sink.writes.map { it.gain })
        assertEquals(1, sink.configures.size)

        assertTrue(engine.skipNext())
        sink.blockAfterWrites = null
        advanceTimeBy(10)
        assertEquals(1, engine.currentIndex)
        assertEquals(listOf(0.5f, 2f), sink.writes.map { it.gain })
        assertEquals("换项重新配置写出端", 2, sink.configures.size)
        assertEquals(listOf(0, 1), harness.events.entries.map { it.first })
    }

    @Test
    fun `暂停后手动切歌冲刷旧输出并只写出新曲`() = runTest {
        val sink = FakeSink().apply { blockAfterWrites = 1 }
        val harness = harness(sink, "a" to TrackModel(packetCount = 2, gain = 0.5f), "b" to TrackModel(gain = 2f))
        val engine = harness.engine
        assertTrue(engine.load(entries("a", "b")))
        engine.play()
        advanceTimeBy(5)
        assertEquals(listOf(0.5f), sink.writes.map { it.gain })

        engine.pause()
        assertEquals(1, sink.pauseCount)
        val flushesBeforeSelect = sink.flushCount
        assertTrue(engine.select(1))
        assertEquals("切歌即冲掉旧缓冲，恢复播放不得带出上一曲尾音", flushesBeforeSelect + 1, sink.flushCount)
        assertEquals("暂停态切歌不发起播放", 1, sink.playCount)

        sink.blockAfterWrites = null
        engine.play()
        advanceTimeBy(10)
        assertEquals(listOf(0.5f, 2f), sink.writes.map { it.gain })
        assertEquals("新条目重新配置写出端", 2, sink.configures.size)
        assertEquals(CoreEngineState.ENDED, harness.events.states.last())
    }

    @Test
    fun `打开条目失败回报错误并回到空闲`() = runTest {
        val core = PlaybackCore(plannerWith("bad" to 1f))
        val sink = FakeSink()
        val events = EventLog()
        val failure = IllegalStateException("打开失败")
        val opener = TrackOpener { throw failure }
        val engine = CorePlaybackEngine(core, opener, sink, backgroundScope)
        engine.addListener(events)
        assertTrue(engine.load(entries("bad")))
        engine.play()
        advanceUntilIdle()
        assertEquals(listOf(failure), events.errors)
        assertEquals(CoreEngineState.IDLE, events.states.last())
        assertEquals(false to PlayWhenReadyReason.OTHER, events.playWhenReady.last())
    }

    @Test
    fun `定位时重开条目失败回报错误且不向调用方抛出`() = runTest {
        val failure = java.io.FileNotFoundException("No item at content://media/external/downloads/1")
        val opener = TrackOpener { entry ->
            if (entry.mediaId == "bad") throw failure
            val model = TrackModel()
            OpenedTrack(
                demuxer = FakeDemuxer(model),
                decoder = FakeDecoder(model.pcmSize),
                outputEncoding = PcmEncoding.INT16,
                packetCapacity = 64,
                decoderFactory = { DecoderAssembly(FakeDecoder(model.pcmSize), PcmEncoding.INT16) },
            )
        }
        val core = PlaybackCore(plannerWith("ok" to 1f, "bad" to 1f))
        val events = EventLog()
        val engine = CorePlaybackEngine(core, opener, FakeSink(), backgroundScope)
        engine.addListener(events)

        assertTrue(engine.load(entries("ok", "bad")))
        assertTrue(engine.select(1))
        assertFalse(engine.seekTo(0L))
        assertEquals(listOf(failure), events.errors)
        assertEquals(CoreEngineState.IDLE, events.states.last())
        assertFalse(engine.isPlayWhenReady)
    }

    @Test
    fun `替换当前项音源后重开条目并回报新来源`() = runTest {
        val sink = FakeSink().apply { blockAfterWrites = 1 }
        val table = mapOf("a" to TrackModel(packetCount = 3, gain = 0.5f))
        val core = PlaybackCore(TransitionPlanner(OutputParametersLoader { OutputParameters(gainOf(it.mediaId, table)) }))
        val opens = mutableListOf<String>()
        val opener = TrackOpener { item ->
            opens += item.entryKey
            val model = table.getValue(item.mediaId)
            OpenedTrack(
                demuxer = FakeDemuxer(model),
                decoder = FakeDecoder(model.pcmSize),
                outputEncoding = PcmEncoding.INT16,
                packetCapacity = 64,
                decoderFactory = { DecoderAssembly(FakeDecoder(model.pcmSize), PcmEncoding.INT16) },
            )
        }
        val events = EventLog()
        val opened = mutableListOf<OpenedTrackSnapshot>()
        val engine = CorePlaybackEngine(
            core,
            opener,
            sink,
            backgroundScope,
            trackOpenedListener = { snapshot -> if (snapshot != null) opened += snapshot },
        )
        engine.addListener(events)

        assertTrue(engine.load(listOf(entry("a"))))
        engine.play()
        advanceTimeBy(5)
        assertEquals(1, opens.size)

        val upgraded = TimelineEntry(mediaId = "a", sourceKey = "file:///music/a-lossless.flac")
        assertTrue(engine.replaceEntries(listOf(upgraded)))
        advanceTimeBy(10)

        assertEquals(upgraded.entryKey, opens.last())
        assertEquals(upgraded, events.entries.last().second)
        assertEquals(upgraded.entryKey, opened.last().entryKey)
    }

    @Test
    fun `替换队列当前项未变时继续播放不重新配置`() = runTest {
        val sink = FakeSink().apply { blockAfterWrites = 1 }
        val harness = harness(sink, "a" to TrackModel(packetCount = 3, gain = 0.5f), "x" to TrackModel(gain = 0.25f))
        val engine = harness.engine
        assertTrue(engine.load(entries("a")))
        engine.play()
        advanceTimeBy(5)
        assertEquals(1, sink.configures.size)

        assertTrue(engine.replaceEntries(listOf(entry("a"), entry("x"))))
        assertEquals("同一项不重配写出端", 1, sink.configures.size)
        sink.blockAfterWrites = null
        advanceTimeBy(10)
        assertEquals("a 剩下两包继续写出后接 x", 4, sink.writes.size)
        assertEquals(listOf(0.5f, 0.5f, 0.5f, 0.25f), sink.writes.map { it.gain })
        assertEquals(CoreEngineState.ENDED, harness.events.states.last())
    }

    @Test
    fun `外部唤醒让等待可写的循环立刻恢复出块`() = runTest {
        val sink = FakeSink()
        val harness = harness(sink, "a" to TrackModel(packetCount = 2))
        val engine = harness.engine
        assertTrue(engine.load(entries("a")))
        sink.blocked = true
        engine.play()
        advanceTimeBy(1)
        assertTrue(sink.writes.isEmpty())

        sink.blocked = false
        engine.wake()
        runCurrent()
        assertEquals(2, sink.writes.size)
    }

    @Test
    fun `换路后按需重定位回换路前位置并从落点续写`() = runTest {
        val sink = FakeReroutableSink().apply {
            blockAfterWrites = 1
            positionUsValue = 150_000L
            switchRoute = true
        }
        val harness = harness(
            sink,
            "a" to TrackModel(
                packetCount = 3,
                packetTimesUs = listOf(0L, 100_000L, 200_000L),
                seekToPacket = { 2 },
            ),
        )
        val engine = harness.engine
        assertTrue(engine.load(entries("a")))
        engine.play()
        advanceTimeBy(5)
        assertEquals(1, sink.writes.size)

        val flushesBeforeRoute = sink.flushCount
        assertTrue(engine.refreshOutputRoute(reseek = true))
        assertEquals("换路后重定位冲刷写出端", flushesBeforeRoute + 1, sink.flushCount)
        assertEquals(CoreEngineState.BUFFERING, harness.events.states.last())

        sink.blockAfterWrites = null
        advanceTimeBy(5)
        assertEquals("从落点对应的第 3 包续写", listOf(3, 3, 3, 3), sink.writes.last().bytes.map { it.toInt() })
    }

    @Test
    fun `接管独占在同一趟里取设备并换路回原位置`() = runTest {
        val sink = FakeReroutableSink().apply {
            blockAfterWrites = 1
            positionUsValue = 150_000L
            switchRoute = true
        }
        val harness = harness(
            sink,
            "a" to TrackModel(
                packetCount = 3,
                packetTimesUs = listOf(0L, 100_000L, 200_000L),
                seekToPacket = { 2 },
            ),
        )
        val engine = harness.engine
        assertTrue(engine.load(entries("a")))
        engine.play()
        advanceTimeBy(5)
        assertEquals(1, sink.writes.size)

        var claimed = false
        val flushesBeforeTakeover = sink.flushCount
        assertTrue(engine.takeoverExclusive({ claimed = true }, reseek = true))
        assertTrue(claimed)
        assertEquals("接管后重定位冲刷写出端", flushesBeforeTakeover + 1, sink.flushCount)
        assertEquals(CoreEngineState.BUFFERING, harness.events.states.last())

        sink.blockAfterWrites = null
        advanceTimeBy(5)
        assertEquals("从落点对应的第 3 包续写", listOf(3, 3, 3, 3), sink.writes.last().bytes.map { it.toInt() })
    }

    @Test
    fun `不可换路输出端接管仍取设备并返回 false`() = runTest {
        val sink = FakeSink()
        val engine = harness(sink, "a" to TrackModel(packetCount = 1)).engine

        var claimed = false
        assertFalse(engine.takeoverExclusive({ claimed = true }, reseek = true))
        assertTrue(claimed)
    }

    @Test
    fun `换路不要求重定位时不触碰播放位置`() = runTest {
        val sink = FakeReroutableSink().apply {
            blockAfterWrites = 1
            positionUsValue = 150_000L
            switchRoute = true
        }
        val harness = harness(sink, "a" to TrackModel(packetCount = 2))
        val engine = harness.engine
        assertTrue(engine.load(entries("a")))
        engine.play()
        advanceTimeBy(5)

        val flushesBeforeRoute = sink.flushCount
        assertTrue(engine.refreshOutputRoute(reseek = false))
        assertEquals("不重定位就不冲刷不 seek", flushesBeforeRoute, sink.flushCount)
    }

    @Test
    fun `换路拆流期间位置不归零且换路后保持换路前位置`() = runTest {
        val sink = FakeReroutableSink().apply {
            blockAfterWrites = 1
            positionUsValue = 150_000L
            switchRoute = true
        }
        val harness = harness(sink, "a" to TrackModel(packetCount = 3))
        val engine = harness.engine
        assertTrue(engine.load(entries("a")))
        engine.play()
        advanceTimeBy(5)
        assertEquals(1, sink.writes.size)

        var positionDuringSwitch = -1L
        sink.duringSwitch = {
            // 模拟拆掉旧输出后写出端位置归零的窗口
            sink.positionUsValue = 0L
            positionDuringSwitch = engine.positionUs()
        }
        assertTrue(engine.refreshOutputRoute(reseek = false))
        assertEquals("换路过程中仍报换路前位置", 150_000L, positionDuringSwitch)
        assertEquals("新输出从零计也不能把进度读回 0", 150_000L, engine.positionUs())
    }

    @Test
    fun `路线未变或输出端不可换路时返回 false`() = runTest {
        val sink = FakeReroutableSink()
        val harness = harness(sink, "a" to TrackModel(packetCount = 1))
        val engine = harness.engine
        assertTrue(engine.load(entries("a")))
        engine.play()
        advanceTimeBy(5)
        assertFalse(engine.refreshOutputRoute(reseek = true))

        val plainSink = FakeSink()
        val plain = harness(plainSink, "a" to TrackModel(packetCount = 1))
        assertTrue(plain.engine.load(entries("a")))
        assertFalse(plain.engine.refreshOutputRoute(reseek = true))
    }

    @Test
    fun `停止关闭当前条目并回到空闲`() = runTest {
        val sink = FakeSink().apply { blocked = true }
        val harness = harness(sink, "a" to TrackModel(packetCount = 2))
        val engine = harness.engine
        assertTrue(engine.load(entries("a")))
        engine.play()
        advanceTimeBy(5)
        engine.stop()
        assertEquals(CoreEngineState.IDLE, harness.events.states.last())
        assertEquals(1, sink.pauseCount)
        sink.blocked = false
        advanceTimeBy(50)
        assertTrue(sink.writes.isEmpty())
    }

    private class EventLog : CoreEngineListener {
        val states = mutableListOf<CoreEngineState>()
        val playWhenReady = mutableListOf<Pair<Boolean, PlayWhenReadyReason>>()
        val entries = mutableListOf<Pair<Int, TimelineEntry>>()
        val errors = mutableListOf<Throwable>()

        override fun onStateChanged(state: CoreEngineState) {
            states += state
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: PlayWhenReadyReason) {
            this.playWhenReady += playWhenReady to reason
        }

        override fun onCurrentEntryChanged(index: Int, entry: TimelineEntry, reason: EntryChangeReason) {
            entries += index to entry
        }

        override fun onError(error: Throwable) {
            errors += error
        }
    }

    private class FakeDemuxer(private val model: TrackModel) : AudioDemuxer {
        override val info = AudioStreamInfo(
            format = PcmStreamFormat(PcmSampleFormat.Signed16, 44_100, 2),
            dataStartOffset = 0L,
            dataLengthBytes = 0L,
            durationUs = null,
        )
        override val seekIndex: SeekIndex = UnseekableIndex(0L)
        private var readIndex = 0
        val seekCalls = mutableListOf<Long>()

        override fun seek(timeUs: Long): SeekTarget {
            seekCalls += timeUs
            readIndex = model.seekToPacket(timeUs)
            return SeekTarget(0L, 0L, true)
        }

        override fun read(packet: PacketBuffer): DemuxRead {
            val index = readIndex
            if (index >= model.packetCount) {
                packet.payload.clear()
                packet.payload.limit(0)
                return DemuxRead.EndOfStream
            }
            readIndex++
            packet.payload.clear()
            packet.payload.put((index + 1).toByte())
            packet.payload.flip()
            packet.timeUs = model.packetTimesUs?.getOrNull(index) ?: 0L
            packet.durationUs = model.packetDurationsUs?.getOrNull(index) ?: 0L
            return DemuxRead.Packet
        }

        override fun close() = Unit
    }

    private class FakeDecoder(private val pcmSize: Int) : InProcessDecoder {
        private var current: ByteArray = ByteArray(0)

        override val channelCount: Int = 2
        override val sampleRate: Int = 44_100
        override val sampleCount: Int
            get() = current.size / (2 * channelCount)

        override fun decode(data: ByteArray, length: Int) {
            val value = if (length > 0) data[0] else 0
            current = ByteArray(pcmSize) { value }
        }

        override fun frameByteCount(encoding: PcmEncoding): Int = current.size

        override fun writePcm(out: ByteBuffer, encoding: PcmEncoding): Int {
            out.put(current)
            return current.size
        }

        override fun close() = Unit
    }

    @Test
    fun `位置按写出端进度加定位基准且换项后归零`() = runTest {
        val sink = FakeSink()
        val harness = harness(sink, "a" to TrackModel(packetCount = 2), "b" to TrackModel(packetCount = 1))
        val engine = harness.engine

        assertTrue(engine.load(entries("a", "b")))
        sink.positionUsValue = 3_000_000L
        assertEquals(3_000_000L, engine.positionUs())

        assertTrue(engine.seekTo(1_000_000L))
        // 定位冲刷后写出端从零计，基准承担落点
        sink.positionUsValue = 0L
        assertEquals(1_000_000L, engine.positionUs())
        sink.positionUsValue = 500_000L
        assertEquals(1_500_000L, engine.positionUs())

        assertTrue(engine.select(1))
        sink.positionUsValue = 0L
        assertEquals(0L, engine.positionUs())
    }

    @Test
    fun `单曲循环定位后回卷到开头时位置基准归零`() = runTest {
        val sink = FakeSink().apply { blockAfterWrites = 1 }
        val harness = harness(
            sink,
            "a" to TrackModel(
                packetCount = 2,
                packetTimesUs = listOf(0L, 1_000_000L),
                packetDurationsUs = listOf(1_000_000L, 1_000_000L),
                seekToPacket = { 1 },
            ),
        )
        val engine = harness.engine

        assertTrue(engine.load(entries("a"), repeatMode = TimelineRepeatMode.ONE))
        engine.play()
        advanceTimeBy(5)
        assertEquals(1, sink.writes.size)

        // 定位后基准承担落点，写出端从零计
        assertTrue(engine.seekTo(1_000_000L))
        sink.positionUsValue = 0L
        assertEquals(1_000_000L, engine.positionUs())

        // 播完剩下的包回到开头重开同一项：写出端配置归零，位置基准也不能残留
        sink.blockAfterWrites = 2
        advanceTimeBy(5)
        assertEquals("同一项被重新打开", 2, harness.opens["a"])
        sink.positionUsValue = 0L
        assertEquals(0L, engine.positionUs())
        assertEquals(CoreEngineState.READY, harness.events.states.last())
    }

    @Test
    fun `轨道打开回报解码规格`() = runTest {
        val sink = FakeSink()
        sink.blocked = true
        val table = mapOf(
            "a" to TrackModel(
                packetCount = 2,
                packetTimesUs = listOf(1_000_000L, 2_000_000L),
                packetDurationsUs = listOf(1_000_000L, 1_000_000L),
            )
        )
        val core = PlaybackCore(TransitionPlanner(OutputParametersLoader { OutputParameters(1f) }))
        val opener = TrackOpener { item ->
            val model = table.getValue(item.mediaId)
            OpenedTrack(
                demuxer = FakeDemuxer(model),
                decoder = FakeDecoder(model.pcmSize),
                outputEncoding = PcmEncoding.INT16,
                packetCapacity = 64,
                decoderFactory = { DecoderAssembly(FakeDecoder(model.pcmSize), PcmEncoding.INT16) },
            )
        }
        var opened: OpenedTrackSnapshot? = null
        val engine = CorePlaybackEngine(
            core,
            opener,
            sink,
            backgroundScope,
            trackOpenedListener = { snapshot -> if (snapshot != null) opened = snapshot },
        )

        assertTrue(engine.load(entries("a")))
        engine.play()
        advanceTimeBy(5)

        val snapshot = opened ?: error("未回报轨道快照")
        assertEquals("FakeDecoder", snapshot.decoderName)
        assertEquals(44_100, snapshot.outputSampleRate)
        assertEquals(2, snapshot.channelCount)
        assertEquals(PcmEncoding.INT16, snapshot.outputEncoding)
    }

private open class FakeSink : PcmOutputSink {
        class Written(val bytes: ByteArray, val gain: Float)

        val configures = mutableListOf<Triple<Int, Int, PcmEncoding>>()
        val writes = mutableListOf<Written>()
        var blocked = false
        var blockAfterWrites: Int? = null
        var pendingPolls = 0
        var flushCount = 0
        var playCount = 0
        var pauseCount = 0
        var endOfStreamMarks = 0
        var markFailure: Throwable? = null
        var closed = false
        var positionUsValue = 0L
        var fadeOutMs = 0
        var fadeOutCalls = 0
        val fadeInCalls = mutableListOf<Int>()
        var clearFadeCalls = 0
        var audible = false

        override fun configure(sampleRate: Int, channelCount: Int, encoding: PcmEncoding) {
            configures += Triple(sampleRate, channelCount, encoding)
        }

        override fun write(pcm: ByteBuffer, gain: Float): Int {
            if (blocked) return 0
            val limitAt = blockAfterWrites
            if (limitAt != null && writes.size >= limitAt) return 0
            val count = pcm.remaining()
            if (count <= 0) return 0
            val bytes = ByteArray(count)
            pcm.get(bytes)
            writes += Written(bytes, gain)
            audible = true
            return count
        }

        override fun play() {
            playCount++
        }

        override fun pause() {
            pauseCount++
            audible = false
        }

        override fun flush() {
            flushCount++
            audible = false
        }

        override fun beginFadeOut(durationMs: Int): Int {
            if (!audible) return 0
            fadeOutCalls++
            return fadeOutMs
        }

        override fun armFadeIn(durationMs: Int) {
            fadeInCalls += durationMs
        }

        override fun clearFade() {
            clearFadeCalls++
        }

        override fun markEndOfStream() {
            markFailure?.let { throw it }
            endOfStreamMarks++
        }

        override fun hasPendingData(): Boolean {
            if (pendingPolls > 0) {
                pendingPolls--
                return true
            }
            return false
        }

        override fun close() {
            closed = true
        }

        override fun positionUs(): Long = positionUsValue
    }

    private class FakeReroutableSink : FakeSink(), ReroutableOutputSink {
        var switchRoute = false
        var duringSwitch: (() -> Unit)? = null

        override fun refreshRoute(): Boolean {
            duringSwitch?.invoke()
            return switchRoute
        }
    }
}