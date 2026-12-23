package com.yichao.evilgodxu.data.music.playback.core

import kotlinx.coroutines.CoroutineScope

/**
 * 自研播放核心的传输骨架（纯 Kotlin）：持有时间线与循环方式，驱动 [TransitionCoordinator]。
 *
 * 选择、切歌与自然接续都会等目标条目的输出参数落定后才返回；
 * 输出侧只能通过 [outputGate] 取当前条目的参数，未提交条目一律是 [OutputGate.NotPrepared]，
 * 因此下一首的首个输出块不可能沿用上一首的增益，也不会在参数未落定时先按满幅出块。
 *
 * 命令由引擎线程调用；空队列或没有可推进目标时命令返回 null 且不改变当前项。
 */
internal class PlaybackCore(
    private val planner: TransitionPlanner,
    private val coordinator: TransitionCoordinator = TransitionCoordinator(planner),
) {
    var timeline: PlaybackTimeline = PlaybackTimeline(emptyList(), currentIndex = 0)
        private set

    val current: TimelineEntry?
        get() = timeline.current

    /** 当前下标；空队列为 0 */
    val currentIndex: Int
        get() = timeline.currentIndex

    val repeatMode: TimelineRepeatMode
        get() = timeline.repeatMode

    /** 输出侧硬闸门：出块前按当前条目取参数；未落定即关闭，调用方不得出块 */
    fun outputGate(): OutputGate = current?.let(planner::outputFor) ?: OutputGate.NotPrepared

    /**
     * 输出侧等待当前条目参数落定：已提交立即返回，否则等重新准备并提交后返回。
     * 用于参数失效（增益开关/标签改写）后恢复出块，也是硬闸门关闭时唯一合法的等待出口。
     */
    suspend fun awaitOutput(scope: CoroutineScope): OutputParameters? {
        val entry = current ?: return null
        return when (val gate = planner.outputFor(entry)) {
            is OutputGate.Ready -> gate.parameters
            OutputGate.NotPrepared -> coordinator.enter(scope, timeline)
        }
    }

    /** 装载/替换整个队列并定位到 [startIndex]（越界钳制），同时确定循环方式 */
    suspend fun load(
        scope: CoroutineScope,
        entries: List<TimelineEntry>,
        startIndex: Int = 0,
        repeatMode: TimelineRepeatMode = timeline.repeatMode,
    ): OutputParameters? {
        timeline = PlaybackTimeline(entries, currentIndex = 0, repeatMode = repeatMode).select(startIndex)
        return coordinator.enter(scope, timeline)
    }

    /** 手动点播/切歌：立即提交目标项参数，并改为武装其后的下一项 */
    suspend fun select(scope: CoroutineScope, index: Int): OutputParameters? {
        timeline = timeline.select(index)
        return coordinator.enter(scope, timeline)
    }

    /** 手动下一首：走到队尾时仅列表循环回卷；没有目标返回 null 且停在本项 */
    suspend fun skipNext(scope: CoroutineScope): OutputParameters? {
        val index = timeline.nextIndex() ?: return null
        return select(scope, index)
    }

    /** 手动上一首：走到队首时仅列表循环回卷 */
    suspend fun skipPrevious(scope: CoroutineScope): OutputParameters? {
        val index = timeline.previousIndex() ?: return null
        return select(scope, index)
    }

    /**
     * 自然播完当前项：单曲循环留在本项，其余按时间线推进。
     * 推进到下一项时提交提前武装的参数（与后台准备共用同一次加载）；队列到头返回 null。
     */
    suspend fun advanceNaturally(scope: CoroutineScope): OutputParameters? {
        return when (val advance = timeline.naturalAdvance()) {
            is NaturalAdvance.Stay -> coordinator.enter(scope, timeline)
            is NaturalAdvance.To -> {
                timeline = timeline.select(advance.index)
                coordinator.advanceNaturally(scope, timeline)
            }
            NaturalAdvance.End -> null
        }
    }

    /** 循环方式变化：只重排后续预取与武装，当前输出参数保持不变 */
    fun setRepeatMode(scope: CoroutineScope, mode: TimelineRepeatMode) {
        if (timeline.repeatMode == mode) return
        timeline = timeline.withRepeatMode(mode)
        coordinator.update(scope, timeline)
    }

    /**
     * 替换队列（增删排序、刷新元数据）：当前项按身份跟随，丢失时按原下标钳制。
     * 当前项未变且参数已提交时只重排准备；当前项被换掉或尚未落定则重新提交。
     */
    suspend fun replaceEntries(scope: CoroutineScope, entries: List<TimelineEntry>): OutputParameters? {
        val previousKey = current?.entryKey
        timeline = timeline.withEntries(entries)
        val now = current ?: run {
            coordinator.stop()
            return null
        }
        val ready = outputGate() as? OutputGate.Ready
        if (previousKey == now.entryKey && ready != null) {
            coordinator.update(scope, timeline)
            return ready.parameters
        }
        return coordinator.enter(scope, timeline)
    }

    /** 停播或清空：取消进行中的准备并解除武装，当前已提交参数保持不变 */
    fun stop() {
        coordinator.stop()
    }

    /**
     * 全量作废输出参数：增益开关变化或标签改写后调用。
     * 当前项随之回到未落定，输出闸门关闭，须经 [awaitOutput] 重新提交后才恢复出块。
     */
    fun invalidateOutputs() {
        coordinator.stop()
        planner.invalidateAll()
    }

    /** 预解析但不提交也不触碰时间线：planner 内部自带锁，供后台预分析线程读取 B 的 ReplayGain 线性增益 */
    suspend fun previewOutput(entry: TimelineEntry): OutputParameters = planner.resolve(entry)
}