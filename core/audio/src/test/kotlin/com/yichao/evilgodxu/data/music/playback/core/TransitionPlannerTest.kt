package com.yichao.evilgodxu.data.music.playback.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 提前过渡计划：参数准备与输出换参分离，未落定的新曲拿不到任何旧参数 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class TransitionPlannerTest {

    private fun entry(id: String) = TimelineEntry(mediaId = id, sourceKey = "file:///music/$id.flac")

    private fun plannerWith(vararg gains: Pair<String, Float>, maxCacheEntries: Int = 16): TransitionPlanner {
        val table = gains.toMap()
        return TransitionPlanner(
            OutputParametersLoader { entry -> OutputParameters(table.getValue(entry.mediaId)) },
            maxCacheEntries = maxCacheEntries,
        )
    }

    @Test
    fun `提前武装的下一首提交后首块即为新曲增益`() = runTest {
        val planner = plannerWith("a" to 0.5f, "b" to 2f)
        val a = entry("a")
        val b = entry("b")

        assertEquals(0.5f, planner.ensureOutput(a).linearGain, 0f)
        planner.arm(b)
        // 武装只做准备，不改变当前输出；新曲未提交前闸门关闭，不会读到上一首的 0.5
        assertEquals(OutputGate.Ready(OutputParameters(0.5f)), planner.outputFor(a))
        assertEquals(OutputGate.NotPrepared, planner.outputFor(b))

        assertTrue(planner.commitArmed(b))
        assertEquals(OutputGate.Ready(OutputParameters(2f)), planner.outputFor(b))
        // 旧曲参数不再对当前输出有效
        assertEquals(OutputGate.NotPrepared, planner.outputFor(a))
    }

    @Test
    fun `未武装直接提交被拒且当前输出保持原项`() = runTest {
        val planner = plannerWith("a" to 0.5f, "b" to 2f)
        val a = entry("a")
        val b = entry("b")
        planner.ensureOutput(a)

        assertFalse(planner.commitArmed(b))
        assertEquals(OutputGate.Ready(OutputParameters(0.5f)), planner.outputFor(a))
        assertEquals(OutputGate.NotPrepared, planner.outputFor(b))
    }

    @Test
    fun `武装项与期望不符时拒绝提交`() = runTest {
        val planner = plannerWith("b" to 2f, "c" to 3f)
        planner.arm(entry("b"))

        assertFalse(planner.commitArmed(entry("c")))
        assertEquals(OutputGate.NotPrepared, planner.outputFor(entry("b")))
        assertTrue(planner.commitArmed(entry("b")))
        assertEquals(OutputGate.Ready(OutputParameters(2f)), planner.outputFor(entry("b")))
        assertEquals(OutputGate.NotPrepared, planner.outputFor(entry("c")))
    }

    @Test
    fun `首次输出在参数落定前保持关闭`() = runTest {
        val release = CompletableDeferred<Unit>()
        val planner = TransitionPlanner(OutputParametersLoader {
            release.await()
            OutputParameters(0.25f)
        })
        val a = entry("a")

        val pending = async { planner.ensureOutput(a) }
        runCurrent()
        assertFalse(pending.isCompleted)
        assertEquals(OutputGate.NotPrepared, planner.outputFor(a))

        release.complete(Unit)
        advanceUntilIdle()
        assertEquals(0.25f, pending.await().linearGain, 0f)
        assertEquals(OutputGate.Ready(OutputParameters(0.25f)), planner.outputFor(a))
    }

    @Test
    fun `同一项并发解析共用一次加载`() = runTest {
        var loads = 0
        val release = CompletableDeferred<Unit>()
        val planner = TransitionPlanner(OutputParametersLoader {
            loads++
            release.await()
            OutputParameters(0.5f)
        })
        val a = entry("a")
        val first = async { planner.resolve(a) }
        val second = async { planner.resolve(a) }
        runCurrent()
        release.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, loads)
        assertEquals(first.await(), second.await())
        assertEquals(1, loads)
    }

    @Test
    fun `加载失败不写缓存且可重试`() = runTest {
        var attempts = 0
        val planner = TransitionPlanner(OutputParametersLoader {
            attempts++
            if (attempts == 1) error("读标签失败")
            OutputParameters(0.75f)
        })
        val a = entry("a")
        val failure = runCatching { planner.resolve(a) }
        assertTrue(failure.isFailure)
        assertEquals(OutputGate.NotPrepared, planner.outputFor(a))

        assertEquals(0.75f, planner.ensureOutput(a).linearGain, 0f)
        assertEquals(2, attempts)
    }

    @Test
    fun `缓存超限按最久未用淘汰`() = runTest {
        val loads = mutableMapOf<String, Int>()
        val planner = TransitionPlanner(OutputParametersLoader { entry ->
            loads[entry.mediaId] = (loads[entry.mediaId] ?: 0) + 1
            OutputParameters.UNITY
        }, maxCacheEntries = 2)
        val a = entry("a")
        val b = entry("b")
        val c = entry("c")

        planner.resolve(a)
        planner.resolve(b)
        planner.resolve(a) // 命中缓存，a 变为最近使用
        planner.resolve(c) // 淘汰 b
        assertEquals(1, loads["a"])
        assertEquals(1, loads["c"])

        planner.resolve(a)
        assertEquals(1, loads["a"])
        planner.resolve(b)
        assertEquals(2, loads["b"])
    }

    @Test
    fun `手动跳转立即覆盖当前输出参数`() = runTest {
        val planner = plannerWith("a" to 0.5f, "b" to 0.8f, "c" to 1.5f)
        val a = entry("a")
        val b = entry("b")
        val c = entry("c")
        planner.arm(b)
        planner.commitArmed(b)
        planner.ensureOutput(a)

        assertEquals(1.5f, planner.ensureOutput(c).linearGain, 0f)
        assertEquals(OutputGate.Ready(OutputParameters(1.5f)), planner.outputFor(c))
        assertEquals(OutputGate.NotPrepared, planner.outputFor(a))
        assertEquals(OutputGate.NotPrepared, planner.outputFor(b))
    }

    @Test
    fun `预取失败不影响其它项`() = runTest {
        val planner = TransitionPlanner(OutputParametersLoader { entry ->
            if (entry.mediaId == "bad") error("损坏")
            OutputParameters(0.5f)
        })
        val job = planner.prefetch(this, listOf(entry("bad"), entry("good")))
        advanceUntilIdle()
        assertTrue(job.isCompleted)
        assertEquals(OutputGate.NotPrepared, planner.outputFor(entry("good")))
        assertEquals(0.5f, planner.ensureOutput(entry("good")).linearGain, 0f)
    }

    @Test
    fun `失效已提交条目会关闭输出闸门并重新加载`() = runTest {
        val loads = mutableMapOf<String, Int>()
        val planner = TransitionPlanner(OutputParametersLoader { entry ->
            loads[entry.mediaId] = (loads[entry.mediaId] ?: 0) + 1
            OutputParameters(0.5f)
        })
        val a = entry("a")
        planner.ensureOutput(a)

        planner.invalidate(a.entryKey)
        assertEquals(OutputGate.NotPrepared, planner.outputFor(a))
        assertEquals(0.5f, planner.ensureOutput(a).linearGain, 0f)
        assertEquals(2, loads["a"])
    }

    @Test
    fun `失效已武装条目后不能提交且不影响当前输出`() = runTest {
        val planner = plannerWith("a" to 0.5f, "b" to 2f)
        val a = entry("a")
        val b = entry("b")
        planner.ensureOutput(a)
        planner.arm(b)

        planner.invalidate(b.entryKey)
        assertFalse(planner.commitArmed(b))
        assertEquals(OutputGate.Ready(OutputParameters(0.5f)), planner.outputFor(a))
        assertEquals(2f, planner.ensureOutput(b).linearGain, 0f)
    }

    @Test
    fun `全量失效清空缓存并撤掉当前输出与武装`() = runTest {
        val loads = mutableMapOf<String, Int>()
        val planner = TransitionPlanner(OutputParametersLoader { entry ->
            loads[entry.mediaId] = (loads[entry.mediaId] ?: 0) + 1
            OutputParameters(0.5f)
        })
        val a = entry("a")
        val b = entry("b")
        planner.ensureOutput(a)
        planner.arm(b)

        planner.invalidateAll()
        assertEquals(OutputGate.NotPrepared, planner.outputFor(a))
        assertFalse(planner.commitArmed(b))
        planner.ensureOutput(a)
        assertEquals(2, loads["a"])
    }
}