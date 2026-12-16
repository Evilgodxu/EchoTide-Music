package com.yichao.evilgodxu.data.music.playback.engine

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.playback.AudioStreamSpec
import com.yichao.evilgodxu.data.music.playback.PCM_CODEC_NAME
import com.yichao.evilgodxu.data.music.playback.replayGainParameterLoader
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.data.music.playback.core.CoreEngineListener
import com.yichao.evilgodxu.data.music.playback.core.CoreEngineState
import com.yichao.evilgodxu.data.music.playback.core.EntryChangeReason
import com.yichao.evilgodxu.data.music.playback.core.OpenedTrackSnapshot
import com.yichao.evilgodxu.data.music.playback.core.PlayWhenReadyReason
import com.yichao.evilgodxu.data.music.playback.core.PlaybackCore
import com.yichao.evilgodxu.data.music.playback.core.TimelineEntry
import com.yichao.evilgodxu.data.music.playback.core.TimelineRepeatMode
import com.yichao.evilgodxu.data.music.playback.core.TransitionPlanner
import com.yichao.evilgodxu.data.music.playback.pipeline.AudioTrackPcmSink
import com.yichao.evilgodxu.data.music.playback.pipeline.ContainerTrackOpener
import com.yichao.evilgodxu.data.music.playback.pipeline.InProcessDecoderFactory
import com.yichao.evilgodxu.data.music.playback.pipeline.OutputRoute
import com.yichao.evilgodxu.data.music.playback.pipeline.OutputSinkRouter
import com.yichao.evilgodxu.data.music.playback.pipeline.PlaybackCoreRuntime
import com.yichao.evilgodxu.data.music.playback.pipeline.UsbExclusivePcmSink
import com.yichao.evilgodxu.data.music.playback.pipeline.androidTrackSourceOpener
import com.yichao.evilgodxu.data.music.playback.usb.UsbExclusiveSession
import com.yichao.evilgodxu.utils.ignoreFailure
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicReference

/**
 * 自研播放引擎的应用侧装配：把播放核心、提前过渡计划、解复用/解码入口、
 * 共享与 USB 独占写出端、输出选路和专用线程驱动装在一起，对服务与状态层暴露同一套接口。
 *
 * - 对服务实现 [PlaybackEngine]，`sessionPlayer` 是只读镜像状态给系统媒体会话的兼容视图；
 * - 对状态层直接驱动时间线：装载、替换、选曲、定位、循环、增益失效与片段斜坡；
 * - 引擎事件统一投递回主线程再回调监听者，应用侧无需关心引擎线程。
 */
@OptIn(UnstableApi::class)
internal class NativePlaybackEngine(
    context: Context,
    /** 音量增益开关（设置项），按条目读取标签时决定是否折算 */
    private val gainEnabled: () -> Boolean,
    /** 按 mediaId 取曲目，供增益标签读取判断是否本地源 */
    private val trackOf: (String) -> MusicTrack?,
    /** 独占会话（未接管为 null），路由与独占写出端共用 */
    private val exclusiveSession: () -> UsbExclusiveSession?,
    /** 应用自持线性音量 0..1，独占路径绕开混音器后施加 */
    private val appVolume: () -> Float,
    private val onOutputStreamChanged: (AudioStreamSpec) -> Unit,
    /** 独占试配失败（档位接不下、会话不在），已退回共享 */
    private val onExclusiveUnsupported: (Throwable) -> Unit,
    /** 独占写出途中失败，已退回共享 */
    private val onExclusiveFailed: (Throwable) -> Unit,
    private val onRouteChanged: (exclusive: Boolean) -> Unit,
) : PlaybackEngine {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val listeners = mutableListOf<EngineListener>()

    /** 写出端缓冲腾空时唤醒引擎循环；运行时建好后填入 */
    private val wakeTarget = AtomicReference<(() -> Unit)?>(null)

    /** 片段斜坡倍率，引擎线程每块读取 */
    @Volatile
    private var fadeScale = 1f

    private val planner = TransitionPlanner(
        replayGainParameterLoader(appContext, trackOf, gainEnabled)
    )
    private val core = PlaybackCore(planner)

    private val sharedSink = AudioTrackPcmSink(
        opener = com.yichao.evilgodxu.data.music.playback.pipeline.AndroidPcmTrackOpener(
            audioAttributes = android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                .build(),
            audioSessionId = 0,
            preferLowLatency = true,
        ),
        onOutputStreamChanged = onOutputStreamChanged,
        onWritable = { wakeTarget.get()?.invoke() },
    )

    private val exclusiveSink = UsbExclusivePcmSink(
        session = exclusiveSession,
        appVolume = appVolume,
        onOutputStreamChanged = onOutputStreamChanged,
    )

    private val router = OutputSinkRouter(
        shared = sharedSink,
        exclusive = exclusiveSink,
        exclusiveReady = { exclusiveSession() != null },
        onRouteChanged = { route -> onRouteChanged(route == OutputRoute.USB_EXCLUSIVE) },
        onExclusiveFailed = { failure -> onExclusiveFailed(failure) },
        onExclusiveUnsupported = { failure -> onExclusiveUnsupported(failure) },
    )

    private val runtime: PlaybackCoreRuntime = PlaybackCoreRuntime(
        core = core,
        opener = ContainerTrackOpener(androidTrackSourceOpener(appContext), InProcessDecoderFactory),
        sink = router,
        gainScale = { fadeScale },
        onTrackOpened = ::onCoreTrackOpened,
    ).also { wakeTarget.set(it.wake) }

    /** 主线程维护的队列镜像：与引擎时间线一一对应，供应用侧一致性比较与就地替换 */
    private var mirrorItems: List<MediaItem> = emptyList()
    private var mirrorEntries: List<TimelineEntry> = emptyList()
    private var mirrorIndex: Int = C.INDEX_UNSET

    @Volatile
    private var currentMediaIdValue: String? = null

    @Volatile
    private var playWhenReadyReasonForSession = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST

    private var repeatModeForSession = Player.REPEAT_MODE_ALL
    private var shuffleForSession = false
    private var durationMs: Long? = null
    private var errorForSession: androidx.media3.common.PlaybackException? = null
    private var released = false

    private val wakeLock = (appContext.getSystemService(PowerManager::class.java))?.newWakeLock(
        PowerManager.PARTIAL_WAKE_LOCK,
        "YiChaoMusic:PlaybackCore",
    )?.apply { setReferenceCounted(false) }

    @Volatile
    private var wakeLockHeld = false

    private val sessionPlayerImpl = CoreSessionPlayer(
        looper = Looper.getMainLooper(),
        snapshot = ::buildSessionSnapshot,
        onSetPlayWhenReady = { playWhenReady ->
            if (playWhenReady) setPlayWhenReady(true) else pause()
        },
        onSeek = { positionMs -> seekFromSession(positionMs) },
        onStop = { stop() },
    )

    private val positionTicker = object : Runnable {
        override fun run() {
            if (released) return
            sessionPlayerImpl.refresh()
            val active = runtime.engine.isPlayWhenReady
            if (active) mainHandler.postDelayed(this, SESSION_TICK_MS)
        }
    }

    init {
        runtime.engine.addListener(object : CoreEngineListener {
            override fun onStateChanged(state: CoreEngineState) {
                postToMain { dispatchStateChanged(state) }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: PlayWhenReadyReason) {
                postToMain {
                    playWhenReadyReasonForSession = when (reason) {
                        PlayWhenReadyReason.USER -> Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
                        PlayWhenReadyReason.END_OF_MEDIA_ITEM ->
                            Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM
                        PlayWhenReadyReason.OTHER -> Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE
                    }
                    updateWakeLock(playWhenReady)
                    listeners.toList().forEach {
                        it.onPlayWhenReadyChanged(playWhenReady, reason.toEngineReason())
                    }
                    onSessionChanged()
                }
            }

            override fun onCurrentEntryChanged(index: Int, entry: TimelineEntry, reason: EntryChangeReason) {
                postToMain {
                    if (index in mirrorEntries.indices) {
                        mirrorIndex = index
                        currentMediaIdValue = mirrorEntries[index].mediaId
                    } else {
                        currentMediaIdValue = entry.mediaId
                    }
                    listeners.toList().forEach { it.onCurrentEntryChanged(entry.mediaId, reason) }
                    onSessionChanged()
                }
            }

            override fun onError(error: Throwable) {
                postToMain {
                    errorForSession = androidx.media3.common.PlaybackException(
                        "PLAYBACK_CORE_ERROR",
                        error,
                        androidx.media3.common.PlaybackException.ERROR_CODE_UNSPECIFIED,
                    )
                    listeners.toList().forEach {
                        it.onError(errorCodeNameOf(error), error.message, error)
                    }
                    onSessionChanged()
                }
            }
        })
    }

    override val sessionPlayer: Player
        get() = sessionPlayerImpl

    override val playWhenReady: Boolean
        get() = runtime.engine.isPlayWhenReady

    override val isPlaying: Boolean
        get() = runtime.engine.isPlaying

    override val playbackState: EnginePlaybackState
        get() = runtime.engine.currentState.toEngineState()

    /** 当前条目 mediaId，应用侧据此校正当前曲目 */
    val currentMediaId: String?
        get() = currentMediaIdValue

    /** 已装载队列项（与 MediaItem 一一对应） */
    val loadedItems: List<MediaItem>
        get() = mirrorItems

    /** 已装载队列在当前时间线中的位置，未被装载为 INDEX_UNSET */
    val loadedIndex: Int
        get() = if (mirrorIndex in mirrorItems.indices) mirrorIndex else C.INDEX_UNSET

    /** 当前条目的已播放毫秒，任意线程可读 */
    fun currentPositionMs(): Long = runtime.engine.positionUs() / 1_000L

    /** 当前条目播放窗口总时长（毫秒），未知为 null */
    fun currentDurationMs(): Long? = runtime.engine.durationUs()?.div(1_000L)

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (released) return
        if (playWhenReady) {
            mainScope.launch { runCatching { runtime.engine.play() }.onFailure { onEngineActionFailed(it) } }
        } else {
            pause()
        }
    }

    override fun pause() {
        if (released) return
        mainScope.launch { runCatching { runtime.engine.pause() }.onFailure { onEngineActionFailed(it) } }
    }

    override fun stop() {
        if (released) return
        mainScope.launch { runCatching { runtime.engine.stop() }.onFailure { onEngineActionFailed(it) } }
    }

    override fun release() {
        if (released) return
        released = true
        mainHandler.removeCallbacks(positionTicker)
        updateWakeLock(false)
        // 释放要在引擎线程收尾并等它确认，独立作用域启动，不随服务作用域取消而中断
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
            ignoreFailure { runtime.engine.release() }
            ignoreFailure { runtime.close() }
        }
    }

    override fun setHoldAtItemEnd(hold: Boolean) {
        runtime.engine.setHoldAtItemEnd(hold)
    }

    override fun addListener(listener: EngineListener) {
        listeners += listener
    }

    /** 装载队列并定位到 [startIndex]；非空时进入缓冲态，起播意图由调用方随后设定 */
    suspend fun load(
        items: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
        repeat: TimelineRepeatMode,
    ): Boolean {
        if (items.isEmpty()) return false
        val entries = items.map { it.toTimelineEntry() }
        val index = startIndex.coerceIn(0, items.lastIndex)
        val loaded = runtime.engine.load(entries, index, repeat)
        if (!loaded) return false
        mirrorItems = items
        mirrorEntries = entries
        mirrorIndex = index
        currentMediaIdValue = entries[index].mediaId
        repeatModeForSession = repeat.toSessionRepeatMode()
        durationMs = null
        errorForSession = null
        if (startPositionMs > 0L) {
            runtime.engine.seekTo(startPositionMs * 1_000L)
        }
        onSessionChanged()
        return true
    }

    /** 手动选曲（播放器内切歌） */
    suspend fun select(index: Int): Boolean {
        val selected = runtime.engine.select(index)
        if (!selected) return false
        if (index in mirrorItems.indices) {
            mirrorIndex = index
            currentMediaIdValue = mirrorEntries.getOrNull(index)?.mediaId
        }
        onSessionChanged()
        return true
    }

    /** 替换整个队列：当前项按身份跟随，身份不变则不重开条目 */
    suspend fun replaceEntries(items: List<MediaItem>): Boolean {
        val entries = items.map { it.toTimelineEntry() }
        val previousId = currentMediaIdValue
        val previousKey = mirrorEntries.getOrNull(mirrorIndex)?.entryKey
        val replaced = runtime.engine.replaceEntries(entries)
        if (!replaced) return false
        mirrorItems = items
        mirrorEntries = entries
        val followedKey = previousKey?.let { key -> entries.indexOfFirst { it.entryKey == key } } ?: -1
        val followedId = previousId?.let { id -> entries.indexOfFirst { it.mediaId == id } } ?: -1
        mirrorIndex = when {
            followedKey >= 0 -> followedKey
            followedId >= 0 -> followedId
            else -> mirrorIndex.coerceIn(0, (entries.size - 1).coerceAtLeast(0))
        }
        currentMediaIdValue = mirrorEntries.getOrNull(mirrorIndex)?.mediaId
        onSessionChanged()
        return true
    }

    suspend fun seekToMs(positionMs: Long): Boolean {
        val seeked = runtime.engine.seekTo(positionMs.coerceAtLeast(0L) * 1_000L)
        if (seeked) onSessionChanged()
        return seeked
    }

    /** 循环方式（列表循环/单曲循环/不循环），下一块输出前生效 */
    fun setCycleMode(mode: TimelineRepeatMode) {
        runtime.engine.setRepeatMode(mode)
        repeatModeForSession = mode.toSessionRepeatMode()
        onSessionChanged()
    }

    fun setShuffleEnabled(enabled: Boolean) {
        shuffleForSession = enabled
        onSessionChanged()
    }

    /** 增益开关变化或标签改写后全量作废输出参数，输出闸门关闭直到重新落定 */
    fun invalidateGains() {
        runtime.engine.invalidateAllOutputs()
    }

    /** 片段淡入淡出倍率，引擎线程下一块生效 */
    fun setFadeScale(scale: Float) {
        fadeScale = scale.coerceIn(0f, 1f)
    }

    /** 重新评估输出选路；发生换路返回 true，[reseek] 为真时回到换路前位置 */
    suspend fun refreshOutputRoute(reseek: Boolean): Boolean {
        val switched = runtime.engine.refreshOutputRoute(reseek)
        if (switched) onSessionChanged()
        return switched
    }

    private fun onSessionChanged() {
        sessionPlayerImpl.refresh()
        if (runtime.engine.isPlayWhenReady) {
            mainHandler.removeCallbacks(positionTicker)
            mainHandler.postDelayed(positionTicker, SESSION_TICK_MS)
        }
    }

    private fun buildSessionSnapshot(): CoreSessionPlayer.Snapshot {
        val engine = runtime.engine
        val duration = engine.durationUs()?.div(1_000L) ?: durationMs
        val position = engine.positionUs() / 1_000L
        val itemDuration = mirrorItems.getOrNull(mirrorIndex)?.mediaMetadata?.durationMs
        return CoreSessionPlayer.Snapshot(
            playlist = mirrorItems,
            currentIndex = if (mirrorItems.isEmpty()) C.INDEX_UNSET else mirrorIndex.coerceIn(0, mirrorItems.lastIndex),
            playWhenReady = engine.isPlayWhenReady,
            playWhenReadyReason = playWhenReadyReasonForSession,
            playbackState = engine.currentState.toSessionState(),
            repeatMode = repeatModeForSession,
            shuffleEnabled = shuffleForSession,
            positionMs = position,
            durationMs = duration ?: itemDuration?.takeIf { it > 0L },
            bufferedPositionMs = position,
            error = errorForSession,
        )
    }

    private fun seekFromSession(positionMs: Long) {
        mainScope.launch { runCatching { seekToMs(positionMs) }.onFailure { onEngineActionFailed(it) } }
    }

    private fun onCoreTrackOpened(snapshot: OpenedTrackSnapshot?) {
        postToMain {
            if (snapshot == null) {
                durationMs = null
                return@postToMain
            }
            durationMs = runtime.engine.durationUs()?.div(1_000L)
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

    private fun mimeOfFormat(format: com.yichao.evilgodxu.data.music.playback.container.AudioStreamFormat): String =
        when (format) {
            is com.yichao.evilgodxu.data.music.playback.container.PcmStreamFormat -> "audio/raw"
            is com.yichao.evilgodxu.data.music.playback.container.FlacStreamFormat -> "audio/flac"
            is com.yichao.evilgodxu.data.music.playback.container.AlacStreamFormat -> "audio/alac"
            is com.yichao.evilgodxu.data.music.playback.container.Mp3StreamFormat -> "audio/mpeg"
            is com.yichao.evilgodxu.data.music.playback.container.AacStreamFormat -> "audio/mp4a-latm"
            is com.yichao.evilgodxu.data.music.playback.container.OpusStreamFormat -> "audio/opus"
            is com.yichao.evilgodxu.data.music.playback.container.VorbisStreamFormat -> "audio/vorbis"
            is com.yichao.evilgodxu.data.music.playback.container.AmrStreamFormat -> "audio/amr"
        }

    private fun updateWakeLock(active: Boolean) {
        val lock = wakeLock ?: return
        if (active == wakeLockHeld) return
        wakeLockHeld = active
        ignoreFailure { if (active) lock.acquire() else lock.release() }
    }

    private fun dispatchStateChanged(state: CoreEngineState) {
        listeners.toList().forEach { it.onPlaybackStateChanged(state.toEngineState()) }
        onSessionChanged()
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

    private fun CoreEngineState.toSessionState(): Int = when (this) {
        CoreEngineState.IDLE -> Player.STATE_IDLE
        CoreEngineState.BUFFERING -> Player.STATE_BUFFERING
        CoreEngineState.READY -> Player.STATE_READY
        CoreEngineState.ENDED -> Player.STATE_ENDED
    }

    private fun PlayWhenReadyReason.toEngineReason(): PlayWhenReadyChangeReason = when (this) {
        PlayWhenReadyReason.USER -> PlayWhenReadyChangeReason.USER
        PlayWhenReadyReason.END_OF_MEDIA_ITEM -> PlayWhenReadyChangeReason.END_OF_MEDIA_ITEM
        PlayWhenReadyReason.OTHER -> PlayWhenReadyChangeReason.OTHER
    }

    private fun TimelineRepeatMode.toSessionRepeatMode(): Int = when (this) {
        TimelineRepeatMode.ONE -> Player.REPEAT_MODE_ONE
        TimelineRepeatMode.OFF -> Player.REPEAT_MODE_OFF
        TimelineRepeatMode.ALL -> Player.REPEAT_MODE_ALL
    }

    private fun MediaItem.toTimelineEntry(): TimelineEntry {
        val clip = clippingConfiguration
        val startMs = clip.startPositionMs.takeIf { it > 0L && it != C.TIME_END_OF_SOURCE }
        val endMs = clip.endPositionMs.takeIf { it >= 0L && it != C.TIME_END_OF_SOURCE }
        return TimelineEntry(
            mediaId = mediaId,
            sourceKey = localConfiguration?.uri?.toString().orEmpty(),
            clipStartMs = startMs,
            clipEndMs = endMs,
        )
    }

    private fun errorCodeNameOf(error: Throwable): String =
        error::class.simpleName?.uppercase() ?: "PLAYBACK_CORE_ERROR"

    private companion object {
        const val SESSION_TICK_MS = 500L
    }
}