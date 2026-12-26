package com.yichao.evilgodxu.core.audio.pipeline

import com.yichao.evilgodxu.core.audio.codec.PcmEncoding
import com.yichao.evilgodxu.core.audio.engine.PcmOutputSink
import com.yichao.evilgodxu.core.audio.resample.PcmResampler
import com.yichao.evilgodxu.core.audio.resample.PcmSampleResampler
import com.yichao.evilgodxu.core.audio.resample.ResamplerFilter
import com.yichao.evilgodxu.core.common.CrashLogManager
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

private const val LOG_TAG = "SharedResamplingSink"

/** 共享输出目标采样率来源：返回当前输出混音线程的采样率；读不到或路由不可信时返回 null 表示直通 */
fun interface SharedOutputSampleRate {
    fun currentSampleRate(): Int?
}

/**
 * 共享输出的采样率对齐装饰器：源采样率与当前输出混音线程采样率不同时，先用 [PcmResampler] 搬到目标率再交给内层。
 *
 * - 目标率等于源率、读不到目标率、比例表过大或关闭时完全透传，行为与未装饰时一致；
 * - 对齐后内层轨道采样率与输出线程一致：AudioFlinger 不再重采样，也满足低延迟快路径的采样率条件；
 * - 源编码原样进入重采样核（无损保源位深、有损保持浮点），增益由内层按浮点施加；
 * - [bufferedFrames] 按源采样率帧回报，位置换算与自动过渡的既有假设不变；
 * - 曲末先把未送出的余量与重采样器尾部排空，再交给内层标记结束；冲刷一并复位重采样器与余量。
 */
class SharedResamplingSink(
    private val inner: PcmOutputSink,
    private val targetSampleRate: SharedOutputSampleRate,
    private val enabled: () -> Boolean = { true },
    /** 重采样器构造入口，单测可替换为内存实现 */
    private val resamplerFactory: (Int, Int, Int, Int) -> PcmSampleResampler =
        { inputRate, outputRate, channels, encoding ->
            PcmResampler(inputRate, outputRate, channels, encoding)
        },
    /** 是否由本装饰器承担重采样发生变化时回调（直通为 false） */
    private val onResamplingChanged: (Boolean) -> Unit = {},
) : PcmOutputSink {

    private var sourceSampleRate = 0
    private var targetRate = 0
    private var channelCount = 0
    private var sourceEncoding: PcmEncoding? = null

    private var resampler: PcmSampleResampler? = null
    private var resamplerKey: IntArray? = null

    /** 已重采样、内层尚未放行的浮点输出（目标采样率） */
    private var pendingOutput: ByteBuffer? = null

    /** [pendingOutput] 对应的源字节数，按已接纳输出帧比例折回调用方源缓冲 */
    private var pendingSourceBytes = 0

    /** 曲末尾部已交给重采样器吐尽，避免重复 drain */
    private var tailEmitted = false
    private var lastGain = 1f

    /** 最近一次对外通报的重采样归属，只在变化时回调 */
    private var reportedResampling = false

    /** 重采样输出转浮点的复用缓冲，只在没有未送出的余量时改写 */
    private var floatScratch: ByteBuffer = ByteBuffer.allocateDirect(0)

    override fun configure(sampleRate: Int, channelCount: Int, encoding: PcmEncoding) {
        resetTransient()
        this.sourceSampleRate = sampleRate
        this.channelCount = channelCount
        sourceEncoding = encoding
        val target = resolveTarget(sampleRate, channelCount)
        if (target == null) {
            dropResampler()
            inner.configure(sampleRate, channelCount, encoding)
            publishResampling(false)
            return
        }
        val prepared = runCatching { prepareResampler(sampleRate, target, channelCount, encoding) }
            .onFailure {
                CrashLogManager.logException(LOG_TAG, "重采样器建立失败，退回直通：$sampleRate → $target", it)
            }
        if (prepared.isFailure || resampler == null) {
            dropResampler()
            inner.configure(sampleRate, channelCount, encoding)
            publishResampling(false)
            return
        }
        try {
            inner.configure(target, channelCount, PcmEncoding.FLOAT)
        } catch (failure: RuntimeException) {
            // 目标率建轨失败（设备实际打不开）：放弃对齐，按源规格退回直通
            CrashLogManager.logException(LOG_TAG, "目标采样率建轨失败，退回直通：$sampleRate → $target", failure)
            dropResampler()
            inner.configure(sampleRate, channelCount, encoding)
            publishResampling(false)
            return
        }
        publishResampling(true)
    }

    override fun write(pcm: ByteBuffer, gain: Float): Int {
        val active = resampler ?: return inner.write(pcm, gain)
        lastGain = gain
        var acceptedSourceBytes = 0
        val pending = pendingOutput
        if (pending != null && pending.hasRemaining()) {
            val accepted = inner.write(pending, gain)
            if (accepted > 0) acceptedSourceBytes += advanceSource(pcm, pending, accepted / outputFrameBytes())
            if (pending.hasRemaining()) return acceptedSourceBytes
            pendingOutput = null
            if (!pcm.hasRemaining()) return acceptedSourceBytes
        }
        val sourceFrameBytes = checkNotNull(sourceEncoding).bytesPerSample * channelCount
        val frames = if (sourceFrameBytes > 0) pcm.remaining() / sourceFrameBytes else 0
        if (frames <= 0) {
            // 不足一帧的零头丢弃
            pcm.position(pcm.limit())
            return acceptedSourceBytes
        }
        val usableSourceBytes = frames * sourceFrameBytes
        val view = pcm.duplicate()
        view.position(pcm.position())
        view.limit(pcm.position() + usableSourceBytes)
        val out = convertToFloat(active.process(view))
        if (!out.hasRemaining()) {
            // 只进了重采样器历史、尚无输出帧：源块记已接纳，输出留待后续块或曲末 drain
            pcm.position(pcm.position() + usableSourceBytes)
            return acceptedSourceBytes + usableSourceBytes
        }
        pendingOutput = out
        pendingSourceBytes = usableSourceBytes
        val accepted = inner.write(out, gain)
        if (accepted > 0) acceptedSourceBytes += advanceSource(pcm, out, accepted / outputFrameBytes())
        if (!out.hasRemaining()) pendingOutput = null
        return acceptedSourceBytes
    }

    /**
     * 按内层已接纳的输出帧数折算源缓冲前进量并推进 position，返回推进的源字节数。
     * 余量清空时一次结清剩余源字节，避免重采样比例造成零头滞留。
     */
    private fun advanceSource(pcm: ByteBuffer, pending: ByteBuffer, acceptedFrames: Int): Int {
        val remainingFrames = pending.remaining() / outputFrameBytes()
        val advance = if (remainingFrames == 0) {
            pendingSourceBytes
        } else {
            (pendingSourceBytes.toLong() * acceptedFrames / (remainingFrames + acceptedFrames)).toInt()
        }
        pendingSourceBytes -= advance
        val position = min(pcm.limit(), pcm.position() + advance)
        val actual = position - pcm.position()
        pcm.position(position)
        return actual
    }

    /** 重采样交出的双精度样本转小端浮点，供内层按浮点轨打包并施加增益 */
    private fun convertToFloat(resampled: ByteBuffer): ByteBuffer {
        val sampleCount = resampled.remaining() / DOUBLE_BYTES
        if (sampleCount <= 0) {
            floatScratch.clear()
            floatScratch.limit(0)
            return floatScratch
        }
        val bytes = sampleCount * FLOAT_BYTES
        if (floatScratch.capacity() < bytes) {
            floatScratch = ByteBuffer.allocateDirect(bytes).order(ByteOrder.LITTLE_ENDIAN)
        }
        floatScratch.clear()
        val doubles = resampled.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        for (index in 0 until sampleCount) {
            floatScratch.putFloat(index * FLOAT_BYTES, doubles.getDouble(index * DOUBLE_BYTES).toFloat())
        }
        floatScratch.limit(bytes)
        return floatScratch
    }

    override fun play() = inner.play()

    override fun pause() = inner.pause()

    override fun flush() {
        inner.flush()
        resetTransient()
        resampler?.reset()
    }

    override fun beginFadeOut(durationMs: Int): Int = inner.beginFadeOut(durationMs)

    override fun armFadeIn(durationMs: Int) = inner.armFadeIn(durationMs)

    override fun clearFade() = inner.clearFade()

    override fun positionUs(): Long = inner.positionUs()

    override fun bufferedFrames(): Long {
        if (resampler == null || targetRate <= 0) return inner.bufferedFrames()
        val pendingFrames = (pendingOutput?.remaining()?.toLong() ?: 0L) / outputFrameBytes()
        return (inner.bufferedFrames() + pendingFrames) * sourceSampleRate / targetRate
    }

    override fun markEndOfStream() {
        val active = resampler
        if (active == null) {
            inner.markEndOfStream()
            return
        }
        val pending = pendingOutput
        if (pending != null && pending.hasRemaining()) {
            inner.write(pending, lastGain)
            if (pending.hasRemaining()) return
            pendingOutput = null
        }
        if (!tailEmitted) {
            tailEmitted = true
            val tail = convertToFloat(active.drain())
            if (tail.hasRemaining()) {
                pendingOutput = tail
                inner.write(tail, lastGain)
                if (tail.hasRemaining()) return
                pendingOutput = null
            }
        }
        inner.markEndOfStream()
    }

    override fun hasPendingData(): Boolean =
        pendingOutput?.hasRemaining() == true || inner.hasPendingData()

    override fun close() {
        resetTransient()
        dropResampler()
        publishResampling(false)
        inner.close()
    }

    private fun publishResampling(active: Boolean) {
        if (reportedResampling == active) return
        reportedResampling = active
        onResamplingChanged(active)
    }

    private fun resolveTarget(sampleRate: Int, channelCount: Int): Int? {
        if (sampleRate <= 0 || channelCount <= 0 || !enabled()) return null
        val target = runCatching { targetSampleRate.currentSampleRate() }.getOrNull() ?: return null
        if (target == sampleRate || target !in MIN_TARGET_RATE..MAX_TARGET_RATE) return null
        val divisor = gcd(sampleRate, target)
        val phases = target / divisor
        val taps = ResamplerFilter.tapCount(sampleRate, target)
        if (phases > MAX_PHASES || phases.toLong() * taps > MAX_COEFFICIENTS) return null
        return target
    }

    private fun prepareResampler(sampleRate: Int, target: Int, channels: Int, encoding: PcmEncoding) {
        val key = intArrayOf(sampleRate, target, channels, audioFormatEncoding(encoding))
        if (resampler == null || resamplerKey?.contentEquals(key) != true) {
            // 核在 native 持有内存，换参数时须显式释放
            resampler?.close()
            resampler = resamplerFactory(key[0], key[1], key[2], key[3])
            resamplerKey = key
        }
        resampler?.reset()
        targetRate = target
    }

    private fun resetTransient() {
        pendingOutput = null
        pendingSourceBytes = 0
        tailEmitted = false
        lastGain = 1f
    }

    private fun dropResampler() {
        resampler?.close()
        resampler = null
        resamplerKey = null
        targetRate = 0
    }

    private fun outputFrameBytes(): Int = FLOAT_BYTES * channelCount

    private companion object {
        const val FLOAT_BYTES = 4
        const val DOUBLE_BYTES = 8
        const val MIN_TARGET_RATE = 8_000
        const val MAX_TARGET_RATE = 192_000

        /** 相位行数与系数总量的上限：挡住非整数倍率导致的超长系数表 */
        const val MAX_PHASES = 1_024
        const val MAX_COEFFICIENTS = 1_000_000L

        fun gcd(a: Int, b: Int): Int {
            var x = a
            var y = b
            while (y != 0) {
                val remainder = x % y
                x = y
                y = remainder
            }
            return x
        }
    }
}