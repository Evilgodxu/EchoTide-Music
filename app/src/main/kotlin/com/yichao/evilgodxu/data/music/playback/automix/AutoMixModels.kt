package com.yichao.evilgodxu.data.music.playback.automix

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToLong

internal enum class AutoMixMode {
    /** 节拍相位对齐 + WSOLA 变速不变调 + 分频交接 */
    BEAT_MATCH,

    /** 人声交接：A 保持到末句唱完再淡出，B 从首句人声前气口进入 */
    CROSSFADE,

    /** 拍速或调性不适合节拍对齐时的保底：等功率淡化 + 低频交接，不变速不叠拍 */
    EQ_CROSSFADE,
}

/** 交叉淡化增益曲线：普通等功率，或人声交接（A 唱完末句再交接给 B 人声起点） */
internal enum class AutoMixFadeCurve {
    EQUAL_POWER,
    VOCAL_HANDOFF,
}

/** 大小调估计：pitchClass 0=C，minor 区分小调，confidence 为调式模板相关系数 */
internal data class MusicalKey(
    val pitchClass: Int,
    val minor: Boolean,
    val confidence: Float,
)

/**
 * 一段音频（头段或尾段）的紧凑声学画像。
 * 所有时长坐标除 [leadingSilenceUs] / [trailingSilenceUs] 外均为曲目绝对微秒坐标。
 */
internal data class AutoMixSegmentFeatures(
    val startUs: Long,
    val segmentDurationUs: Long,
    val leadingSilenceUs: Long,
    val trailingSilenceUs: Long,
    val tempoBpm: Float,
    val tempoConfidence: Float,
    val beatPeriodUs: Long,
    /** 距 [startUs] 的第一个节拍位置（微秒，相对段起点） */
    val beatOffsetUs: Long,
    /** 距 [startUs] 的第一个小节（4 拍）起点位置（相对段起点） */
    val barOffsetUs: Long,
    val key: MusicalKey?,
    val chroma: FloatArray,
    val featureStepUs: Long,
    val rmsDb: FloatArray,
    val bassRatio: FloatArray,
    val midRatio: FloatArray,
    /** 头段检出的首句人声起点（曲目绝对微秒），未检出为 -1 */
    val firstVocalOnsetUs: Long = -1L,
    /** 尾段检出的末句唱词收尾位置（曲目绝对微秒），未检出为 -1 */
    val lastPhraseEndUs: Long = -1L,
    /** 首句人声起点置信度 0..1，供规划器决定是否裁掉前奏 */
    val firstVocalCueConfidence: Float = 0f,
) {
    val maxRmsDb: Float by lazy { rmsDb.maxOrNull() ?: -90f }

    /** 2 秒积分窗的响度上限作参照，避免拿单帧峰值与整段平均能量比较 */
    val referenceRmsDb: Float by lazy {
        val endUs = startUs + segmentDurationUs
        var best = -90.0
        var t = startUs
        while (t + 2_000_000L <= endUs) {
            best = maxOf(best, meanRmsDb(t, t + 2_000_000L).toDouble())
            t += 1_000_000L
        }
        if (best <= -89.0) maxRmsDb else best.toFloat()
    }

    fun beatTimeUs(index: Long): Long =
        startUs + beatOffsetUs + index * beatPeriodUs

    /** 小于等于 [trackTimeUs] 的最大节拍序号；无节拍网格返回 0 */
    fun beatIndexAtOrBefore(trackTimeUs: Long): Long {
        if (beatPeriodUs <= 0L) return 0L
        val gridOrigin = startUs + beatOffsetUs
        return ((trackTimeUs - gridOrigin).toDouble() / beatPeriodUs).toLong().let { raw ->
            if (gridOrigin + raw * beatPeriodUs > trackTimeUs) raw - 1L else raw
        }
    }

    fun barIndexAtOrBefore(trackTimeUs: Long): Long {
        val barPeriodUs = barPeriodUs
        if (barPeriodUs <= 0L) return 0L
        val gridOrigin = startUs + barOffsetUs
        val raw = ((trackTimeUs - gridOrigin).toDouble() / barPeriodUs).toLong()
        return if (gridOrigin + raw * barPeriodUs > trackTimeUs) raw - 1L else raw
    }

    val barPeriodUs: Long get() = beatPeriodUs * BEATS_PER_BAR

    /** 在功率域积分再换算回 dB，避免静音帧的极低 dB 把稀疏节拍段平均值拉垮 */
    fun meanRmsDb(fromTrackUs: Long, toTrackUs: Long): Float {
        if (rmsDb.isEmpty() || toTrackUs <= fromTrackUs) return -90f
        val first = frameIndexAt(fromTrackUs).coerceIn(0, rmsDb.lastIndex)
        val lastExclusive = (frameIndexAt(toTrackUs - 1L) + 1).coerceIn(first + 1, rmsDb.size)
        var powerSum = 0.0
        for (i in first until lastExclusive) powerSum += dbToPower(rmsDb[i])
        return powerToDb(powerSum / (lastExclusive - first))
    }

    /** 切点两侧一小节量级窗口的特征变化度：频带比例变化叠加响度变化 */
    fun noveltyAt(trackTimeUs: Long): Float {
        if (rmsDb.isEmpty()) return 0f
        val windowUs = (if (beatPeriodUs > 0L) beatPeriodUs * 2L else 400_000L)
            .coerceIn(200_000L, 1_200_000L)
        val before = meanFeatures(fromTrackUs = trackTimeUs - windowUs, toTrackUs = trackTimeUs)
        val after = meanFeatures(fromTrackUs = trackTimeUs, toTrackUs = trackTimeUs + windowUs)
        val loudnessDelta = kotlin.math.abs(after[0] - before[0]) / 14.0
        val bassDelta = kotlin.math.abs(after[1] - before[1]) * 4.0
        val midDelta = kotlin.math.abs(after[2] - before[2]) * 3.0
        val raw = loudnessDelta + bassDelta + midDelta
        return (raw / (1.0 + raw)).toFloat().coerceIn(0f, 1f)
    }

    private fun meanFeatures(fromTrackUs: Long, toTrackUs: Long): DoubleArray {
        if (rmsDb.isEmpty()) return doubleArrayOf(-90.0, 0.0, 0.0)
        val first = frameIndexAt(fromTrackUs).coerceIn(0, rmsDb.lastIndex)
        val last = (frameIndexAt(toTrackUs - 1L) + 1).coerceIn(first + 1, rmsDb.size)
        var powerSum = 0.0
        var bass = 0.0
        var mid = 0.0
        for (i in first until last) {
            powerSum += dbToPower(rmsDb[i])
            bass += bassRatio[i]
            mid += midRatio[i]
        }
        val count = (last - first).toDouble()
        return doubleArrayOf(powerToDb(powerSum / count).toDouble(), bass / count, mid / count)
    }

    private fun dbToPower(db: Float): Double =
        if (db <= -120f) 0.0 else Math.pow(10.0, db.toDouble() / 10.0)

    private fun powerToDb(power: Double): Float =
        if (power <= 1e-13) -120f else (10.0 * kotlin.math.log10(power)).toFloat()

    private fun frameIndexAt(trackTimeUs: Long): Int =
        ((trackTimeUs - startUs) / featureStepUs).toInt()

    override fun equals(other: Any?): Boolean = this === other
    override fun hashCode(): Int = startUs.hashCode()
}

internal const val BEATS_PER_BAR: Long = 4L

/** 调性兼容：同调、关系大小调、纯四/五度近邻 */
internal fun areMusicalKeysCompatible(a: MusicalKey, b: MusicalKey): Boolean {
    val forward = (b.pitchClass - a.pitchClass).mod(12)
    if (forward == 0) return true
    if (a.minor != b.minor) {
        // 大调的关系小调在低 3 个半音（a→小 b 前进 9），小调的关系大调在低 9 个半音（前进 3）
        return (a.minor && forward == 3) || (!a.minor && forward == 9)
    }
    return forward == 5 || forward == 7
}

internal fun chromaCosine(a: FloatArray, b: FloatArray): Float {
    if (a.size != 12 || b.size != 12) return 0f
    var dot = 0.0
    var na = 0.0
    var nb = 0.0
    for (i in 0 until 12) {
        dot += a[i] * b[i]
        na += a[i] * a[i]
        nb += b[i] * b[i]
    }
    val denom = kotlin.math.sqrt(na * nb)
    return if (denom > 1e-12) (dot / denom).toFloat() else 0f
}

internal data class AutoMixPlan(
    val mode: AutoMixMode,
    /** A 曲目绝对时间：重叠起点，BEAT_MATCH 时落在 A 节拍上 */
    val outgoingStartUs: Long,
    /** B 曲目绝对时间：重叠起点，落在 B 节拍或小节边界上 */
    val incomingStartUs: Long,
    val overlapDurationUs: Long,
    /** B 与 A 等响度交点在重叠窗口中的比例 */
    val switchFraction: Float,
    /** B 为贴合 A 速度使用的源/出采样速率比（仅 BEAT_MATCH） */
    val matchSourceRate: Float,
    /** B 相对自身 ReplayGain 的响度补偿线性增益，交接时平滑回到 1 */
    val gainTrimB: Float,
    val fadeCurve: AutoMixFadeCurve = AutoMixFadeCurve.EQUAL_POWER,
    /** VOCAL_HANDOFF 下 A 保持满音量到该进度比例（对应末句唱完时刻） */
    val outgoingHoldFraction: Float = 0f,
    /** VOCAL_HANDOFF 下 A 淡到 0 的进度比例；A 尾段余量短时提前淡完以免文件末尾硬切 */
    val outgoingFadeEndFraction: Float = 1f,
    /** VOCAL_HANDOFF 下 B 在该进度比例前平滑升到满音量 */
    val incomingFullFraction: Float = 1f,
) {
    /**
     * B 源媒体时间推进速率（每 1 秒重叠输出消耗的 B 源秒数）。
     * 前 80% 保持对齐速率让两曲鼓点全程咬合，A 已接近淡完的最后 20% 再平滑回到原速，
     * 交接后 B 接着以自身原速播放，不会留下持续变速或突然跳速。
     */
    fun sourceRateAt(progress: Float): Float {
        if (mode != AutoMixMode.BEAT_MATCH) return 1f
        val p = progress.coerceIn(0f, 1f)
        if (p <= RATE_HOLD_UNTIL) return matchSourceRate
        val rampSpan = RATE_RAMP_END - RATE_HOLD_UNTIL
        val u = ((p - RATE_HOLD_UNTIL) / rampSpan).coerceIn(0f, 1f)
        val smooth = u * u * (3f - 2f * u)
        return matchSourceRate + (1f - matchSourceRate) * smooth
    }

    /** 重叠实际开始时 B 源时间的推进速率，用于按接缝偏移把 B 起点同步平移 */
    val sourceRateAtStart: Float
        get() = if (mode == AutoMixMode.BEAT_MATCH) matchSourceRate else 1f

    /**
     * 以实际写出接缝 [seamUs] 为重叠起点重定位计划。写出端按包推进，接缝与规划起点之间总有小幅量化偏差；
     * 直接改写 A 起点会让两曲的音乐锚点错位，这里改为把 A 起点对齐到接缝，并把 B 源起点按同一时间差反向平移，
     * 使「A 的锚点与 B 的锚点在输出时间轴上重合」这件事不随接缝偏差变化。
     */
    fun realignedToSeam(seamUs: Long): AutoMixPlan {
        val deltaUs = outgoingStartUs - seamUs
        if (deltaUs == 0L) return this
        val shiftUs = kotlin.math.round(deltaUs * sourceRateAtStart.toDouble()).toLong()
        return copy(
            outgoingStartUs = seamUs,
            // B 起点已贴近文件头（≤ 接缝量化偏差）时只能夹到 0，剩余误差不超过一个缓冲包的时长
            incomingStartUs = (incomingStartUs - shiftUs).coerceAtLeast(0L),
        )
    }

    /** 输出到第 [outputFrames] 帧时，B 源时间相对重叠起点累计推进的微秒（按速率曲线精确积分） */
    fun bSourceAdvanceUsAt(outputFrames: Long, sampleRate: Int, outputDurationUs: Long): Long {
        if (outputFrames <= 0L || sampleRate <= 0 || outputDurationUs <= 0L) return 0L
        val progress = (outputFrames.toDouble() * 1_000_000.0 / (sampleRate.toDouble() * outputDurationUs))
            .coerceIn(0.0, 1.0)
        return (outputDurationUs * rateIntegralAt(progress)).roundToLong()
    }

    private fun rateIntegralAt(p: Double): Double {
        if (mode != AutoMixMode.BEAT_MATCH) return p
        val hold = RATE_HOLD_UNTIL.toDouble()
        val rampEnd = RATE_RAMP_END.toDouble()
        val r0 = matchSourceRate.toDouble()
        if (p <= hold) return p * r0
        val holdIntegral = hold * r0
        if (p <= rampEnd) {
            val rampSpan = rampEnd - hold
            val uNorm = (p - hold) / rampSpan
            // smoothstep 3u²-2u³ 的不定积分是 u³ - u⁴/2，终点积分恰为 0.5
            val smoothIntegralNorm = uNorm * uNorm * uNorm - 0.5 * uNorm * uNorm * uNorm * uNorm
            val integralDuringRamp = r0 * (p - hold) + (1.0 - r0) * rampSpan * smoothIntegralNorm
            return holdIntegral + integralDuringRamp
        }
        val rampSpan = rampEnd - hold
        val fullRampIntegral = rampSpan * (1.0 + r0) * 0.5
        return holdIntegral + fullRampIntegral + (p - rampEnd)
    }

    companion object {
        internal val RATE_HOLD_UNTIL: Float = 0.8f
        internal val RATE_RAMP_END: Float = 1.0f
    }
}

internal fun expDb(db: Double): Float = exp(db * 0.11512925464970228).toFloat()
internal fun dbOf(amplitude: Double): Float = (20.0 * (ln(amplitude.coerceAtLeast(1e-9))) / ln(10.0)).toFloat()
