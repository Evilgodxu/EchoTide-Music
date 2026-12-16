package com.yichao.evilgodxu.data.music.playback.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 时间线与提前过渡计划之间的协调层：把「何时准备下一项」从输出侧拿掉。
 *
 * - [enter]：首次起播/手动切歌，等当前项参数落定并提交；
 * - [advanceNaturally]：自然接续，优先提交已武装的下一项，没武装好就等同一次加载落定；
 * - [update]：换队列或换循环方式，只重排后续预取与武装，不碰当前输出；
 * - [stop]：停播/清空队列，取消准备并解除武装。
 *
 * 每次重排都会废止上一次尚未完成的准备，旧任务即使在取消边缘也不能覆盖新武装。
 */
internal class TransitionCoordinator(
    private val planner: TransitionPlanner,
    private val prefetchAhead: Int = DEFAULT_PREFETCH_AHEAD,
) {
    private val lock = Any()
    private val armMutex = Mutex()
    private var prepareJob: Job? = null
    private var generation = 0L

    /** 首次起播或手动切歌：空时间线返回 null 并清空准备状态 */
    suspend fun enter(scope: CoroutineScope, timeline: PlaybackTimeline): OutputParameters? {
        val entry = timeline.current ?: run {
            stop()
            return null
        }
        val parameters = planner.ensureOutput(entry)
        reschedule(scope, timeline)
        return parameters
    }

    /**
     * 自然播完推进到 [timeline] 的当前项。
     * 已武装的下一项原子换参；未武装、武装过期或仍在加载时走 [TransitionPlanner.ensureOutput]，
     * 与后台准备共用同一次加载，不会重复读标签。
     */
    suspend fun advanceNaturally(scope: CoroutineScope, timeline: PlaybackTimeline): OutputParameters? {
        val entry = timeline.current ?: run {
            stop()
            return null
        }
        val parameters = if (planner.commitArmed(entry)) {
            (planner.outputFor(entry) as OutputGate.Ready).parameters
        } else {
            planner.ensureOutput(entry)
        }
        reschedule(scope, timeline)
        return parameters
    }

    /** 队列或循环方式变化但当前项不变：重新预取并武装新的下一项 */
    fun update(scope: CoroutineScope, timeline: PlaybackTimeline) {
        if (timeline.current == null) {
            stop()
            return
        }
        reschedule(scope, timeline)
    }

    /** 停播或清空队列：取消进行中的准备并解除武装，当前输出参数保持不变 */
    fun stop() {
        synchronized(lock) {
            generation++
            prepareJob?.cancel()
            prepareJob = null
        }
        planner.disarm()
    }

    private fun reschedule(scope: CoroutineScope, timeline: PlaybackTimeline) {
        val armTarget = naturalTarget(timeline)
        val upcoming = upcomingEntries(timeline)
        val token = synchronized(lock) {
            prepareJob?.cancel()
            generation++
            generation
        }
        // 没有可武装目标时当场撤掉旧武装，不让上一次的武装在任务派发前继续挂着
        if (armTarget == null) planner.disarm()
        val job = scope.launch {
            if (armTarget != null) arm(token, armTarget)
            if (upcoming.isNotEmpty()) planner.prefetch(this, upcoming)
        }
        synchronized(lock) {
            // 任务若已同步跑完或期间又被重排，以最新一次为准
            if (generation == token) prepareJob = job else job.cancel()
        }
    }

    private suspend fun arm(token: Long, entry: TimelineEntry) {
        try {
            planner.resolve(entry)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            // 加载失败留给真正需要该项时再解析并暴露错误
            return
        }
        armMutex.withLock {
            if (currentGeneration() != token) return
            planner.arm(entry)
            // 武装期间若被停播或重排，撤掉这次已过期的武装
            if (currentGeneration() != token) planner.disarm()
        }
    }

    private fun currentGeneration(): Long = synchronized(lock) { generation }

    /** 下一次自然接续要武装的目标；单曲循环留在本项、队列到头都无需武装 */
    private fun naturalTarget(timeline: PlaybackTimeline): TimelineEntry? = when (val advance = timeline.naturalAdvance()) {
        is NaturalAdvance.To -> timeline.entries.getOrNull(advance.index)
        is NaturalAdvance.Stay -> null
        NaturalAdvance.End -> null
    }

    /** 当前项之后的预取窗口；列表循环时从队尾回卷到队首 */
    private fun upcomingEntries(timeline: PlaybackTimeline): List<TimelineEntry> {
        if (timeline.repeatMode == TimelineRepeatMode.ONE) return emptyList()
        val entries = timeline.entries
        val index = timeline.currentIndex
        if (index !in entries.indices) return emptyList()
        val ahead = entries.subList(index + 1, entries.size)
        val wrapped = if (timeline.repeatMode == TimelineRepeatMode.ALL) entries.subList(0, index) else emptyList()
        return (ahead + wrapped).take(prefetchAhead)
    }

    private companion object {
        const val DEFAULT_PREFETCH_AHEAD = 2
    }
}