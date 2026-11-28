package com.yichao.evilgodxu.data.music.playback

import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * 线程调度优先级：有截止期落在毫秒级的那几条线程，统一提到音频档（nice -19）。
 *
 * 提的是**线程**，不是进程：nice 每线程一份，调度判定只看线程自己那一级，进程在不在前台不参与其中。
 * 故不存在「退到后台再提」这一步——播放线程与送流线程若停在默认级，熄屏、别的应用一起启动都足以让它们
 * 误期，而误期即断流。提到音频档在前台也不会挤掉界面：界面那条线程是显示档，本来就比音频低。
 *
 * 上界就是音频档：本应用没有任何一条线程需要比它更急，再高一级便是与系统音频服务抢时间。
 *
 * 提不上去不是致命错误：进程的 nice 下限可能不允许负值，那时链路退回默认级的脆弱状态，照常运行。
 */
internal object ThreadPriority {

    /** 音频档，与平台 ANDROID_PRIORITY_AUDIO 同值 */
    const val AUDIO = Process.THREAD_PRIORITY_AUDIO

    /**
     * 媒体3 播放线程的线程名。
     * 本应用的播放、解码、写轨与时间同步都在这条线上，等它空闲就是等整条播放链路。
     */
    private const val PLAYBACK_THREAD_NAME = "ExoPlayer:Playback"

    /** 线程还没跑起来时隔这么久再看一次 */
    private const val REQUEST_RETRY_MS = 50L

    /** 线程迟迟不出现就作罢的期限 */
    private const val REQUEST_GIVE_UP_MS = 10_000L

    /** 已提上去的线程，避免重复找与重复提 */
    private val raised = ConcurrentHashMap.newKeySet<Int>()

    private val mainHandler = Handler(Looper.getMainLooper())

    /** 把当前线程提到 [priority]，返回是否成功 */
    fun raiseCurrentTo(priority: Int = AUDIO): Boolean = runCatching {
        Process.setThreadPriority(Process.myTid(), priority)
    }.isSuccess

    /**
     * 把 [tid] 提到 [priority]，不是当前线程也提。
     *
     * 线程尚未被调度或已退出时按失败返回，是否重试由调用方决定。
     */
    fun raise(tid: Int, priority: Int = AUDIO): Boolean {
        if (tid <= 0) return false
        return runCatching { Process.setThreadPriority(tid, priority) }.isSuccess
    }

    /**
     * 立即把媒体3 播放线程提到音频档；已提过则直接返回成功。
     *
     * 它建在 media3 自己的 HandlerThread 里，本应用拿不到 Thread 对象，只能按线程名在 /proc 里找。
     * 播放线程停在默认级时，主线程一忙（重组、封面作色）它就跟着挨饿，而它一饿就轮到音频轨被抽干。
     */
    fun ensurePlaybackThreadRaised(): Boolean {
        if (raised.any { isAlive(it) }) return true
        val tid = findTid(PLAYBACK_THREAD_NAME) ?: return false
        if (!raise(tid)) return false
        raised += tid
        return true
    }

    /**
     * 播放线程还没跑起来时就等它：建线之后要跑起来才在 /proc 里可见。
     * 拿到即停，拿不到也不影响播放。
     */
    fun ensurePlaybackThreadRaisedEventually() {
        if (ensurePlaybackThreadRaised()) return
        val deadline = SystemClock.elapsedRealtime() + REQUEST_GIVE_UP_MS
        mainHandler.postDelayed(object : Runnable {
            override fun run() {
                if (ensurePlaybackThreadRaised()) return
                if (SystemClock.elapsedRealtime() >= deadline) return
                mainHandler.postDelayed(this, REQUEST_RETRY_MS)
            }
        }, REQUEST_RETRY_MS)
    }

    private fun isAlive(tid: Int): Boolean = File("/proc/self/task/$tid").exists()

    /** 按线程名找 tid，找不到为 null */
    private fun findTid(name: String): Int? = runCatching {
        File("/proc/self/task").listFiles().orEmpty().firstNotNullOfOrNull { taskDir ->
            val threadName = runCatching { File(taskDir, "comm").readText().trim() }
                .getOrNull()
            if (threadName == name) taskDir.name.toIntOrNull() else null
        }
    }.getOrNull()
}
