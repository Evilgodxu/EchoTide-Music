package com.yichao.evilgodxu.data.music.playback.pipeline

import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.data.music.playback.core.PcmOutputSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

/** 输出选路：独占/共享二选一、换路重配、独占失败就地退回共享 */
class OutputSinkRouterTest {

    private class FakeSink : PcmOutputSink {
        val configures = mutableListOf<Triple<Int, Int, PcmEncoding>>()
        var configureFailure: RuntimeException? = null
        var writeFailure: RuntimeException? = null
        val writes = mutableListOf<Pair<ByteArray, Float>>()
        var playCount = 0
        var pauseCount = 0
        var flushCount = 0
        var closeCount = 0
        var eosCount = 0
        var pending = false
        var positionUsValue = 0L
        var onEvent: (String) -> Unit = {}
        var fadeOutResult = 0
        var fadeOutCalls = 0
        val fadeInCalls = mutableListOf<Int>()
        var clearFadeCalls = 0

        override fun configure(sampleRate: Int, channelCount: Int, encoding: PcmEncoding) {
            configureFailure?.let { throw it }
            configures += Triple(sampleRate, channelCount, encoding)
            onEvent("configure")
        }

        override fun write(pcm: ByteBuffer, gain: Float): Int {
            writeFailure?.let { throw it }
            val count = pcm.remaining()
            if (count <= 0) return 0
            val bytes = ByteArray(count)
            pcm.get(bytes)
            writes += bytes to gain
            return count
        }

        override fun play() {
            playCount++
            onEvent("play")
        }

        override fun pause() {
            pauseCount++
        }

        override fun flush() {
            flushCount++
            onEvent("flush")
        }

        override fun positionUs(): Long = positionUsValue

        override fun markEndOfStream() {
            eosCount++
        }

        override fun hasPendingData(): Boolean = pending

        override fun beginFadeOut(durationMs: Int): Int {
            fadeOutCalls++
            return fadeOutResult
        }

        override fun armFadeIn(durationMs: Int) {
            fadeInCalls += durationMs
        }

        override fun clearFade() {
            clearFadeCalls++
        }

        override fun close() {
            closeCount++
            onEvent("close")
        }
    }

    private val shared = FakeSink()
    private val exclusive = FakeSink()
    private var ready = false
    private val routes = mutableListOf<OutputRoute>()
    private val failures = mutableListOf<Throwable>()
    private val router = OutputSinkRouter(
        shared = shared,
        exclusive = exclusive,
        exclusiveReady = { ready },
        onRouteChanged = { routes += it },
        onExclusiveFailed = { failures += it },
    )

    private fun pcm(vararg bytes: Int): ByteBuffer =
        ByteBuffer.wrap(ByteArray(bytes.size) { bytes[it].toByte() })

    @Test
    fun `独占就绪且配置成功时走独占并上报路线`() {
        ready = true
        router.configure(44_100, 2, PcmEncoding.INT16)

        assertEquals(listOf(Triple(44_100, 2, PcmEncoding.INT16)), exclusive.configures)
        assertTrue(shared.configures.isEmpty())
        assertEquals(OutputRoute.USB_EXCLUSIVE, router.currentRoute)
        assertEquals(listOf(OutputRoute.USB_EXCLUSIVE), routes)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun `独占未就绪时直接走共享且不触碰独占`() {
        router.configure(48_000, 1, PcmEncoding.FLOAT)

        assertEquals(listOf(Triple(48_000, 1, PcmEncoding.FLOAT)), shared.configures)
        assertTrue(exclusive.configures.isEmpty())
        assertEquals(OutputRoute.SHARED, router.currentRoute)
        assertTrue(routes.isEmpty())
    }

    @Test
    fun `独占配置失败退回共享并上报失败`() {
        ready = true
        val failure = IllegalStateException("设备未声明匹配的播放格式")
        exclusive.configureFailure = failure

        router.configure(44_100, 2, PcmEncoding.INT24)

        assertEquals(listOf(Triple(44_100, 2, PcmEncoding.INT24)), shared.configures)
        assertEquals(OutputRoute.SHARED, router.currentRoute)
        assertEquals(listOf<Throwable>(failure), failures)
        assertTrue("初始就是共享，路线未变不上报", routes.isEmpty())
        assertEquals("失败时释放独占端", 1, exclusive.closeCount)
    }

    @Test
    fun `刷新路由在独占就绪时换到独占并用上次规格重配`() {
        router.configure(44_100, 2, PcmEncoding.INT16)
        router.play()
        assertEquals(1, shared.playCount)

        ready = true
        assertTrue(router.refreshRoute())

        assertEquals(OutputRoute.USB_EXCLUSIVE, router.currentRoute)
        assertEquals(listOf(Triple(44_100, 2, PcmEncoding.INT16)), exclusive.configures)
        assertEquals("退出方复位", 1, shared.flushCount)
        assertEquals("补起播意图", 1, exclusive.playCount)
        assertEquals(listOf(OutputRoute.USB_EXCLUSIVE), routes)
        assertEquals(listOf(44_100, 2, PcmEncoding.INT16), shared.configures.single().toList())
    }

    @Test
    fun `刷新路由在独占失效时换回共享`() {
        ready = true
        router.configure(48_000, 2, PcmEncoding.INT16)
        router.play()

        ready = false
        assertTrue(router.refreshRoute())

        assertEquals(OutputRoute.SHARED, router.currentRoute)
        assertEquals(listOf(Triple(48_000, 2, PcmEncoding.INT16)), shared.configures)
        assertEquals("退出方释放", 1, exclusive.closeCount)
        assertEquals(1, shared.playCount)
        assertEquals(listOf(OutputRoute.USB_EXCLUSIVE, OutputRoute.SHARED), routes)
    }

    @Test
    fun `刷新路由路线不变时不重配不打断当前输出`() {
        router.configure(44_100, 2, PcmEncoding.INT16)
        assertFalse(router.refreshRoute())
        assertEquals(1, shared.configures.size)
        assertTrue(exclusive.configures.isEmpty())

        ready = true
        assertTrue(router.refreshRoute())
        val exclusiveConfigures = exclusive.configures.size
        assertFalse(router.refreshRoute())
        assertEquals(exclusiveConfigures, exclusive.configures.size)
        assertEquals(1, exclusive.configures.size)
    }

    @Test
    fun `离开独占时先拆流再归还设备最后才建平台输出`() {
        val events = mutableListOf<String>()
        shared.onEvent = { events += "shared.$it" }
        exclusive.onEvent = { events += "exclusive.$it" }
        val ordered = OutputSinkRouter(
            shared = shared,
            exclusive = exclusive,
            exclusiveReady = { ready },
            onRouteChanged = { routes += it },
            onExclusiveFailed = { failures += it },
            onExclusiveStopped = { events += "device.release" },
        )
        ready = true
        ordered.configure(48_000, 2, PcmEncoding.INT16)
        ordered.play()
        events.clear()

        ready = false
        assertTrue(ordered.refreshRoute())

        assertEquals(
            listOf("exclusive.close", "device.release", "shared.configure", "shared.play"),
            events,
        )
        assertEquals(OutputRoute.SHARED, ordered.currentRoute)
        assertEquals(listOf(OutputRoute.USB_EXCLUSIVE, OutputRoute.SHARED), routes)
    }

    @Test
    fun `未配置时刷新路由无动作`() {
        ready = true
        assertFalse(router.refreshRoute())
        assertTrue(routes.isEmpty())
        assertTrue(exclusive.configures.isEmpty())
        assertTrue(shared.configures.isEmpty())
    }

    @Test
    fun `接管时先停平台输出再取设备最后改走独占`() {
        val events = mutableListOf<String>()
        shared.onEvent = { events += "shared.$it" }
        exclusive.onEvent = { events += "exclusive.$it" }
        val ordered = OutputSinkRouter(
            shared = shared,
            exclusive = exclusive,
            exclusiveReady = { ready },
            onRouteChanged = { routes += it },
            onExclusiveFailed = { failures += it },
        )
        ordered.configure(48_000, 2, PcmEncoding.INT16)
        ordered.play()
        events.clear()

        val switched = ordered.takeover {
            events += "claim"
            ready = true
        }

        assertTrue(switched)
        assertEquals(
            listOf("shared.flush", "claim", "exclusive.configure", "shared.flush", "exclusive.play"),
            events,
        )
        assertEquals(OutputRoute.USB_EXCLUSIVE, ordered.currentRoute)
        assertEquals(listOf(OutputRoute.USB_EXCLUSIVE), routes)
    }

    @Test
    fun `接管未换成独占时留在共享且不触碰独占`() {
        router.configure(48_000, 2, PcmEncoding.INT16)
        router.play()
        shared.flushCount = 0

        var claimed = false
        val switched = router.takeover {
            claimed = true
        }

        assertTrue(claimed)
        assertFalse(switched)
        assertEquals("取设备前也先停住平台输出", 1, shared.flushCount)
        assertEquals(OutputRoute.SHARED, router.currentRoute)
        assertTrue(exclusive.configures.isEmpty())
        assertTrue(routes.isEmpty())
    }

    @Test
    fun `独占写出失败就地退回共享并续写余量`() {
        ready = true
        router.configure(44_100, 1, PcmEncoding.INT16)
        router.play()
        val failure = IllegalStateException("USB 独占输出已终止")
        exclusive.writeFailure = failure

        val accepted = router.write(pcm(1, 2, 3, 4), 0.5f)

        assertEquals(4, accepted)
        assertEquals(OutputRoute.SHARED, router.currentRoute)
        assertEquals(listOf<Throwable>(failure), failures)
        assertEquals(listOf(Triple(44_100, 1, PcmEncoding.INT16)), shared.configures)
        assertEquals(1, shared.playCount)
        assertEquals(1, exclusive.closeCount)
        assertEquals(listOf(OutputRoute.USB_EXCLUSIVE, OutputRoute.SHARED), routes)
        val written = shared.writes.single()
        assertEquals(listOf<Byte>(1, 2, 3, 4), written.first.toList())
        assertEquals(0.5f, written.second)
    }

    @Test
    fun `共享路承接淡入淡出而独占路跳过渐变`() {
        router.configure(48_000, 2, PcmEncoding.INT16)
        shared.fadeOutResult = 150
        assertEquals(150, router.beginFadeOut(150))
        router.armFadeIn(220)
        router.clearFade()
        assertEquals(1, shared.fadeOutCalls)
        assertEquals(listOf(220), shared.fadeInCalls)
        assertEquals(1, shared.clearFadeCalls)

        ready = true
        assertTrue(router.refreshRoute())
        assertEquals(OutputRoute.USB_EXCLUSIVE, router.currentRoute)
        assertEquals("独占端不做淡出", 0, router.beginFadeOut(150))
        router.armFadeIn(220)
        router.clearFade()
        assertEquals("独占端不接渐变", 1, shared.fadeOutCalls)
        assertEquals(listOf(220), shared.fadeInCalls)
        assertEquals(1, shared.clearFadeCalls)
        assertTrue(exclusive.fadeInCalls.isEmpty())
    }

    @Test
    fun `常规方法转发到当前路`() {
        router.configure(44_100, 2, PcmEncoding.INT16)
        router.play()
        router.write(pcm(1, 2), 0.25f)
        shared.positionUsValue = 1_500L
        assertEquals(1_500L, router.positionUs())
        shared.pending = true
        assertTrue(router.hasPendingData())
        router.markEndOfStream()
        router.pause()
        assertEquals(1, shared.writes.size)
        assertEquals(0.25f, shared.writes.single().second)
        assertEquals(1, shared.eosCount)
        assertEquals(1, shared.pauseCount)
        assertTrue(exclusive.writes.isEmpty())

        router.close()
        assertEquals(1, shared.closeCount)
        assertEquals(1, exclusive.closeCount)
    }
}