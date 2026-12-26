package com.yichao.evilgodxu.core.data.playback.engine

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import com.yichao.evilgodxu.core.audio.automix.AutoMixPlanner
import com.yichao.evilgodxu.core.audio.automix.AutoMixSupport
import com.yichao.evilgodxu.core.audio.automix.BackgroundAutoMixAnalyzer
import com.yichao.evilgodxu.core.audio.automix.MixProfileStore
import com.yichao.evilgodxu.core.audio.codec.PcmEncoding
import com.yichao.evilgodxu.core.audio.engine.CoreEngineListener
import com.yichao.evilgodxu.core.audio.engine.CoreEngineState
import com.yichao.evilgodxu.core.audio.engine.EntryChangeReason
import com.yichao.evilgodxu.core.audio.engine.OpenedTrackSnapshot
import com.yichao.evilgodxu.core.audio.engine.PlayWhenReadyReason
import com.yichao.evilgodxu.core.audio.engine.PlaybackCore
import com.yichao.evilgodxu.core.audio.engine.TimelineEntry
import com.yichao.evilgodxu.core.audio.engine.TimelineRepeatMode
import com.yichao.evilgodxu.core.audio.engine.TransitionPlanner
import com.yichao.evilgodxu.core.audio.pipeline.AudioTrackPcmSink
import com.yichao.evilgodxu.core.audio.pipeline.ContainerDecoderFactory
import com.yichao.evilgodxu.core.audio.pipeline.ContainerTrackOpener
import com.yichao.evilgodxu.core.audio.pipeline.InProcessDecoderFactory
import com.yichao.evilgodxu.core.audio.pipeline.OutputRoute
import com.yichao.evilgodxu.core.audio.pipeline.OutputSinkRouter
import com.yichao.evilgodxu.core.audio.pipeline.PlaybackCoreRuntime
import com.yichao.evilgodxu.core.audio.pipeline.SharedResamplingSink
import com.yichao.evilgodxu.core.audio.pipeline.UsbExclusivePcmSink
import com.yichao.evilgodxu.core.audio.pipeline.androidTrackSourceOpener
import com.yichao.evilgodxu.core.audio.stream.AudioStreamSpec
import com.yichao.evilgodxu.core.audio.stream.PCM_CODEC_NAME
import com.yichao.evilgodxu.core.audio.usb.BitPerfectStatus
import com.yichao.evilgodxu.core.audio.usb.UsbExclusiveSession
import com.yichao.evilgodxu.core.common.ignoreFailure
import com.yichao.evilgodxu.core.data.playback.audio.replayGainParameterLoader
import com.yichao.evilgodxu.core.data.playback.queue.PlaybackQueueItem
import com.yichao.evilgodxu.core.model.MusicTrack
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 自研播放引擎的应用侧装配：把播放核心、提前过渡计划、解复用/解码入口、
 * 共享与 USB 独占写出端、输出选路和专用线程驱动装在一起，对服务与状态层暴露同一套接口。
 *
 * - 对服务实现 [PlaybackEngine]，状态变化经 [onSessionChanged] 通知系统媒体会话刷新；
 * - 对状态层直接驱动时间线：装载、替换、选曲、定位、循环与增益失效；
 * - 引擎事件统一投递回主线程再回调监听者，应用侧无需关心引擎线程。
 */
class NativePlaybackEngine(
    context: Context,
    /** 音量增益开关（设置项），按条目读取标签时决定是否折算 */
    private val gainEnabled: () -> Boolean,
    /** 按 mediaId 取曲目，供增益标签读取判断是否本地源 */
    private val trackOf: (String) -> MusicTrack?,
    /** 独占会话（未接管为 null），路由与独占写出端共用 */
    private val exclusiveSession: () -> UsbExclusiveSession?,
    /** 应用自持线性音量 0..1；null 表示硬件已承担音量，软件不再乘 */
    private val appVolume: () -> Float?,
    /** 当前是否由设备硬件音量承担输出；决定独占输出的位深余量策略 */
    private val hardwareVolumeControlled: () -> Boolean = { false },
    private val onOutputStreamChanged: (AudioStreamSpec) -> Unit,
    /** 共享输出是否由应用重采样发生变化（引擎线程回调） */
    private val onAppResamplingChanged: (Boolean) -> Unit = {},
    /** 独占直通的位完美核验结论变化 */
    private val onBitPerfectStatusChanged: (BitPerfectStatus) -> Unit = {},
    /** 独占试配失败（档位接不下、会话不在），已退回共享 */
    private val onExclusiveUnsupported: (Throwable) -> Unit,
    /** 独占写出途中失败，已退回共享 */
    private val onExclusiveFailed: (Throwable) -> Unit,
    private val onRouteChanged: (exclusive: Boolean) -> Unit,
    /** 状态、曲目或位置变化后通知系统媒体会话刷新；在主线程调用 */
    private val onSessionChanged: () -> Unit,
    /** 路由离开独占端并拆流后交还设备（在引擎线程调用）；须先于平台输出建立 */
    private val onExclusiveStopped: () -> Unit = {},
    /** 解码器装配（默认自研核优先，可注入平台优先用于对照测试） */
    private val decoderFactory: ContainerDecoderFactory = InProcessDecoderFactory,
    /** 自动过渡总开关（DataStore 同步到内存的易变值），引擎线程直接读取 */
    private val autoTransitionEnabled: () -> Boolean = { false },
    /** 自动过渡上下文准入（如定时关闭当前曲、待选起始项接管等暂不允许混音的场景） */
    private val autoTransitionContextAllowed: () -> Boolean = { true },
    /** 双路重叠混音开始或结束回调（主线程触发） */
    private val onAutoMixActiveChanged: (Boolean) -> Unit = {},
    /** 界面预览曲目变化（主线程触发），不改动引擎当前项与音频输出 */
    private val onAutoMixPreviewChanged: (com.yichao.evilgodxu.core.audio.engine.TimelineEntry?) -> Unit = {},
    private val onAutoMixHintChanged: (Boolean) -> Unit = {},
    /** 曲目混音画像缓存：预分析命中时跳过解码，临时算出的头尾段写回供复用 */
    private val mixProfileStore: MixProfileStore? = null,
) : PlaybackEngine {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val listeners = mutableListOf<EngineListener>()

    /** 写出端缓冲腾空时唤醒引擎循环；运行时建好后填入 */
    private val wakeTarget = AtomicReference<(() -> Unit)?>(null)

    private val planner = TransitionPlanner(
        replayGainParameterLoader(appContext, trackOf, gainEnabled)
    )
    private val core = PlaybackCore(planner)

    private val sharedSink = SharedResamplingSink(
        inner = AudioTrackPcmSink(
            opener = com.yichao.evilgodxu.core.audio.pipeline.AndroidPcmTrackOpener(
                audioAttributes = android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
                audioSessionId = 0,
                preferLowLatency = true,
            ),
            onOutputStreamChanged = onOutputStreamChanged,
            onWritable = { wakeTarget.get()?.invoke() },
        ),
        targetSampleRate = PrimaryOutputSampleRate(appContext),
        onResamplingChanged = onAppResamplingChanged,
    )

    private val exclusiveSink = UsbExclusivePcmSink(
        session = exclusiveSession,
        appVolume = appVolume,
        hardwareVolumeControlled = hardwareVolumeControlled,
        softwareGainActive = gainEnabled,
        onOutputStreamChanged = onOutputStreamChanged,
        onBitPerfectStatusChanged = onBitPerfectStatusChanged,
    )

    private val router = OutputSinkRouter(
        shared = sharedSink,
        exclusive = exclusiveSink,
        exclusiveReady = { exclusiveSession() != null },
        onRouteChanged = { route -> onRouteChanged(route == OutputRoute.USB_EXCLUSIVE) },
        onExclusiveFailed = { failure -> onExclusiveFailed(failure) },
        onExclusiveUnsupported = { failure -> onExclusiveUnsupported(failure) },
        onExclusiveStopped = onExclusiveStopped,
    )

    private val trackOpener = ContainerTrackOpener(androidTrackSourceOpener(appContext), decoderFactory)
    private val autoMixAnalyzer = BackgroundAutoMixAnalyzer(
        opener = trackOpener,
        previewGain = { entry -> core.previewOutput(entry).linearGain },
        profileStore = mixProfileStore,
        trackOf = { entry -> trackOf(entry.mediaId) },
    )
    private val autoMixSupport = AutoMixSupport(
        analyzer = autoMixAnalyzer,
        enabled = autoTransitionEnabled,
        pairAllowed = ::isAutoMixPairAllowed,
        routeAllowed = { router.currentRoute == OutputRoute.SHARED && exclusiveSession() == null },
        contextAllowed = autoTransitionContextAllowed,
    )

    private val runtime: PlaybackCoreRuntime = PlaybackCoreRuntime(
        core = core,
        opener = trackOpener,
        sink = router,
        onTrackOpened = ::onCoreTrackOpened,
        // 共享输出默认启用淡入淡出；USB 独占路由由选路层跳过
        fadeEnabled = { true },
        autoMixSupport = autoMixSupport,
        onAutoMixActiveChanged = { active -> mainHandler.post { onAutoMixActiveChanged(active) } },
        onAutoMixPreviewChanged = { entry -> mainHandler.post { onAutoMixPreviewChanged(entry) } },
        onAutoMixHintChanged = { active -> mainHandler.post { onAutoMixHintChanged(active) } },
    ).also { wakeTarget.set(it.wake) }

    /** 主线程维护的队列镜像：与引擎时间线一一对应，供应用侧一致性比较与就地替换 */
    @Volatile
    private var mirrorItems: List<PlaybackQueueItem> = emptyList()

    @Volatile
    private var mirrorEntries: List<TimelineEntry> = emptyList()

    @Volatile
    private var mirrorIndex: Int = INDEX_UNSET

    @Volatile
    private var currentMediaIdValue: String? = null

    private var released = false

    private val wakeLock = (appContext.getSystemService(PowerManager::class.java))?.newWakeLock(
        PowerManager.PARTIAL_WAKE_LOCK,
        "YiChaoMusic:PlaybackCore",
    )?.apply { setReferenceCounted(false) }

    @Volatile
    private var wakeLockHeld = false

    private val positionTicker = object : Runnable {
        override fun run() {
            if (released) return
            onSessionChanged()
            if (runtime.engine.isPlayWhenReady) mainHandler.postDelayed(this, SESSION_TICK_MS)
        }
    }

    init {
        runtime.engine.addListener(object : CoreEngineListener {
            override fun onStateChanged(state: CoreEngineState) {
                postToMain { dispatchStateChanged(state) }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: PlayWhenReadyReason) {
                postToMain {
                    updateWakeLock(playWhenReady)
                    listeners.toList().forEach {
                        it.onPlayWhenReadyChanged(playWhenReady, reason.toEngineReason())
                    }
                    notifySessionChanged()
                }
            }

            override fun onCurrentEntryChanged(index: Int, entry: TimelineEntry, reason: EntryChangeReason) {
                postToMain {
                    // 当前项以引擎回报的条目为准，镜像只负责对齐下标
                    if (index in mirrorEntries.indices) mirrorIndex = index
                    currentMediaIdValue = entry.mediaId
                    listeners.toList().forEach { it.onCurrentEntryChanged(entry.mediaId, reason) }
                    notifySessionChanged()
                }
            }

            override fun onError(error: Throwable) {
                postToMain {
                    listeners.toList().forEach {
                        it.onError(errorCodeNameOf(error), error.message, error)
                    }
                }
            }
        })
    }

    override val playWhenReady: Boolean
        get() = runtime.engine.isPlayWhenReady

    override val isPlaying: Boolean
        get() = runtime.engine.isPlaying

    override val playbackState: EnginePlaybackState
        get() = runtime.engine.currentState.toEngineState()

    /** 当前条目 mediaId，应用侧据此校正当前曲目 */
    val currentMediaId: String?
        get() = currentMediaIdValue

    /** 已装载队列项（与 [PlaybackQueueItem] 一一对应） */
    val loadedItems: List<PlaybackQueueItem>
        get() = mirrorItems

    /** 已装载队列在当前时间线中的位置，未被装载为 INDEX_UNSET */
    val loadedIndex: Int
        get() = if (mirrorIndex in mirrorItems.indices) mirrorIndex else INDEX_UNSET

    /** 当前条目已播放毫秒，任意线程可读 */
    fun currentPositionMs(): Long = runtime.engine.positionUs() / 1_000L

    /** 混音预览 B 的源位置（毫秒）；非混音期或无重叠为 null，只读不影响音频与当前项 */
    fun autoMixPreviewPositionMs(): Long? = runtime.engine.autoMixPreviewPositionMs()

    /** 当前条目总时长（毫秒），未知为 null */
    fun currentDurationMs(): Long? = runtime.engine.durationUs()?.div(1_000L)

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (released) return
        if (playWhenReady) {
            mainScope.launch {
                if (released) return@launch
                runCatching { runtime.engine.play() }.onFailure { onEngineActionFailed(it) }
            }
        } else {
            pause()
        }
    }

    override fun pause() {
        if (released) return
        mainScope.launch {
            if (released) return@launch
            runCatching { runtime.engine.pause() }.onFailure { onEngineActionFailed(it) }
        }
    }

    override fun stop() {
        if (released) return
        mainScope.launch {
            if (released) return@launch
            runCatching { runtime.engine.stop() }.onFailure { onEngineActionFailed(it) }
        }
    }

    override fun release() {
        if (released) return
        released = true
        ignoreFailure { autoMixAnalyzer.close() }
        mainHandler.removeCallbacks(positionTicker)
        updateWakeLock(false)
        // 释放要在引擎线程收尾并等它确认，独立作用域启动，不随服务作用域取消而中断
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
            ignoreFailure { runtime.engine.release() }
            ignoreFailure { runtime.close() }
        }
    }

    override fun setHoldAtItemEnd(hold: Boolean) {
        if (released) return
        runtime.engine.setHoldAtItemEnd(hold)
    }

    /** 自动过渡开关或上下文门变化后唤醒引擎泵，无需重建时间线 */
    fun wake() {
        if (released) return
        runtime.engine.wake()
    }

    /**
     * 一对相邻曲目是否允许自动过渡：同曲自接、同一张专辑顺序连播（保留专辑编排的曲间停顿）、
     * 元数据已知时长过短的曲目都不混。
     */
    private fun isAutoMixPairAllowed(a: TimelineEntry, b: TimelineEntry): Boolean {
        if (a.mediaId == b.mediaId) return false
        val entries = mirrorEntries
        val items = mirrorItems
        val aIdx = entries.indexOfFirst { it.entryKey == a.entryKey }
        val bIdx = entries.indexOfFirst { it.entryKey == b.entryKey }
        if (aIdx !in items.indices || bIdx !in items.indices) return false
        val aItem = items[aIdx]
        val bItem = items[bIdx]
        val albumA = aItem.metadata.albumTitle?.trim().orEmpty()
        val albumB = bItem.metadata.albumTitle?.trim().orEmpty()
        if (albumA.isNotEmpty() && albumA.equals(albumB, ignoreCase = true)) return false
        val minMs = AutoMixPlanner.MIN_TRACK_DURATION_US / 1_000L
        val aDur = aItem.metadata.durationMs ?: 0L
        val bDur = bItem.metadata.durationMs ?: 0L
        if (aDur in 1 until minMs || bDur in 1 until minMs) return false
        return true
    }

    override fun addListener(listener: EngineListener) {
        listeners += listener
    }

    /** 装载队列并定位到 [startIndex]；非空时进入缓冲态，起播意图由调用方随后设定 */
    suspend fun load(
        items: List<PlaybackQueueItem>,
        startIndex: Int,
        startPositionMs: Long,
        repeat: TimelineRepeatMode,
    ): Boolean {
        if (released || items.isEmpty()) return false
        val entries = items.map { it.toTimelineEntry() }
        val index = startIndex.coerceIn(0, items.lastIndex)
        val previous = MirrorSnapshot(mirrorItems, mirrorEntries, mirrorIndex, currentMediaIdValue)
        // 引擎装载时会即刻回报选中项，镜像须先落位，避免回调按旧队列解析当前项
        mirrorItems = items
        mirrorEntries = entries
        mirrorIndex = index
        currentMediaIdValue = entries[index].mediaId
        val loaded = runMirrorAction(previous) { runtime.engine.load(entries, index, repeat) }
        if (!loaded) return false
        if (startPositionMs > 0L) {
            val seeked = try {
                runtime.engine.seekTo(startPositionMs * 1_000L)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Throwable) {
                onEngineActionFailed(failure)
                false
            }
            if (!seeked) return false
        }
        notifySessionChanged()
        return true
    }

    /** 手动选曲（播放器内切歌） */
    suspend fun select(index: Int): Boolean {
        if (released) return false
        val previous = MirrorSnapshot(mirrorItems, mirrorEntries, mirrorIndex, currentMediaIdValue)
        if (index in mirrorItems.indices) {
            mirrorIndex = index
            currentMediaIdValue = mirrorEntries.getOrNull(index)?.mediaId
        }
        val selected = runMirrorAction(previous) { runtime.engine.select(index) }
        if (!selected) return false
        notifySessionChanged()
        return true
    }

    /** 替换整个队列：当前项按身份跟随，身份不变则不重开条目 */
    suspend fun replaceEntries(items: List<PlaybackQueueItem>): Boolean {
        if (released) return false
        val entries = items.map { it.toTimelineEntry() }
        val previous = MirrorSnapshot(mirrorItems, mirrorEntries, mirrorIndex, currentMediaIdValue)
        val previousKey = mirrorEntries.getOrNull(mirrorIndex)?.entryKey
        val followedKey = previousKey?.let { key -> entries.indexOfFirst { it.entryKey == key } } ?: -1
        val followedId = currentMediaIdValue?.let { id -> entries.indexOfFirst { it.mediaId == id } } ?: -1
        mirrorItems = items
        mirrorEntries = entries
        mirrorIndex = when {
            followedKey >= 0 -> followedKey
            followedId >= 0 -> followedId
            else -> mirrorIndex.coerceIn(0, (entries.size - 1).coerceAtLeast(0))
        }
        currentMediaIdValue = entries.getOrNull(mirrorIndex)?.mediaId
        val replaced = runMirrorAction(previous) { runtime.engine.replaceEntries(entries) }
        if (!replaced) return false
        notifySessionChanged()
        return true
    }

    // 镜像已先行落位；引擎调用失败时回滚并回报监听者，不让异常冒到调用方协程
    private suspend fun runMirrorAction(previous: MirrorSnapshot, action: suspend () -> Boolean): Boolean {
        val succeeded = try {
            action()
        } catch (cancellation: CancellationException) {
            restoreMirror(previous)
            throw cancellation
        } catch (failure: Throwable) {
            restoreMirror(previous)
            onEngineActionFailed(failure)
            return false
        }
        if (!succeeded) restoreMirror(previous)
        return succeeded
    }

    private fun restoreMirror(snapshot: MirrorSnapshot) {
        mirrorItems = snapshot.items
        mirrorEntries = snapshot.entries
        mirrorIndex = snapshot.index
        currentMediaIdValue = snapshot.mediaId
    }

    private data class MirrorSnapshot(
        val items: List<PlaybackQueueItem>,
        val entries: List<TimelineEntry>,
        val index: Int,
        val mediaId: String?,
    )

    suspend fun seekToMs(positionMs: Long): Boolean {
        if (released) return false
        val seeked = try {
            runtime.engine.seekTo(positionMs.coerceAtLeast(0L) * 1_000L)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Throwable) {
            onEngineActionFailed(failure)
            return false
        }
        if (seeked) notifySessionChanged()
        return seeked
    }

    /** 循环方式（列表循环/单曲循环/不循环），下一块输出前生效 */
    fun setCycleMode(mode: TimelineRepeatMode) {
        if (released) return
        runtime.engine.setRepeatMode(mode)
        notifySessionChanged()
    }

    /** 增益开关变化或标签改写后全量作废输出参数，输出闸门关闭直到重新落定 */
    fun invalidateGains() {
        if (released) return
        runtime.engine.invalidateAllOutputs()
    }

    /** 重新评估输出选路；发生换路返回 true，[reseek] 为真时回到换路前位置 */
    suspend fun refreshOutputRoute(reseek: Boolean): Boolean {
        if (released) return false
        val switched = try {
            runtime.engine.refreshOutputRoute(reseek)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Throwable) {
            onEngineActionFailed(failure)
            return false
        }
        if (switched) notifySessionChanged()
        return switched
    }

    /** 接管独占设备并在同一趟里改道；[claim] 在引擎线程执行 */
    suspend fun takeoverExclusive(claim: () -> Unit, reseek: Boolean = true): Boolean {
        if (released) {
            claim()
            return false
        }
        val switched = runtime.engine.takeoverExclusive(claim, reseek)
        if (switched) notifySessionChanged()
        return switched
    }

    private fun notifySessionChanged() {
        onSessionChanged()
        if (runtime.engine.isPlayWhenReady) {
            mainHandler.removeCallbacks(positionTicker)
            mainHandler.postDelayed(positionTicker, SESSION_TICK_MS)
        }
    }

    private fun onCoreTrackOpened(snapshot: OpenedTrackSnapshot?) {
        postToMain {
            if (snapshot == null) return@postToMain
            val mediaId = currentMediaIdValue
            val sampleRate = snapshot.outputSampleRate
            val channels = snapshot.channelCount
            val mime = mimeOfFormat(snapshot.format)
            val info = EngineAudioTrackInfo(
                currentToken = mediaId,
                trackCount = 1,
                selectedFormat = EngineAudioFormat(
                    mimeType = mime,
                    sampleRate = sampleRate,
                    channelCount = channels,
                    bitrate = 0,
                    averageBitrate = 0,
                ),
                firstTrackMimeType = mime,
            )
            listeners.toList().forEach { it.onTracksChanged(info) }
            listeners.toList().forEach { it.onAudioDecoderInitialized(snapshot.decoderName) }
            val spec = decodedSpecOf(snapshot)
            listeners.toList().forEach { it.onDecodedSpecChanged(spec) }
            onSessionChanged()
        }
    }

    private fun decodedSpecOf(snapshot: OpenedTrackSnapshot): AudioStreamSpec = AudioStreamSpec(
        codec = PCM_CODEC_NAME,
        sampleRate = snapshot.outputSampleRate.takeIf { it > 0 },
        bitWidth = snapshot.outputEncoding.bytesPerSample * 8,
        isFloat = snapshot.outputEncoding == PcmEncoding.FLOAT,
        channels = snapshot.channelCount.takeIf { it > 0 },
    )

    private fun mimeOfFormat(format: com.yichao.evilgodxu.core.audio.container.AudioStreamFormat): String =
        when (format) {
            is com.yichao.evilgodxu.core.audio.container.PcmStreamFormat -> "audio/raw"
            is com.yichao.evilgodxu.core.audio.container.FlacStreamFormat -> "audio/flac"
            is com.yichao.evilgodxu.core.audio.container.ApeStreamFormat -> "audio/x-ape"
            is com.yichao.evilgodxu.core.audio.container.AlacStreamFormat -> "audio/alac"
            is com.yichao.evilgodxu.core.audio.container.Mp3StreamFormat -> "audio/mpeg"
            is com.yichao.evilgodxu.core.audio.container.AacStreamFormat -> "audio/mp4a-latm"
            is com.yichao.evilgodxu.core.audio.container.OpusStreamFormat -> "audio/opus"
            is com.yichao.evilgodxu.core.audio.container.VorbisStreamFormat -> "audio/vorbis"
            is com.yichao.evilgodxu.core.audio.container.AmrStreamFormat -> "audio/amr"
            is com.yichao.evilgodxu.core.audio.container.AiffCompressedStreamFormat -> "audio/x-aiff"
        }

    private fun updateWakeLock(active: Boolean) {
        val lock = wakeLock ?: return
        if (active == wakeLockHeld) return
        wakeLockHeld = active
        if (active) acquireWakeLock(lock) else releaseWakeLock(lock)
    }

    // 唤醒锁跟随起播意图持续持有，暂停或释放时立即交还，不设超时
    @SuppressLint("WakelockTimeout")
    private fun acquireWakeLock(lock: PowerManager.WakeLock) {
        ignoreFailure { lock.acquire() }
    }

    private fun releaseWakeLock(lock: PowerManager.WakeLock) {
        ignoreFailure { lock.release() }
    }

    private fun dispatchStateChanged(state: CoreEngineState) {
        listeners.toList().forEach { it.onPlaybackStateChanged(state.toEngineState()) }
        notifySessionChanged()
    }

    private fun postToMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    private fun onEngineActionFailed(failure: Throwable) {
        if (failure is kotlinx.coroutines.CancellationException) return
        postToMain { listeners.toList().forEach { it.onError("ENGINE_COMMAND_FAILED", failure.message, failure) } }
    }

    private fun CoreEngineState.toEngineState(): EnginePlaybackState = when (this) {
        CoreEngineState.IDLE -> EnginePlaybackState.IDLE
        CoreEngineState.BUFFERING -> EnginePlaybackState.BUFFERING
        CoreEngineState.READY -> EnginePlaybackState.READY
        CoreEngineState.ENDED -> EnginePlaybackState.ENDED
    }

    private fun PlayWhenReadyReason.toEngineReason(): PlayWhenReadyChangeReason = when (this) {
        PlayWhenReadyReason.USER -> PlayWhenReadyChangeReason.USER
        PlayWhenReadyReason.END_OF_MEDIA_ITEM -> PlayWhenReadyChangeReason.END_OF_MEDIA_ITEM
        PlayWhenReadyReason.OTHER -> PlayWhenReadyChangeReason.OTHER
    }

    private fun PlaybackQueueItem.toTimelineEntry(): TimelineEntry = TimelineEntry(
        mediaId = mediaId,
        sourceKey = uri,
    )

    private fun errorCodeNameOf(error: Throwable): String =
        error::class.simpleName?.uppercase() ?: "PLAYBACK_CORE_ERROR"

    private companion object {
        const val SESSION_TICK_MS = 500L
        const val INDEX_UNSET = -1
    }
}
