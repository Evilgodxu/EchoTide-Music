package com.yichao.evilgodxu.data.music.playback.audio
import android.media.AudioTrack
import android.media.VolumeShaper
import android.os.Handler
import android.os.Looper
import com.yichao.evilgodxu.data.music.playback.pcm.PcmConversion
import com.yichao.evilgodxu.log.CrashLogManager
import com.yichao.evilgodxu.utils.ignoreFailure
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

private const val LOG_TAG = "AudioTrackOutput"

/** AudioTrack 封装：写入、位置、欠载与异步释放 */
internal class AudioTrackOutput(
    val audioTrack: AudioTrack,
    sampleRate: Int,
) {

    class WriteException(val errorCode: Int) : Exception("AudioTrack 写入失败：$errorCode")

    private val actualSampleRate: Int = audioTrack.sampleRate.takeIf { it > 0 } ?: sampleRate

    /** 播放头按无符号 32 位读，会回绕 */
    private var lastRawHeadFrames = 0L

    /** 回绕/重置的补齐基准 */
    private var rawHeadBase = 0L

    /** 单调不减的已消费帧数 */
    private var consumedFrames = 0L

    /** 重建后首读作零点 */
    private var headNeedsBaseline = true

    private var stopped = false
    private var stoppedAtUs = 0L
    private var stoppedAtNanos = 0L
    private var endOfStreamUs = Long.MAX_VALUE

    private var released = false

    /** 缓冲可能腾出的周期回调，为空表示不注册 */
    private var writableCallback: (() -> Unit)? = null

    private val writableListener = object : AudioTrack.OnPlaybackPositionUpdateListener {
        override fun onMarkerReached(track: AudioTrack?) = Unit

        override fun onPeriodicNotification(track: AudioTrack?) {
            writableCallback?.invoke()
        }
    }

    /** 音量失败只报一次：这条路径按播放进度成百上千次调用 */
    private var volumeErrorReported = false

    /** 播放中的淡入淡出斜坡；只在输出线程碰 */
    private var fadeShaper: VolumeShaper? = null

    /** 轨道是否可用，状态须为 INITIALIZED */
    val isUsable: Boolean
        get() = !released && audioTrack.state == AudioTrack.STATE_INITIALIZED

    /** 已从设备侧消费掉的帧数，单调不减 */
    val consumedFrameCount: Long
        get() {
            if (stopped) return PcmConversion.durationUsToSampleCount(positionUs, actualSampleRate)
            val raw = audioTrack.playbackHeadPosition.toLong() and PcmConversion.UNSIGNED_INT_MASK
            if (headNeedsBaseline) {
                headNeedsBaseline = false
                lastRawHeadFrames = raw
                rawHeadBase = -raw
                consumedFrames = 0L
                return 0L
            }
            // 读数回退即回绕/重置，补齐基准
            if (raw < lastRawHeadFrames) rawHeadBase += lastRawHeadFrames - raw
            lastRawHeadFrames = raw
            consumedFrames = max(consumedFrames, raw + rawHeadBase)
            return consumedFrames
        }

    /** 设备侧已消费时长，收尾后按系统时钟模拟尾音 */
    val positionUs: Long
        get() {
            if (released) return stoppedAtUs
            if (!stopped) {
                return framesToDurationUs(consumedFrameCount)
            }
            val elapsedUs = (System.nanoTime() - stoppedAtNanos) / 1_000L
            return min(stoppedAtUs + elapsedUs, endOfStreamUs)
        }

    val bufferSizeInFrames: Int
        get() = audioTrack.bufferSizeInFrames

    val underrunCount: Int
        get() = audioTrack.underrunCount

    /** 非阻塞写，返回接受字节数；负值即轨道失效 */
    fun write(buffer: ByteBuffer): Int {
        val written = audioTrack.write(buffer, buffer.remaining(), AudioTrack.WRITE_NON_BLOCKING)
        if (written < 0) throw WriteException(written)
        return written
    }

    /** 启动轨道，返回是否成功；失败由调用方重建 */
    fun start(): Boolean {
        if (!isUsable) return false
        // play 对未初始化轨道抛异常，兜住按失败回报
        if (!runCatching { audioTrack.play() }.isSuccess) return false
        stopped = false
        return true
    }

    fun pause() {
        if (!isUsable) return
        ignoreFailure { audioTrack.pause() }
    }

    /** 标记流结束：记下停止位置并停轨 */
    fun markEndOfStream(writtenFrames: Long) {
        if (stopped || released) return
        stoppedAtUs = framesToDurationUs(consumedFrameCount)
        stoppedAtNanos = System.nanoTime()
        endOfStreamUs = framesToDurationUs(writtenFrames)
        stopped = true
        ignoreFailure { audioTrack.stop() }
    }

    fun flush() {
        if (released) return
        ignoreFailure { audioTrack.flush() }
        resetPositionTracking()
    }

    /**
     * 注册缓冲周期回调：播放头每走过约四分之一缓冲帧数通知一次，供写出循环在写不进时被唤醒。
     * 传 null 撤销。回调在平台回调线程执行，只应做轻量信号，不得阻塞。
     * 须在起播前注册（平台要求周期设置在 play 之前）。
     */
    fun setWritableCallback(callback: (() -> Unit)?) {
        if (released) return
        writableCallback = callback
        if (callback == null) {
            ignoreFailure { audioTrack.setPlaybackPositionUpdateListener(null) }
            return
        }
        val periodFrames = max(1, bufferSizeInFrames / WRITABLE_PERIOD_DIVISOR)
        ignoreFailure {
            audioTrack.setPositionNotificationPeriod(periodFrames)
            audioTrack.setPlaybackPositionUpdateListener(writableListener, writableHandler)
        }
    }

    fun setVolume(volume: Float) {
        if (released) return
        // setVolume 以错误码回报失败、不抛异常，runCatching 抓不到；失败即轨道状态已不可用
        val result = runCatching { audioTrack.setVolume(volume) }
            .getOrDefault(AudioTrack.ERROR_INVALID_OPERATION)
        if (result == AudioTrack.SUCCESS || volumeErrorReported) return
        volumeErrorReported = true
        CrashLogManager.logException(
            LOG_TAG,
            "音量未下发（错误码 $result），本次输出保持原增益",
            null,
        )
    }

    /**
     * 武装一次淡入：仅对尚未出声的轨道生效，正在出声时不打断。
     * 斜坡跟随媒体时钟，暂停中武装会等真正恢复播放才从零升起；失败则清掉残余缩放，避免轨道停在静音。
     */
    fun armFadeIn(durationMs: Int) {
        if (released || !isUsable) return
        if (audioTrack.playState == AudioTrack.PLAYSTATE_PLAYING) return
        if (!applyFade(rampConfiguration(durationMs, from = 0f, to = 1f), join = true)) clearFade()
    }

    /** 从当前音量淡出到静音；返回斜坡是否成功启动 */
    fun fadeOut(durationMs: Int): Boolean {
        if (released || !isUsable) return false
        if (audioTrack.playState != AudioTrack.PLAYSTATE_PLAYING) return false
        return applyFade(rampConfiguration(durationMs, from = 1f, to = 0f), join = true)
    }

    /** 撤掉渐变，立即回到常音量 */
    fun clearFade() {
        val current = fadeShaper ?: return
        fadeShaper = null
        ignoreFailure { current.close() }
    }

    private fun applyFade(configuration: VolumeShaper.Configuration, join: Boolean): Boolean {
        val current = fadeShaper
        if (current != null) {
            val replaced = runCatching {
                current.replace(configuration, VolumeShaper.Operation.PLAY, join)
            }.isSuccess
            if (replaced) return true
            // 旧对象已失效：丢掉后按新建立一次
            clearFade()
        }
        val created = runCatching { audioTrack.createVolumeShaper(configuration) }.getOrNull() ?: return false
        val started = runCatching { created.apply(VolumeShaper.Operation.PLAY) }.isSuccess
        if (!started) {
            ignoreFailure { created.close() }
            return false
        }
        fadeShaper = created
        return true
    }

    private fun rampConfiguration(durationMs: Int, from: Float, to: Float): VolumeShaper.Configuration =
        VolumeShaper.Configuration.Builder()
            .setInterpolatorType(VolumeShaper.Configuration.INTERPOLATOR_TYPE_LINEAR)
            .setCurve(floatArrayOf(0f, 1f), floatArrayOf(from, to))
            .setDuration(durationMs.toLong())
            .build()

    /**
     * 异步释放：先走一段线性淡出，再关轨。
     *
     * 线性增益的阶跃会在任意相位切断波形，混音器来不及收尾就是一声"啪"；
     * 平台唯一能给出斜坡的接口是 VolumeShaper，建不出来时退回阶跃并等一个混音周期。
     */
    fun release() {
        if (released) return
        released = true
        writableCallback = null
        ignoreFailure { audioTrack.setPlaybackPositionUpdateListener(null) }
        // 释放前轨道已被冲刷或停在静音，先撤掉残余渐变，再交给下面的收尾淡出
        clearFade()
        val track = audioTrack
        val shaper = runCatching { track.createVolumeShaper(FADE_OUT_CONFIGURATION) }.getOrNull()
        val fading = shaper != null && runCatching { shaper.apply(VolumeShaper.Operation.PLAY) }.isSuccess
        if (!fading) {
            // 斜坡没起来就当场回收，免得把 shaper 留在关闭路径外面
            shaper?.let { ignoreFailure { it.close() } }
            ignoreFailure { track.setVolume(0f) }
        }
        val activeShaper = shaper.takeIf { fading }
        releaseExecutor.schedule(
            {
                // flush 只在暂停或停止态生效，不先 pause 就是空操作
                ignoreFailure { track.pause() }
                ignoreFailure { track.flush() }
                ignoreFailure { activeShaper?.close() }
                ignoreFailure { track.release() }
            },
            RELEASE_DELAY_MS,
            TimeUnit.MILLISECONDS,
        )
    }

    private fun resetPositionTracking() {
        lastRawHeadFrames = 0L
        rawHeadBase = 0L
        consumedFrames = 0L
        headNeedsBaseline = true
        stopped = false
        stoppedAtUs = 0L
        stoppedAtNanos = 0L
        endOfStreamUs = Long.MAX_VALUE
    }

    private fun framesToDurationUs(frames: Long): Long =
        PcmConversion.sampleCountToDurationUs(frames, actualSampleRate)

    private companion object {
        /** 周期回调间隔取缓冲的四分之一，兼顾唤醒延迟与回调频率 */
        const val WRITABLE_PERIOD_DIVISOR = 4

        val writableHandler = Handler(Looper.getMainLooper())

        /** 淡出斜坡时长：一段可闻的过渡，又不至于拖慢切轨 */
        const val FADE_OUT_MS = 20L

        /** 斜坡走完再关轨，多留一点调度余量 */
        const val RELEASE_DELAY_MS = FADE_OUT_MS + 10L

        /** 满幅线性收到静音；斜坡只做淡出，不动其它环节 */
        val FADE_OUT_CONFIGURATION: VolumeShaper.Configuration =
            VolumeShaper.Configuration.Builder()
                .setInterpolatorType(VolumeShaper.Configuration.INTERPOLATOR_TYPE_LINEAR)
                .setCurve(floatArrayOf(0f, 1f), floatArrayOf(1f, 0f))
                .setDuration(FADE_OUT_MS)
                .build()

        val releaseExecutor = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "EchoTide:AudioTrackRelease").apply { isDaemon = true }
        }
    }
}
