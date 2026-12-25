package com.yichao.evilgodxu.data.music.playback.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 过渡协调层：起播/自然接续/队列变化的预取与武装时机 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class TransitionCoordinatorTest {

    private fun entry(id: String) = TimelineEntry(mediaId = id, sourceKey = "file:///music/$id.flac")

    private fun timeline(
        vararg ids: String,
        repeatMode: TimelineRepeatMode = TimelineRepeatMode.OFF,
        currentIndex: Int = 0,
    ) = PlaybackTimeline(ids.map { entry(it) }, currentIndex = currentIndex, repeatMode = repeatMode)

    private fun plannerWith(
        vararg gains: Pair<String, Float>,
        loads: MutableMap<String, Int>? = null,
    ): TransitionPlanner {
        val table = gains.toMap()
        return TransitionPlanner(OutputParametersLoader { entry ->
            loads?.let { it[entry.mediaId] = (it[entry.mediaId] ?: 0) + 1 }
            OutputParameters(table.getValue(entry.mediaId))
        })
    }

    @Test
    fun `起播提交当前项并提前武装下一项`() = runTest {
        val planner = plannerWith("a" to 0.5f, "b" to 2f, "c" to 3f)
        val coordinator = TransitionCoordinator(planner)
        val list = timeline("a", "b", "c")

        assertEquals(0.5f, coordinator.enter(this, list)!!.linearGain, 0f)
        advanceUntilIdle()
        assertEquals(OutputGate.Ready(OutputParameters(0.5f)), planner.outputFor(entry("a")))
        // 武装只做准备，下一项在提交前仍拿不到参数
        assertEquals(OutputGate.NotPrepared, planner.outputFor(entry("b")))

        val next = coordinator.advanceNaturally(this, list.select(1))!!
        assertEquals(2f, next.linearGain, 0f)
        assertEquals(OutputGate.Ready(OutputParameters(2f)), planner.outputFor(entry("b")))
        assertEquals(OutputGate.NotPrepared, planner.outputFor(entry("a")))
    }

    @Test
    fun `自然接续在武装未完成时等同一次加载落定`() = runTest {
        val releaseB = CompletableDeferred<Unit>()
        val loads = mutableMapOf<String, Int>()
        val planner = TransitionPlanner(OutputParametersLoader { entry ->
            loads[entry.mediaId] = (loads[entry.mediaId] ?: 0) + 1
            if (entry.mediaId == "b") releaseB.await()
            OutputParameters(if (entry.mediaId == "a") 0.5f else 2f)
        })
        val coordinator = TransitionCoordinator(planner)
        val list = timeline("a", "b")

        coordinator.enter(this, list)
        runCurrent()
        assertEquals(1, loads["b"])

        val pending = async { coordinator.advanceNaturally(this@runTest, list.select(1)) }
        runCurrent()
        assertFalse(pending.isCompleted)
        assertEquals(OutputGate.NotPrepared, planner.outputFor(entry("b")))

        releaseB.complete(Unit)
        advanceUntilIdle()
        assertEquals(2f, pending.await()!!.linearGain, 0f)
        // 接续与后台武装共用同一次加载
        assertEquals(1, loads["b"])
    }

    @Test
    fun `队列变化重新武装新的下一项且旧准备不能覆盖`() = runTest {
        val releaseB = CompletableDeferred<Unit>()
        val planner = TransitionPlanner(OutputParametersLoader { entry ->
            if (entry.mediaId == "b") releaseB.await()
            OutputParameters(
                when (entry.mediaId) {
                    "a" -> 0.5f
                    "b" -> 2f
                    else -> 3f
                }
            )
        })
        val coordinator = TransitionCoordinator(planner)
        val before = timeline("a", "b")

        coordinator.enter(this, before)
        runCurrent()
        val updated = before.withEntries(listOf(entry("a"), entry("c")))
        coordinator.update(this, updated)
        advanceUntilIdle()
        releaseB.complete(Unit)
        advanceUntilIdle()

        val next = coordinator.advanceNaturally(this, updated.select(1))!!
        assertEquals(3f, next.linearGain, 0f)
        assertFalse(planner.commitArmed(entry("b")))
    }

    @Test
    fun `手动切歌立即提交目标并改武装其后项`() = runTest {
        val planner = plannerWith("a" to 0.5f, "b" to 2f, "c" to 3f)
        val coordinator = TransitionCoordinator(planner)
        val list = timeline("a", "b", "c")

        coordinator.enter(this, list)
        advanceUntilIdle()
        assertEquals(3f, coordinator.enter(this, list.select(2))!!.linearGain, 0f)
        advanceUntilIdle()
        assertEquals(OutputGate.Ready(OutputParameters(3f)), planner.outputFor(entry("c")))
        assertEquals(OutputGate.NotPrepared, planner.outputFor(entry("a")))
        // 末尾回退到不循环的末项后没有可武装的下一项
        assertFalse(planner.commitArmed(entry("b")))
    }

    @Test
    fun `单曲循环留在本项且不预取其它项`() = runTest {
        val loads = mutableMapOf<String, Int>()
        val planner = plannerWith("a" to 0.5f, "b" to 2f, loads = loads)
        val coordinator = TransitionCoordinator(planner)
        val list = timeline("a", "b", repeatMode = TimelineRepeatMode.ONE)

        assertEquals(0.5f, coordinator.enter(this, list)!!.linearGain, 0f)
        advanceUntilIdle()
        assertEquals(setOf("a"), loads.keys)
        assertEquals(0.5f, coordinator.advanceNaturally(this, list)!!.linearGain, 0f)
        advanceUntilIdle()
        assertEquals(setOf("a"), loads.keys)
    }

    @Test
    fun `列表循环从队尾预取回卷到队首`() = runTest {
        val loads = mutableMapOf<String, Int>()
        val planner = plannerWith("a" to 0.5f, "b" to 2f, "c" to 3f, loads = loads)
        val coordinator = TransitionCoordinator(planner, prefetchAhead = 2)
        val list = timeline("a", "b", "c", repeatMode = TimelineRepeatMode.ALL, currentIndex = 2)

        assertEquals(3f, coordinator.enter(this, list)!!.linearGain, 0f)
        advanceUntilIdle()
        assertEquals(mapOf("c" to 1, "a" to 1, "b" to 1), loads)

        val wrapped = coordinator.advanceNaturally(this, list.select(0))!!
        assertEquals(0.5f, wrapped.linearGain, 0f)
    }

    @Test
    fun `停播取消进行中的准备并解除武装`() = runTest {
        val releaseB = CompletableDeferred<Unit>()
        val planner = TransitionPlanner(OutputParametersLoader { entry ->
            if (entry.mediaId == "b") releaseB.await()
            OutputParameters(0.5f)
        })
        val coordinator = TransitionCoordinator(planner)

        coordinator.enter(this, timeline("a", "b"))
        runCurrent()
        coordinator.stop()
        releaseB.complete(Unit)
        advanceUntilIdle()
        assertFalse(planner.commitArmed(entry("b")))
    }

    @Test
    fun `空时间线返回空并清掉旧武装`() = runTest {
        val planner = plannerWith("a" to 0.5f, "b" to 2f)
        val coordinator = TransitionCoordinator(planner)
        coordinator.enter(this, timeline("a", "b"))
        advanceUntilIdle()
        assertTrue(planner.commitArmed(entry("b")))

        assertNull(coordinator.enter(this, PlaybackTimeline(emptyList(), currentIndex = 0)))
        assertTrue(planner.outputFor(entry("b")) is OutputGate.Ready)
    }
}