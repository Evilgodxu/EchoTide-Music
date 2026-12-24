package com.yichao.evilgodxu.data.music.playback.pipeline

import android.os.Process
import com.yichao.evilgodxu.data.music.playback.core.CorePlaybackEngine
import com.yichao.evilgodxu.data.music.playback.core.OpenedTrackSnapshot
import com.yichao.evilgodxu.data.music.playback.core.PcmOutputSink
import com.yichao.evilgodxu.data.music.playback.core.PlaybackCore
import com.yichao.evilgodxu.data.music.playback.core.TrackOpener
import com.yichao.evilgodxu.utils.ignoreFailure
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * 自研播放引擎的生产线程驱动：引擎循环、解复用、解码与写出都在同一条专用线程上串行执行。
 *
 * - 专用线程建即提为音频优先级，不再按线程名去 /proc 里找旧播放线程；
 * - 外部线程只经引擎公开方法投递命令；[wake] 供写出端在缓冲腾空时提前唤醒等待可写的循环，
 *   可在任意线程调用且只置信号；
 * - [close] 先停引擎循环并释放写出端，再停驱动线程。
 */
internal class PlaybackCoreRuntime(
    core: PlaybackCore,
    opener: TrackOpener,
    sink: PcmOutputSink,
    threadName: String = DEFAULT_THREAD_NAME,
    enterThread: () -> Unit = ::raiseAudioPriority,
    /** 当前条目打开/关闭时的规格快照回报，在引擎线程触发 */
    onTrackOpened: (OpenedTrackSnapshot?) -> Unit = {},
    /** 是否启用切歌/暂停/恢复的淡入淡出 */
    fadeEnabled: () -> Boolean = { false },
    autoMixSupport: com.yichao.evilgodxu.data.music.playback.automix.AutoMixSupport? = null,
    onAutoMixActiveChanged: (Boolean) -> Unit = {},
    onAutoMixPreviewChanged: (com.yichao.evilgodxu.data.music.playback.core.TimelineEntry?) -> Unit = {},
    onAutoMixHintChanged: (Boolean) -> Unit = {},
) : AutoCloseable {

    private val executor: ExecutorService = Executors.newSingleThreadExecutor { task ->
        Thread({
            // 提优先级失败不影响播放，按默认级继续；必须在新建线程内执行
            ignoreFailure { enterThread() }
            task.run()
        }, threadName).apply { isDaemon = true }
    }

    private val dispatcher: ExecutorCoroutineDispatcher = executor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    val engine: CorePlaybackEngine = CorePlaybackEngine(
        core = core,
        opener = opener,
        sink = sink,
        scope = scope,
        trackOpenedListener = onTrackOpened,
        fadeEnabled = fadeEnabled,
        autoMixSupport = autoMixSupport,
        onAutoMixActiveChanged = onAutoMixActiveChanged,
        onAutoMixPreviewChanged = onAutoMixPreviewChanged,
        onAutoMixHintChanged = onAutoMixHintChanged,
    )

    /** 写出端缓冲腾空时的唤醒入口，任意线程可调 */
    val wake: () -> Unit = engine::wake

    /** 关闭引擎并停掉驱动线程，重复调用无副作用 */
    override fun close() {
        engine.close()
        scope.cancel()
        dispatcher.close()
    }

    companion object {
        /** 驱动线程名，与旧 ExoPlayer 播放线程区分 */
        const val DEFAULT_THREAD_NAME = "EchoTide:PlaybackCore"
    }
}

/** 驱动线程自身的音频优先级入口（按线程设置，不依赖线程名查找） */
private fun raiseAudioPriority() {
    Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
}