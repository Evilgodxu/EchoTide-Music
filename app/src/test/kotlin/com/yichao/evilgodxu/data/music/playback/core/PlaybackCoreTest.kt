package com.yichao.evilgodxu.data.music.playback.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 播放核心传输骨架：队列推进、循环规则与输出硬闸门 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PlaybackCoreTest {

    private fun entry(id: String) = TimelineEntry(mediaId = id, sourceKey = "file:///music/$id.flac")

    private fun coreWith(
        vararg gains: Pair<String, Float>,
        loads: MutableMap<String, Int>? = null,
    ): Pair<PlaybackCore, TransitionPlanner> {
        val table = gains.toMap()
        val planner = TransitionPlanner(OutputParametersLoader { entry ->
            loads?.let { it[entry.mediaId] = (it[entry.mediaId] ?: 0) + 1 }
            OutputParameters(table.getValue(entry.mediaId))
        })
        return PlaybackCore(planner) to planner
    }

    private fun entries(vararg ids: String) = ids.map { entry(it) }

    @Test
    fun `装载队列提交首项参数并提前武装下一项`() = runTest {
        val (core, planner) = coreWith("a" to 0.5f, "b" to 2f, "c" to 3f)
        assertEquals(0.5f, core.load(this, entries("a", "b", "c"), startIndex = 0)!!.linearGain, 0f)
        advanceUntilIdle()
        assertEquals(OutputGate.Ready(OutputParameters(0.5f)), core.outputGate())
        // 下一项只武装不提交，输出侧拿不到
        assertEquals(OutputGate.NotPrepared, planner.outputFor(entry("b")))

        // 自然播完立即拿到新曲参数，首块即新曲增益
        assertEquals(2f, core.advanceNaturally(this)!!.linearGain, 0f)
        assertEquals("b", core.current?.mediaId)
        assertEquals(OutputGate.Ready(OutputParameters(2f)), core.outputGate())
        assertEquals(OutputGate.NotPrepared, planner.outputFor(entry("a")))
    }

    @Test
    fun `参数落定前输出闸门保持关闭`() = runTest {
        val release = CompletableDeferred<Unit>()
        val planner = TransitionPlanner(OutputParametersLoader {
            release.await()
            OutputParameters(0.25f)
        })
        val core = PlaybackCore(planner)

        val pending = async { core.load(this@runTest, entries("a")) }
        runCurrent()
        assertFalse(pending.isCompleted)
        assertEquals(OutputGate.NotPrepared, core.outputGate())

        release.complete(Unit)
        advanceUntilIdle()
        assertEquals(0.25f, pending.await()!!.linearGain, 0f)
        assertEquals(OutputGate.Ready(OutputParameters(0.25f)), core.outputGate())
    }

    @Test
    fun `单曲循环自然播完留在本项且不加载他项`() = runTest {
        val loads = mutableMapOf<String, Int>()
        val (core, _) = coreWith("a" to 0.5f, "b" to 2f, loads = loads)
        core.load(this, entries("a", "b"), startIndex = 0, repeatMode = TimelineRepeatMode.ONE)
        advanceUntilIdle()

        assertEquals(0.5f, core.advanceNaturally(this)!!.linearGain, 0f)
        assertEquals(0, core.currentIndex)
        assertEquals(0.5f, core.outputGate().let { (it as OutputGate.Ready).parameters.linearGain }, 0f)
        advanceUntilIdle()
        assertEquals(setOf("a"), loads.keys)
    }

    @Test
    fun `队列到头不循环自然播完没有下一项`() = runTest {
        val (core, _) = coreWith("a" to 0.5f, "b" to 2f)
        core.load(this, entries("a", "b"), startIndex = 1)
        advanceUntilIdle()

        assertNull(core.advanceNaturally(this))
        assertEquals("b", core.current?.mediaId)
        assertEquals(OutputGate.Ready(OutputParameters(2f)), core.outputGate())
    }

    @Test
    fun `手动上一首下一首越界时只有列表循环回卷`() = runTest {
        val (core, _) = coreWith("a" to 0.5f, "b" to 2f, "c" to 3f)
        core.load(this, entries("a", "b", "c"), startIndex = 2)
        advanceUntilIdle()
        // 不循环：末尾没有下一首
        assertNull(core.skipNext(this))
        assertEquals(2, core.currentIndex)

        core.setRepeatMode(this, TimelineRepeatMode.ALL)
        advanceUntilIdle()
        assertEquals(0.5f, core.skipNext(this)!!.linearGain, 0f)
        assertEquals(0, core.currentIndex)
        assertEquals(3f, core.skipPrevious(this)!!.linearGain, 0f)
        assertEquals(2, core.currentIndex)
    }

    @Test
    fun `手动点播立即提交目标并改武装其后项`() = runTest {
        val (core, planner) = coreWith("a" to 0.5f, "b" to 2f, "c" to 3f)
        core.load(this, entries("a", "b", "c"))
        advanceUntilIdle()

        assertEquals(3f, core.select(this, 2)!!.linearGain, 0f)
        assertEquals(OutputGate.Ready(OutputParameters(3f)), core.outputGate())
        // 目标在末尾，不循环时没有可武装的下一项
        assertFalse(planner.commitArmed(entry("b")))

        assertEquals(2f, core.select(this, 1)!!.linearGain, 0f)
        advanceUntilIdle()
        assertTrue(planner.commitArmed(entry("c")))
    }

    @Test
    fun `循环方式变化只重排武装不改变当前输出`() = runTest {
        val (core, _) = coreWith("a" to 0.5f, "b" to 2f, "c" to 3f)
        core.load(this, entries("a", "b", "c"), repeatMode = TimelineRepeatMode.OFF)
        advanceUntilIdle()

        core.setRepeatMode(this, TimelineRepeatMode.ALL)
        advanceUntilIdle()
        assertEquals(OutputGate.Ready(OutputParameters(0.5f)), core.outputGate())
        assertEquals(2f, core.advanceNaturally(this)!!.linearGain, 0f)
    }

    @Test
    fun `替换队列当前项仍在时保持输出且不重读，当前项被换掉时重新提交`() = runTest {
        val loads = mutableMapOf<String, Int>()
        val (core, _) = coreWith("a" to 0.5f, "b" to 2f, "c" to 3f, loads = loads)
        core.load(this, entries("a", "b"), startIndex = 0)
        advanceUntilIdle()
        assertEquals(1, loads["a"])

        // 原当前项仍在：按身份跟随，参数沿用缓存
        assertEquals(0.5f, core.replaceEntries(this, entries("b", "a"))!!.linearGain, 0f)
        assertEquals(1, core.currentIndex)
        assertEquals(OutputGate.Ready(OutputParameters(0.5f)), core.outputGate())
        assertEquals(1, loads["a"])

        // 当前项丢失：按原下标钳制落到新项并重新提交
        assertEquals(3f, core.replaceEntries(this, entries("c"))!!.linearGain, 0f)
        assertEquals("c", core.current?.mediaId)
        assertEquals(OutputGate.Ready(OutputParameters(3f)), core.outputGate())
    }

    @Test
    fun `空队列清掉状态且输出闸门关闭`() = runTest {
        val (core, _) = coreWith("a" to 0.5f)
        core.load(this, entries("a"))
        advanceUntilIdle()
        assertNull(core.load(this, emptyList()))
        assertNull(core.current)
        assertEquals(OutputGate.NotPrepared, core.outputGate())
        assertNull(core.skipNext(this))
        assertNull(core.advanceNaturally(this))
    }
}