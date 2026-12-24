package com.yichao.evilgodxu.data.music.playback.core

import com.yichao.evilgodxu.utils.ignoreFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select

/** 引擎对外状态，对齐播放器的空闲/缓冲/就绪/播完四态 */
internal enum class CoreEngineState {
    IDLE,
    BUFFERING,
    READY,
    ENDED,
}

/** 起播意图变化原因：区分用户暂停与曲末暂停 */
internal enum class PlayWhenReadyReason {
    USER,
    END_OF_MEDIA_ITEM,
    OTHER,
}

/** 当前条目变化的原因：自然接续与手动切换在应用侧走不同的收尾流程 */
internal enum class EntryChangeReason {
    /** 装载队列 */
    LOAD,

    /** 手动点播、下一首、上一首 */
    SELECT,

    /** 当前条目自然播完推进（含曲末暂停后再次起播推进） */
    NATURAL,

    /** 队列替换后落到新条目 */
    REPLACE,
}

/** 引擎事件，均可空实现，回调在引擎线程上触发 */
internal interface CoreEngineListener {
    fun onStateChanged(state: CoreEngineState) {}

    fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: PlayWhenReadyReason) {}

    fun onCurrentEntryChanged(index: Int, entry: TimelineEntry, reason: EntryChangeReason) {}

    fun onTrackOpened(snapshot: OpenedTrackSnapshot?) {}

    fun onError(error: Throwable) {}
}

/**
 * 自研播放引擎（纯 Kotlin）：在驱动 scope 上循环调用 [PlaybackPump.pump]，把命令串行化到同一循环里执行。
 *
 * - 所有公开方法把动作投递到引擎循环再等待完成，命令与出块不会并发触碰解复用器、解码器与写出端；
 * - 输出端暂时写不进时等一次写唤醒或短暂让出，暂停时挂在唤醒信号上，不占线程空转；
 * - 队列播完或曲末暂停时先 [PcmOutputSink.markEndOfStream] 并等 [PcmOutputSink.hasPendingData] 排空，
 *   再把状态落成 ENDED（起播意图置假）或停在曲末 READY（原因 END_OF_MEDIA_ITEM）；
 * - 曲末暂停只关闭当前条目不推进时间线，再次 [play] 时按时间线推进到下一项；
 * - 出块或打开条目失败时回报 [CoreEngineListener.onError]，关闭当前条目并把状态退回 IDLE。
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class CorePlaybackEngine(
    private val core: PlaybackCore,
    opener: TrackOpener,
    private val sink: PcmOutputSink,
    private val scope: CoroutineScope,
    private val blockRetryMs: Long = DEFAULT_BLOCK_RETRY_MS,
    /** 引擎线程上条目打开/关闭的规格快照回报 */
    private val trackOpenedListener: (OpenedTrackSnapshot?) -> Unit = {},
    /** 是否启用切歌/暂停/恢复的淡入淡出；独占路由由写出端自行跳过 */
    private val fadeEnabled: () -> Boolean = { false },
    autoMixSupport: com.yichao.evilgodxu.data.music.playback.automix.AutoMixSupport? = null,
    private val onAutoMixActiveChanged: (Boolean) -> Unit = {},
    private val onAutoMixPreviewChanged: (TimelineEntry?) -> Unit = {},
    private val onAutoMixHintChanged: (Boolean) -> Unit = {},
) : AutoCloseable {

    private val commands = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val wake = Channel<Unit>(Channel.CONFLATED)

    private var listener: CoreEngineListener? = null

    /** 以下状态与快照供界面线程读取，故按易变字段发布 */
    @Volatile
    private var state: CoreEngineState = CoreEngineState.IDLE

    @Volatile
    private var playWhenReady = false

    /** 定位后的位置基准：写出端在定位冲刷后从零计，当前条目位置由此加上写出端进度 */
    @Volatile
    private var positionBaseUs = 0L

    /**
     * 换路期间对外仍报换路前的位置。
     * 换路会先拆旧输出、新输出从零计，这段窗口里直接读基准加写出端进度会得到 0；
     * 界面轮询恰好读到就会把进度重置到起点。
     */
    @Volatile
    private var routeSwitchAnchorUs: Long? = null

    /** 当前条目总时长（微秒），未知为 null */
    @Volatile
    private var durationUs: Long? = null

    @Volatile
    private var trackSnapshot: OpenedTrackSnapshot? = null

    private var holdAtItemEnd = false

    /** 队列已播完，等待重新装载、切歌或再次起播 */
    private var terminal = false

    /** 曲末暂停在当前条目末尾，等待再次起播推进或手动切歌 */
    private var holdingAtEnd = false

    /** 已调用 markEndOfStream，等待写出端排空 */
    private var draining = false
    private var drainCause: DrainCause? = null
    private var closed = false

    private val pump = PlaybackPump(
        core = core,
        opener = opener,
        sink = sink,
        scope = scope,
        onTrackOpened = ::publishTrackOpened,
        fadeInDurationMs = { if (fadeEnabled()) PlaybackFade.IN_MS else 0 },
        autoMixSupport = autoMixSupport,
        positionBaseUsProvider = { positionBaseUs },
        onAutoMixActiveChanged = onAutoMixActiveChanged,
        onAutoMixPreviewChanged = onAutoMixPreviewChanged,
        onAutoMixHintChanged = onAutoMixHintChanged,
    )

    private val loopJob: Job = scope.launch { runLoop() }

    val currentIndex: Int
        get() = core.currentIndex

    val repeatMode: TimelineRepeatMode
        get() = core.repeatMode

    /** 引擎当前状态（任意线程可读） */
    val currentState: CoreEngineState
        get() = state

    /** 起播意图（任意线程可读） */
    val isPlayWhenReady: Boolean
        get() = playWhenReady

    /** 是否真的在出声：起播意图成立且已就绪 */
    val isPlaying: Boolean
        get() = playWhenReady && state == CoreEngineState.READY

    /** 当前条目已播放位置（微秒），任意线程可读 */
    fun positionUs(): Long = routeSwitchAnchorUs
        ?: (positionBaseUs + sink.positionUs()).coerceAtLeast(0L)

    /** 混音预览 B 的源位置（毫秒），非混音期为 null；只读不影响 positionUs */
    fun autoMixPreviewPositionMs(): Long? = pump.overlapPreviewPositionMs()

    /** 当前条目总时长（微秒），未知为 null */
    fun durationUs(): Long? = durationUs

    /**
     * 全量作废已提交与已武装的输出参数：增益开关变化或标签改写后调用。
     * 输出闸门随之关闭，泵在下一块前等重新准备落定，不会沿用旧系数。
     */
    fun invalidateAllOutputs() {
        core.invalidateOutputs()
        wakeLoop()
    }

    fun addListener(listener: CoreEngineListener) {
        this.listener = listener
    }

    /** 装载/替换队列并定位到 [startIndex]，非空时进入缓冲态等待起播 */
    suspend fun load(
        entries: List<TimelineEntry>,
        startIndex: Int = 0,
        repeatMode: TimelineRepeatMode = this.repeatMode,
    ): Boolean = dispatch {
        val parameters = core.load(scope, entries, startIndex, repeatMode)
        if (parameters == null) {
            abandonEntries()
            false
        } else {
            resetPlaybackPosition(EntryChangeReason.LOAD)
            true
        }
    }

    /** 手动点播/切歌 */
    suspend fun select(index: Int): Boolean = dispatch {
        if (core.select(scope, index) == null) {
            abandonEntries()
            false
        } else {
            resetPlaybackPosition(EntryChangeReason.SELECT)
            true
        }
    }

    /** 手动下一首；没有下一首时返回 false 并停在本项 */
    suspend fun skipNext(): Boolean = dispatch {
        if (core.skipNext(scope) == null) return@dispatch false
        resetPlaybackPosition(EntryChangeReason.SELECT)
        true
    }

    /** 手动上一首；没有上一首时返回 false 并停在本项 */
    suspend fun skipPrevious(): Boolean = dispatch {
        if (core.skipPrevious(scope) == null) return@dispatch false
        resetPlaybackPosition(EntryChangeReason.SELECT)
        true
    }

    /** 替换队列：当前项身份未变时继续播放不重开条目 */
    suspend fun replaceEntries(entries: List<TimelineEntry>): Boolean = dispatch {
        val before = core.current?.entryKey
        val parameters = core.replaceEntries(scope, entries)
        if (parameters == null) {
            abandonEntries()
            false
        } else {
            terminal = false
            holdingAtEnd = false
            draining = false
            drainCause = null
            if (core.current?.entryKey != before) {
                resetPlaybackPosition(EntryChangeReason.REPLACE)
            } else if (playWhenReady) {
                sink.play()
            }
            true
        }
    }

    fun setRepeatMode(mode: TimelineRepeatMode) {
        commands.trySend {
            core.setRepeatMode(scope, mode)
            wakeLoop()
        }
        wakeLoop()
    }

    fun setHoldAtItemEnd(hold: Boolean) {
        commands.trySend {
            holdAtItemEnd = hold
            pump.holdAtItemEnd = hold
        }
        wakeLoop()
    }

    /** 起播/恢复：播完态从头重播当前项，曲末暂停态推进到下一项 */
    suspend fun play() = dispatch {
        if (holdingAtEnd) {
            holdingAtEnd = false
            if (core.advanceNaturally(scope) == null) {
                terminal = true
                setPlayWhenReady(false, PlayWhenReadyReason.END_OF_MEDIA_ITEM)
                setState(CoreEngineState.ENDED)
                return@dispatch
            }
            emitEntryChanged(EntryChangeReason.NATURAL)
        }
        terminal = false
        setPlayWhenReady(true, PlayWhenReadyReason.USER)
        // 从暂停恢复时缓冲里仍是上一刻的 PCM，由输出端把当前音量从零拉回满幅
        if (fadeEnabled()) sink.armFadeIn(PlaybackFade.IN_MS) else sink.clearFade()
        sink.play()
        if (state == CoreEngineState.ENDED || state == CoreEngineState.IDLE) {
            setState(CoreEngineState.BUFFERING)
        }
        wakeLoop()
    }

    /** 暂停：先在出声缓冲上淡出，再保留条目与已写缓冲，恢复后淡入续播 */
    suspend fun pause() = dispatch {
        fadeOutIfAudible()
        setPlayWhenReady(false, PlayWhenReadyReason.USER)
        sink.pause()
        wakeLoop()
    }

    /** 定位到 [positionUs]（微秒） */
    suspend fun seekTo(positionUs: Long): Boolean = dispatch {
        terminal = false
        val holding = holdingAtEnd
        holdingAtEnd = false
        val seeked = trySeek(positionUs)
        if (!seeked) {
            // 暂停在曲末时定位：条目已关闭，重新走一次进入再定位
            holdingAtEnd = holding
            return@dispatch false
        }
        positionBaseUs = positionUs.coerceAtLeast(0L)
        if (playWhenReady) sink.play()
        setState(CoreEngineState.BUFFERING)
        wakeLoop()
        true
    }

    /**
     * 外部唤醒引擎循环：写出端缓冲腾空或外部事件到达时调用，任意线程可调。
     * 只置唤醒信号，不直接触碰播放状态。
     */
    fun wake() {
        wakeLoop()
    }

    /**
     * 重新评估输出选路（独占开关或设备状态变化时调用）。
     * 发生换路返回 true：新输出位置从零开始，[reseek] 为真时回到换路前位置。
     * 未接入可换路输出端或路线未变时返回 false。
     */
    suspend fun refreshOutputRoute(reseek: Boolean): Boolean = dispatch {
        val switchable = sink as? ReroutableOutputSink ?: return@dispatch false
        reroute(switchable, reseek) { switchable.refreshRoute() }
    }

    /**
     * 接管独占设备并在同一趟里改道：把 [claim] 取设备放进引擎循环执行，与停住平台输出、切换路由串行。
     * 接管会解绑内核驱动，平台输出必须先停住，否则系统会把仍在播的轨道改道到别的输出继续出声。
     * 返回是否真的换了路；未接入可换路输出端时仍完成取设备并返回 false。
     */
    suspend fun takeoverExclusive(claim: () -> Unit, reseek: Boolean): Boolean = dispatch {
        val switchable = sink as? ReroutableOutputSink ?: run {
            claim()
            return@dispatch false
        }
        reroute(switchable, reseek) { switchable.takeover(claim) }
    }

    private suspend fun reroute(
        switchable: ReroutableOutputSink,
        reseek: Boolean,
        action: () -> Boolean,
    ): Boolean {
        val positionBefore = positionUs()
        var switched = false
        // 换路全程对外报换路前的位置，拆旧输出与新输出从零计的窗口不被读成 0
        pump.abortOverlap()
        routeSwitchAnchorUs = positionBefore
        try {
            if (!action()) return false
            switched = true
            // 新输出端从零计，基准挪到换路前的位置
            positionBaseUs = positionBefore
            if (reseek && positionBefore > 0L && trySeek(positionBefore)) {
                positionBaseUs = positionBefore
                if (playWhenReady) sink.play()
                setState(CoreEngineState.BUFFERING)
            }
            wakeLoop()
            return true
        } finally {
            // 定位途中重建条目会把基准归零，换路成功后统一落回换路前位置
            if (switched) positionBaseUs = positionBefore
            routeSwitchAnchorUs = null
        }
    }

    /** 停播：先淡出，再关闭当前条目并暂停输出，保留时间线与已提交参数 */
    suspend fun stop() = dispatch {
        fadeOutIfAudible()
        core.stop()
        pump.close()
        sink.pause()
        // 冲掉未播余量并让写出端位置归零，停下后进度从零计
        sink.flush()
        positionBaseUs = 0L
        terminal = false
        holdingAtEnd = false
        draining = false
        drainCause = null
        setPlayWhenReady(false, PlayWhenReadyReason.USER)
        setState(CoreEngineState.IDLE)
        wakeLoop()
    }

    override fun close() {
        closeAndCancel()
    }

    /** 关闭引擎：停掉循环并释放写出端，挂起等待引擎线程确认 */
    suspend fun release() {
        if (closed) return
        commands.trySend {
            closed = true
            ignoreFailure { core.stop() }
            ignoreFailure { pump.close() }
            ignoreFailure { sink.close() }
        }
        wakeLoop()
        loopJob.join()
    }

    private fun closeAndCancel() {
        if (closed) return
        closed = true
        ignoreFailure { core.stop() }
        ignoreFailure { pump.close() }
        ignoreFailure { sink.close() }
        loopJob.cancel()
    }

    private suspend fun <T> dispatch(action: suspend () -> T): T {
        check(!closed) { "播放引擎已关闭" }
        val result = CompletableDeferred<T>()
        commands.trySend {
            try {
                result.complete(action())
            } catch (cancellation: CancellationException) {
                result.cancel(cancellation)
            } catch (failure: Throwable) {
                result.completeExceptionally(failure)
            }
        }
        wakeLoop()
        return result.await()
    }

    /**
     * 命令路径上的定位同样可能重开条目（暂停后切项再定位、换路回到原位置），
     * 打开失败必须走 [fail] 回报 [CoreEngineListener.onError]，不能让异常逃出命令循环。
     */
    private suspend fun trySeek(positionUs: Long): Boolean {
        return try {
            pump.seekTo(positionUs)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Throwable) {
            fail(failure)
            false
        }
    }

    private suspend fun runLoop() {
        while (currentCoroutineContext().isActive) {
            try {
                runIteration()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Throwable) {
                fail(failure)
            }
            if (closed) return
        }
    }

    private suspend fun runIteration() {
        processCommands()
        if (closed) return
        if (!playWhenReady) {
            wake.receive()
            return
        }
        if (draining) {
            // 写出端收尾一次可能送不完（如独占环满时留下的尾巴余量），每轮续送直到排空
            sink.markEndOfStream()
            if (sink.hasPendingData()) {
                delay(DRAIN_POLL_MS)
                return
            }
            completeDrain()
            return
        }
        val entryBefore = core.current?.entryKey
        val result = pump.pump()
        val entryAfter = core.current
        if (entryAfter != null && entryAfter.entryKey != entryBefore) {
            emitEntryChanged(EntryChangeReason.NATURAL)
        }
        // 自动过渡交接时 B 在重叠里已播的位置包含在未重配的输出缓冲里，须在 NATURAL 归零后覆盖回去
        pump.consumePositionBaseOverrideUs()?.let { positionBaseUs = it }
        when (result) {
            PumpResult.PROGRESS -> setState(CoreEngineState.READY)
            PumpResult.WOULD_BLOCK -> awaitWritable()
            PumpResult.ENDED -> beginDrain(DrainCause.QUEUE_ENDED)
            PumpResult.HELD_AT_ITEM_END -> beginDrain(DrainCause.HELD)
        }
    }

    private suspend fun processCommands() {
        while (true) {
            val command = commands.tryReceive().getOrNull() ?: return
            command()
        }
    }

    private suspend fun awaitWritable() {
        select<Unit> {
            wake.onReceive { }
            onTimeout(blockRetryMs.coerceAtLeast(1L)) { }
        }
    }

    private fun beginDrain(cause: DrainCause) {
        draining = true
        drainCause = cause
    }

    private fun completeDrain() {
        draining = false
        when (drainCause) {
            DrainCause.QUEUE_ENDED -> {
                terminal = true
                setPlayWhenReady(false, PlayWhenReadyReason.END_OF_MEDIA_ITEM)
                setState(CoreEngineState.ENDED)
            }

            DrainCause.HELD -> {
                holdingAtEnd = true
                setPlayWhenReady(false, PlayWhenReadyReason.END_OF_MEDIA_ITEM)
                setState(CoreEngineState.READY)
            }

            null -> Unit
        }
        drainCause = null
    }

    private fun fail(failure: Throwable) {
        ignoreFailure { pump.close() }
        terminal = true
        holdingAtEnd = false
        draining = false
        drainCause = null
        setPlayWhenReady(false, PlayWhenReadyReason.OTHER)
        setState(CoreEngineState.IDLE)
        listener?.onError(failure)
    }

    /** 队列清空或没有可落定条目：关条目、清状态回到空闲 */
    private fun abandonEntries() {
        pump.close()
        terminal = false
        holdingAtEnd = false
        draining = false
        drainCause = null
        setPlayWhenReady(false, PlayWhenReadyReason.OTHER)
        setState(CoreEngineState.IDLE)
    }

    /** 切到新的当前项之后：先淡出旧曲余音，清掉播完/滞留标记，起播意图成立时继续播放并回到缓冲态 */
    private suspend fun resetPlaybackPosition(reason: EntryChangeReason) {
        fadeOutIfAudible()
        terminal = false
        holdingAtEnd = false
        draining = false
        drainCause = null
        positionBaseUs = 0L
        // 换项先冲掉旧输出缓冲：暂停态旧轨仍留着未播数据，直接 play 会把上一曲尾音放出来，
        // 等泵打开新条目重配写出端才停
        sink.flush()
        emitEntryChanged(reason)
        if (playWhenReady) sink.play()
        setState(CoreEngineState.BUFFERING)
    }

    /** 当前项换了：位置从零计、时长按新条目重算，再对外回报 */
    private fun emitEntryChanged(reason: EntryChangeReason) {
        positionBaseUs = 0L
        durationUs = computeDurationUs()
        emitCurrentEntry(reason)
    }

    private fun emitCurrentEntry(reason: EntryChangeReason) {
        val entry = core.current ?: return
        listener?.onCurrentEntryChanged(core.currentIndex, entry, reason)
    }

    private fun publishTrackOpened(snapshot: OpenedTrackSnapshot?) {
        trackSnapshot = snapshot
        // 打开条目即从条目起点开始，定位后的落点基准由 seekTo 另行写回；
        // 单曲循环回到开头时条目身份不变、不会触发换项事件，基准必须在这里归零，否则会叠上上一遍定位留下的位置
        if (snapshot != null) positionBaseUs = 0L
        durationUs = if (snapshot == null) null else computeDurationUs(snapshot)
        trackOpenedListener(snapshot)
    }

    private fun computeDurationUs(snapshot: OpenedTrackSnapshot? = null): Long? =
        (snapshot ?: trackSnapshot)?.info?.durationUs

    /** 在出声缓冲上启动淡出并等斜坡走完；未出声或独占路由时立即返回 */
    private suspend fun fadeOutIfAudible() {
        if (!fadeEnabled()) return
        val waitMs = sink.beginFadeOut(PlaybackFade.OUT_MS)
        if (waitMs > 0) delay(waitMs.toLong() + PlaybackFade.SETTLE_MS)
    }

    private fun setPlayWhenReady(value: Boolean, reason: PlayWhenReadyReason) {
        if (playWhenReady == value) return
        playWhenReady = value
        listener?.onPlayWhenReadyChanged(value, reason)
    }

    private fun setState(next: CoreEngineState) {
        if (state == next) return
        state = next
        listener?.onStateChanged(next)
    }

    private fun wakeLoop() {
        wake.trySend(Unit)
    }

    private enum class DrainCause {
        QUEUE_ENDED,
        HELD,
    }

    private companion object {
        const val DEFAULT_BLOCK_RETRY_MS = 2L
        const val DRAIN_POLL_MS = 5L
    }
}