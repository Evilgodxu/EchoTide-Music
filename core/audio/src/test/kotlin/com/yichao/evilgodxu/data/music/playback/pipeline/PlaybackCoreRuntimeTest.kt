package com.yichao.evilgodxu.data.music.playback.pipeline

import com.yichao.evilgodxu.data.music.playback.codec.InProcessDecoder
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamInfo
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.PcmSampleFormat
import com.yichao.evilgodxu.data.music.playback.container.PcmStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.SeekIndex
import com.yichao.evilgodxu.data.music.playback.container.SeekTarget
import com.yichao.evilgodxu.data.music.playback.container.UnseekableIndex
import com.yichao.evilgodxu.data.music.playback.core.CoreEngineListener
import com.yichao.evilgodxu.data.music.playback.core.CoreEngineState
import com.yichao.evilgodxu.data.music.playback.core.OpenedTrack
import com.yichao.evilgodxu.data.music.playback.core.OutputParameters
import com.yichao.evilgodxu.data.music.playback.core.OutputParametersLoader
import com.yichao.evilgodxu.data.music.playback.core.PcmOutputSink
import com.yichao.evilgodxu.data.music.playback.core.PlaybackCore
import com.yichao.evilgodxu.data.music.playback.core.TimelineEntry
import com.yichao.evilgodxu.data.music.playback.core.TrackOpener
import com.yichao.evilgodxu.data.music.playback.core.TransitionPlanner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList

/** 引擎生产线程驱动：专用单线程执行、外部唤醒与关闭收尾 */
class PlaybackCoreRuntimeTest {

    private fun entry(id: String) = TimelineEntry(mediaId = id, sourceKey = "file:///music/$id.wav")

    private fun newCore(): PlaybackCore =
        PlaybackCore(TransitionPlanner(OutputParametersLoader { OutputParameters.UNITY }))

    private fun openerRecording(threads: MutableList<Thread>): TrackOpener = TrackOpener {
        threads += Thread.currentThread()
        OpenedTrack(
            demuxer = FakeDemuxer(),
            decoder = FakeDecoder(),
            outputEncoding = PcmEncoding.INT16,
            packetCapacity = 16,
        )
    }

    @Test
    fun `引擎循环打开与写出都在专用线程上执行`() = runBlocking {
        val threadName = "EchoTide:PlaybackCore-Test"
        val sink = RecordingSink()
        val openerThreads = CopyOnWriteArrayList<Thread>()
        val listenerThreads = CopyOnWriteArrayList<Thread>()
        var driverThread: Thread? = null
        var initialName: String? = null
        val runtime = PlaybackCoreRuntime(
            core = newCore(),
            opener = openerRecording(openerThreads),
            sink = sink,
            threadName = threadName,
            enterThread = {
                driverThread = Thread.currentThread()
                initialName = Thread.currentThread().name
            },
        )
        try {
            val ended = CompletableDeferred<CoreEngineState>()
            runtime.engine.addListener(object : CoreEngineListener {
                override fun onStateChanged(state: CoreEngineState) {
                    listenerThreads += Thread.currentThread()
                    if (state == CoreEngineState.ENDED) ended.complete(state)
                }
            })
            assertTrue(runtime.engine.load(listOf(entry("a"))))
            runtime.engine.play()
            withTimeout(5_000) { ended.await() }

            val driver = driverThread
            assertEquals("专用线程按约定名称建立", threadName, initialName)
            assertEquals(listOf(driver), openerThreads)
            assertEquals(setOf(driver), sink.configureThreads.toSet())
            assertEquals(setOf(driver), sink.writeThreads.toSet())
            assertTrue(listenerThreads.isNotEmpty())
            assertTrue("回调都在驱动线程", listenerThreads.all { it === driver })
            assertNotEquals("不得在调用线程上解码或写出", Thread.currentThread(), openerThreads.single())
        } finally {
            runtime.close()
        }
        withTimeout(5_000) {
            while (driverThread?.isAlive == true) delay(5)
        }
        assertTrue("关闭后驱动线程退出", driverThread?.isAlive == false)
    }

    @Test
    fun `写出端写不进后由外部唤醒恢复拉取`() = runBlocking {
        val sink = RecordingSink().apply { blocked = true }
        val runtime = PlaybackCoreRuntime(
            core = newCore(),
            opener = openerRecording(CopyOnWriteArrayList()),
            sink = sink,
            enterThread = {},
        )
        try {
            val ended = CompletableDeferred<CoreEngineState>()
            runtime.engine.addListener(object : CoreEngineListener {
                override fun onStateChanged(state: CoreEngineState) {
                    if (state == CoreEngineState.ENDED) ended.complete(state)
                }
            })
            assertTrue(runtime.engine.load(listOf(entry("a"))))
            runtime.engine.play()
            delay(50)
            assertTrue("写不进时不出块", sink.writes.isEmpty())

            sink.blocked = false
            runtime.wake()
            withTimeout(5_000) { ended.await() }
            assertEquals(1, sink.writes.size)
        } finally {
            runtime.close()
        }
    }

    @Test
    fun `关闭后引擎拒绝新命令且可重复关闭`() = runBlocking {
        val runtime = PlaybackCoreRuntime(
            core = newCore(),
            opener = openerRecording(CopyOnWriteArrayList()),
            sink = RecordingSink(),
            enterThread = {},
        )
        runtime.close()
        runtime.close()
        val failure = runCatching { runtime.engine.play() }.exceptionOrNull()
        assertTrue("关闭后应拒绝命令：$failure", failure is IllegalStateException)
    }

    private class RecordingSink : PcmOutputSink {
        val configureThreads = CopyOnWriteArrayList<Thread>()
        val writeThreads = CopyOnWriteArrayList<Thread>()
        val writes = CopyOnWriteArrayList<ByteArray>()

        @Volatile
        var blocked = false

        override fun configure(sampleRate: Int, channelCount: Int, encoding: PcmEncoding) {
            configureThreads += Thread.currentThread()
        }

        override fun write(pcm: ByteBuffer, gain: Float): Int {
            writeThreads += Thread.currentThread()
            if (blocked) return 0
            val count = pcm.remaining()
            if (count <= 0) return 0
            val bytes = ByteArray(count)
            pcm.get(bytes)
            writes += bytes
            return count
        }

        override fun play() = Unit
        override fun pause() = Unit
        override fun flush() = Unit
        override fun close() = Unit
    }

    private class FakeDemuxer : AudioDemuxer {
        override val info = AudioStreamInfo(
            format = PcmStreamFormat(PcmSampleFormat.Signed16, 44_100, 2),
            dataStartOffset = 0L,
            dataLengthBytes = 0L,
            durationUs = null,
        )
        override val seekIndex: SeekIndex = UnseekableIndex(0L)
        private var sent = false

        override fun seek(timeUs: Long): SeekTarget = SeekTarget(0L, 0L, true)

        override fun read(packet: PacketBuffer): DemuxRead {
            if (sent) {
                packet.payload.clear()
                packet.payload.limit(0)
                return DemuxRead.EndOfStream
            }
            sent = true
            packet.payload.clear()
            packet.payload.put(7)
            packet.payload.flip()
            packet.timeUs = 0L
            packet.durationUs = 0L
            return DemuxRead.Packet
        }

        override fun close() = Unit
    }

    private class FakeDecoder : InProcessDecoder {
        private var current = ByteArray(0)

        override val channelCount: Int = 2
        override val sampleRate: Int = 44_100
        override val sampleCount: Int
            get() = current.size / (2 * channelCount)

        override fun decode(data: ByteArray, length: Int) {
            current = ByteArray(4) { if (length > 0) data[0] else 0 }
        }

        override fun frameByteCount(encoding: PcmEncoding): Int = current.size

        override fun writePcm(out: ByteBuffer, encoding: PcmEncoding): Int {
            out.put(current)
            return current.size
        }
    }
}