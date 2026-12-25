package com.yichao.evilgodxu.data.music.playback.automix

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/** 向混音器提供交错 Float PCM；只在曲末/流尾返回小于 maxFrames 的数量 */
internal fun interface FloatFrameSource {
    fun readFrames(out: FloatArray, maxFrames: Int): Int
}

/**
 * 重叠窗口混音会话：纯 Kotlin、无 Android 依赖，输入与输出同采样率、同通道数（1 或 2）。
 * BEAT_MATCH 对 B 走 WSOLA：重叠前 80% 锁定 A 节拍速率，最后 20% 平滑回到 B 原速，交接后无变速残留。
 */
internal class AutoMixRenderSession(
    private val plan: AutoMixPlan,
    private val sampleRate: Int,
    private val channels: Int,
    private val outgoingGain: Float,
    private val incomingGain: Float,
    private val outgoingSource: FloatFrameSource,
    private val incomingSource: FloatFrameSource,
) {
    init {
        require(channels in 1..2) { "自动过渡只支持单声道或立体声混音" }
        require(sampleRate > 0)
    }

    private val totalFrames: Long = ((plan.overlapDurationUs * sampleRate) + 500_000L) / 1_000_000L
    val chunkFrames: Int = (sampleRate / 50).coerceIn(256, 2048) // 20ms
    private val outgoingScratch = FloatArray(chunkFrames * channels)
    private val incomingScratch = FloatArray(chunkFrames * channels)
    private val stretcher: WsolaTimeStretcher? =
        if (plan.mode == AutoMixMode.BEAT_MATCH) WsolaTimeStretcher(sampleRate, channels) else null
    private val lowFilterA = LowPassBank(cutoffHz = 200.0, sampleRate = sampleRate, channels = channels)
    private val lowFilterB = LowPassBank(cutoffHz = 200.0, sampleRate = sampleRate, channels = channels)

    var renderedFrames: Long = 0L
        private set

    val finished: Boolean get() = renderedFrames >= totalFrames

    fun bSourcePositionUsAt(audibleOutputFrames: Long, bStartSourceUs: Long): Long =
        bStartSourceUs + plan.bSourceAdvanceUsAt(audibleOutputFrames, sampleRate, plan.overlapDurationUs)

    fun renderNext(out: FloatArray): Int {
        if (finished) return 0
        val n = min(chunkFrames.toLong(), totalFrames - renderedFrames).toInt()
        val aRead = outgoingSource.readFrames(outgoingScratch, n).coerceIn(0, n)
        if (aRead < n) zeroFill(outgoingScratch, aRead * channels, n * channels)

        val bRead: Int = if (stretcher != null) {
            stretcher.pull(
                incomingScratch,
                0,
                n,
                plan.sourceRateAt(renderedFrames.toFloat() / totalFrames),
            ) { buffer, maxFrames -> incomingSource.readFrames(buffer, maxFrames) }
            n
        } else {
            val read = incomingSource.readFrames(incomingScratch, n).coerceIn(0, n)
            if (read < n) zeroFill(incomingScratch, read * channels, n * channels)
            read
        }
        if (bRead < n) zeroFill(incomingScratch, bRead * channels, n * channels)

        val s = plan.switchFraction.coerceIn(0.05f, 0.95f)
        val vocalCurve = plan.fadeCurve == AutoMixFadeCurve.VOCAL_HANDOFF
        val vocalHoldA = plan.outgoingHoldFraction.coerceIn(0f, 0.95f)
        val vocalFadeEndA = plan.outgoingFadeEndFraction.coerceIn(vocalHoldA, 1f)
        val vocalFullB = plan.incomingFullFraction.coerceIn(0.05f, 1f)
        // 等功率曲线才做分频交接；人声交接是整段跟随各自增益曲线淡入淡出，不做低频抢先
        val bandSplit = !vocalCurve
        val bassSwap = plan.mode == AutoMixMode.EQ_CROSSFADE
        for (i in 0 until n) {
            val p = (renderedFrames + i).toFloat() / totalFrames.toFloat()
            val u = if (p < s) (p / s) * 0.5f else 0.5f + 0.5f * ((p - s) / (1f - s))
            val angle = u * (Math.PI.toFloat() / 2f)
            val eqHighGainA = cos(angle)
            val eqHighGainB = sin(angle)
            val highGainA = if (vocalCurve) {
                when {
                    p <= vocalHoldA -> 1f
                    p >= vocalFadeEndA || vocalFadeEndA - vocalHoldA <= 1e-5f -> 0f
                    else -> cos(((p - vocalHoldA) / (vocalFadeEndA - vocalHoldA)) * (Math.PI.toFloat() / 2f))
                }
            } else {
                eqHighGainA
            }
            val highGainB = if (vocalCurve) {
                if (p >= vocalFullB) 1f else sin((p / vocalFullB) * (Math.PI.toFloat() / 2f))
            } else {
                eqHighGainB
            }
            // EQ_CROSSFADE 在中点前由 A 独占低频、中点后交换给 B；BEAT_MATCH 按交点 s 互补交接
            val lowGainA = if (bassSwap) {
                if (p < 0.5f) 1f else cos(((p - 0.5f) / 0.5f) * (Math.PI.toFloat() / 2f))
            } else {
                if (p < s) 1f - 0.65f * (p / s) else 0.35f * (1f - (p - s) / (1f - s))
            }
            val lowGainB = 1f - lowGainA
            val trimFactorB = (plan.gainTrimB + (1f - plan.gainTrimB) * p).coerceIn(0.2f, 5f)
            val gainA = outgoingGain
            val gainB = incomingGain * trimFactorB
            for (c in 0 until channels) {
                val idx = i * channels + c
                val a = outgoingScratch[idx] * gainA
                val b = incomingScratch[idx] * gainB
                val mixed = if (bandSplit) {
                    val aLow = lowFilterA.processLow(a, c)
                    val bLow = lowFilterB.processLow(b, c)
                    (aLow * lowGainA + (a - aLow) * highGainA) + (bLow * lowGainB + (b - bLow) * highGainB)
                } else {
                    a * highGainA + b * highGainB
                }
                out[idx] = softLimit(mixed)
            }
        }
        renderedFrames += n
        return n
    }

    private fun zeroFill(buffer: FloatArray, from: Int, until: Int) {
        for (i in from until until) buffer[i] = 0f
    }

    companion object {
        internal fun softLimit(x: Float): Float {
            val ax = abs(x)
            if (ax <= 0.85f || !ax.isFinite()) return x.coerceIn(-1f, 1f)
            val sign = if (x < 0f) -1f else 1f
            return (sign * (0.85f + 0.15f * tanh((ax - 0.85f) / 0.15f))).coerceIn(-1f, 1f)
        }
    }
}

/** 两级 Butterworth Q=1/√2 级联低通（4 阶 LR 低通）；高频取原信号减低频互补，不引入额外相位叠加 */
private class LowPassBank(
    cutoffHz: Double,
    sampleRate: Int,
    channels: Int,
) {
    private val b0: Double
    private val b1: Double
    private val b2: Double
    private val a1: Double
    private val a2: Double

    private val x1 = DoubleArray(channels)
    private val x2 = DoubleArray(channels)
    private val y1 = DoubleArray(channels)
    private val y2 = DoubleArray(channels)
    private val x1b = DoubleArray(channels)
    private val x2b = DoubleArray(channels)
    private val y1b = DoubleArray(channels)
    private val y2b = DoubleArray(channels)

    init {
        val w0 = 2.0 * Math.PI * cutoffHz / sampleRate
        val cosW = kotlin.math.cos(w0)
        val alpha = sin(w0) / (2.0 * (1.0 / sqrt(2.0)))
        val a0 = 1.0 + alpha
        b0 = (1.0 - cosW) / 2.0 / a0
        b1 = (1.0 - cosW) / a0
        b2 = (1.0 - cosW) / 2.0 / a0
        a1 = -2.0 * cosW / a0
        a2 = (1.0 - alpha) / a0
    }

    fun processLow(x: Float, channel: Int): Float {
        val xd = x.toDouble()
        val y = b0 * xd + b1 * x1[channel] + b2 * x2[channel] - a1 * y1[channel] - a2 * y2[channel]
        x2[channel] = x1[channel]
        x1[channel] = xd
        y2[channel] = y1[channel]
        y1[channel] = y
        val out = b0 * y + b1 * x1b[channel] + b2 * x2b[channel] - a1 * y1b[channel] - a2 * y2b[channel]
        x2b[channel] = x1b[channel]
        x1b[channel] = y
        y2b[channel] = y1b[channel]
        y1b[channel] = out
        return out.toFloat()
    }
}
