package com.yichao.evilgodxu.data.music.playback.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 一项媒体在首个输出样本写入前必须落定的参数 */
internal data class OutputParameters(
    /** 线性增益系数：1 为原样，须有限且非负 */
    val linearGain: Float = 1f,
) {
    init {
        require(linearGain.isFinite() && linearGain >= 0f) { "增益系数非法：$linearGain" }
    }

    companion object {
        val UNITY = OutputParameters()
    }
}

/** 参数解析入口：通常读标签或容器头，由实现切到 IO 线程，不得在输出线程上调用 */
internal fun interface OutputParametersLoader {
    suspend fun load(entry: TimelineEntry): OutputParameters
}

/** 输出侧取参数的闸门结果 */
internal sealed interface OutputGate {
    data class Ready(val parameters: OutputParameters) : OutputGate

    /** 该项参数尚未落定：调用方必须先准备，不得沿用上一项参数或满幅 1f 出块 */
    data object NotPrepared : OutputGate
}

/**
 * 提前过渡计划：把「下一项的参数准备」与「输出侧切到下一项的参数」拆成两步。
 *
 * - 准备可以在任意时刻、任意线程提前做（[resolve] / [prefetch] / [arm]），结果按条目缓存；
 * - 输出侧只认已提交的当前项：[outputFor] 对任何未提交的条目返回 [OutputGate.NotPrepared]，
 *   因此新曲首个样本不可能读到上一首的增益，也不会在标签未读到时先按 1f 响出去；
 * - 自然接续前先 [arm] 下一项，到时 [commitArmed] 原子换参；手动跳转用 [ensureOutput] 落定后再出块。
 */
internal class TransitionPlanner(
    private val loader: OutputParametersLoader,
    maxCacheEntries: Int = DEFAULT_CACHE_ENTRIES,
) {
    private val lock = Any()
    private val cache = LinkedHashMap<String, OutputParameters>(maxCacheEntries, 0.75f, true)
    private val inFlight = HashMap<String, CompletableDeferred<OutputParameters>>()

    private class Committed(val entryKey: String, val parameters: OutputParameters)

    private class Armed(val entryKey: String, val parameters: OutputParameters)

    @Volatile
    private var committed: Committed? = null

    private var armed: Armed? = null

    private val maxCacheEntries = maxCacheEntries.coerceAtLeast(1)

    /**
     * 解析并缓存一项的参数；同一项并发调用共用一次加载。
     * 加载失败不写缓存，异常抛给本次调用方，后续可重试。
     */
    suspend fun resolve(entry: TimelineEntry): OutputParameters {
        val key = entry.entryKey
        var own: CompletableDeferred<OutputParameters>? = null
        val pending: CompletableDeferred<OutputParameters> = synchronized(lock) {
            cache[key]?.let { return it }
            inFlight[key]?.let { return@synchronized it }
            CompletableDeferred<OutputParameters>().also {
                inFlight[key] = it
                own = it
            }
        }
        if (own == null) return pending.await()
        return try {
            val parameters = loader.load(entry)
            synchronized(lock) {
                cache[key] = parameters
                while (cache.size > maxCacheEntries) {
                    val eldestKey = cache.entries.iterator().next().key
                    cache.remove(eldestKey)
                }
                inFlight.remove(key)
            }
            pending.complete(parameters)
            parameters
        } catch (cancellation: CancellationException) {
            synchronized(lock) { inFlight.remove(key) }
            pending.cancel(cancellation)
            throw cancellation
        } catch (failure: Throwable) {
            synchronized(lock) { inFlight.remove(key) }
            pending.completeExceptionally(failure)
            throw failure
        }
    }

    /** 后台预取若干项的参数；单项失败不影响其余项，也不让失败逃出预取任务 */
    fun prefetch(scope: CoroutineScope, entries: List<TimelineEntry>): Job = scope.launch {
        for (entry in entries) {
            try {
                resolve(entry)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                // 预取失败留给真正需要该项时再解析并暴露错误
            }
        }
    }

    /** 武装下一项：参数落定并缓存，但输出侧仍停留在当前项，直到 [commitArmed] */
    suspend fun arm(entry: TimelineEntry): OutputParameters {
        val parameters = resolve(entry)
        synchronized(lock) { armed = Armed(entry.entryKey, parameters) }
        return parameters
    }

    /** 取消武装，不改变当前输出参数 */
    fun disarm() {
        synchronized(lock) { armed = null }
    }

    /**
     * 丢弃某一项已缓存的参数：该条目若正被提交或已武装，一并回到未落定，
     * 输出闸门随之关闭，直到调用方重新准备。用于标签改写、增益开关变化等参数源变化。
     */
    fun invalidate(entryKey: String) {
        synchronized(lock) {
            cache.remove(entryKey)
            if (committed?.entryKey == entryKey) committed = null
            if (armed?.entryKey == entryKey) armed = null
        }
    }

    /** 全量失效：清空缓存并撤掉已提交项与武装项 */
    fun invalidateAll() {
        synchronized(lock) {
            cache.clear()
            committed = null
            armed = null
        }
    }

    /**
     * 原子提交已武装的下一项参数；武装项不是 [expected] 时拒绝提交并返回 false，
     * 防止队列变化后把别的条目参数落到这一项上。
     */
    fun commitArmed(expected: TimelineEntry): Boolean = synchronized(lock) {
        val pending = armed ?: return false
        if (pending.entryKey != expected.entryKey) return false
        committed = Committed(pending.entryKey, pending.parameters)
        armed = null
        true
    }

    /** 输出侧取当前参数：只有已提交的那一项能拿到，其余一律闸门关闭 */
    fun outputFor(entry: TimelineEntry): OutputGate {
        val current = committed ?: return OutputGate.NotPrepared
        return if (current.entryKey == entry.entryKey) {
            OutputGate.Ready(current.parameters)
        } else {
            OutputGate.NotPrepared
        }
    }

    /**
     * 手动切歌或首次起播：先挂起等参数落定，再原子提交并返回。
     * 输出侧在提交前调 [outputFor] 拿到的是 NotPrepared，因此不会先响一段旧参数。
     */
    suspend fun ensureOutput(entry: TimelineEntry): OutputParameters {
        (outputFor(entry) as? OutputGate.Ready)?.let { return it.parameters }
        val parameters = resolve(entry)
        synchronized(lock) {
            committed = Committed(entry.entryKey, parameters)
            if (armed?.entryKey == entry.entryKey) armed = null
        }
        return parameters
    }

    private companion object {
        const val DEFAULT_CACHE_ENTRIES = 16
    }
}