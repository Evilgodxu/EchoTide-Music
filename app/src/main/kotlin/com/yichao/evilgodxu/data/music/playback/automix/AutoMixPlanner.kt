package com.yichao.evilgodxu.data.music.playback.automix

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.ln

/**
 * 过渡规划器：在「直接/节拍打齐混音」「回退交叉淡化」「不混」之间做保守选择。
 * 依据：Moss (2007) 的切点 t1/t2/t3、novelty 切点与 -9dB 能量门限；Mosaikbox (2024) 的 16/32 拍段落对齐、
 * 变速匹配与低频交换；Apple AutoMix 对专辑连播/不兼容曲目的回退策略。
 */
internal object AutoMixPlanner {
    const val MAX_RATE_DEVIATION = 0.08
    const val MIN_TEMPO_CONFIDENCE = 0.30f
    const val MIN_OVERLAP_SCORE = 0.42f
    const val MIN_TRACK_DURATION_US = 20_000_000L
    const val MIN_LOOKAHEAD_US = 1_500_000L
    const val MIN_FADE_DURATION_US = 2_000_000L
    const val CROSSFADE_DURATION_US = 4_000_000L

    fun plan(
        outgoing: AutoMixSegmentFeatures,
        incoming: AutoMixSegmentFeatures,
        outgoingDurationUs: Long,
        incomingDurationUs: Long,
        currentPositionUs: Long,
    ): AutoMixPlan? {
        if (outgoingDurationUs < MIN_TRACK_DURATION_US || incomingDurationUs < MIN_TRACK_DURATION_US) return null
        val segmentEndUs = outgoing.startUs + outgoing.segmentDurationUs - outgoing.trailingSilenceUs
        val aEndUs = minOf(outgoingDurationUs, segmentEndUs).coerceIn(0L, outgoingDurationUs)
        if (aEndUs - currentPositionUs < MIN_FADE_DURATION_US + 500_000L) return null

        beatMatchPlan(outgoing, incoming, outgoingDurationUs, incomingDurationUs, currentPositionUs, aEndUs)?.let {
            return it
        }
        return crossfadePlan(outgoing, incoming, incomingDurationUs, aEndUs, currentPositionUs)
    }

    /** 源 B 节拍折叠到 A 节拍后所需的源/出采样速率比（m 为 B 半速/原速/倍速折叠系数） */
    internal fun foldedSourceRate(a: AutoMixSegmentFeatures, b: AutoMixSegmentFeatures): Pair<Float, Double>? {
        if (a.beatPeriodUs <= 0L || b.beatPeriodUs <= 0L) return null
        if (a.tempoConfidence < MIN_TEMPO_CONFIDENCE || b.tempoConfidence < MIN_TEMPO_CONFIDENCE) return null
        var bestRate = 1.0
        var bestLogDist = Double.MAX_VALUE
        for (multiplier in doubleArrayOf(0.5, 1.0, 2.0)) {
            val rate = b.beatPeriodUs.toDouble() / (multiplier * a.beatPeriodUs.toDouble())
            val dist = abs(ln(rate))
            if (dist < bestLogDist) {
                bestLogDist = dist
                bestRate = rate
            }
        }
        if (abs(ln(bestRate)) > ln(1.0 + MAX_RATE_DEVIATION)) return null
        return bestRate.toFloat() to bestLogDist
    }

    private fun beatMatchPlan(
        a: AutoMixSegmentFeatures,
        b: AutoMixSegmentFeatures,
        durationAUs: Long,
        durationBUs: Long,
        currentPositionUs: Long,
        aEndUs: Long,
    ): AutoMixPlan? {
        val (rate, _) = foldedSourceRate(a, b) ?: return null
        val keyA = a.key
        val keyB = b.key
        val keysCompatible = keyA == null || keyB == null ||
            areMusicalKeysCompatible(keyA, keyB) || chromaCosine(a.chroma, b.chroma) >= 0.85f
        if (!keysCompatible) return null

        var best: Candidate? = null
        for (beats in intArrayOf(32, 16, 8)) {
            val overlapUs = beats * a.beatPeriodUs
            if (overlapUs < 3_500_000L || overlapUs > 18_000_000L) continue
            val desiredAStart = aEndUs - overlapUs
            val originA = a.startUs + a.beatOffsetUs
            val minAStart = maxOf(currentPositionUs + MIN_LOOKAHEAD_US, desiredAStart - a.beatPeriodUs / 2)
            var kA = ceil((minAStart - originA).toDouble() / a.beatPeriodUs).toLong()
            var aStart = a.beatTimeUs(kA)
            while (aStart < minAStart) {
                kA++
                aStart = a.beatTimeUs(kA)
            }
            if (aStart > desiredAStart + a.beatPeriodUs / 2) continue
            if (aStart < a.startUs || aStart + overlapUs > durationAUs - 200_000L) continue
            if (aStart + overlapUs > a.startUs + a.segmentDurationUs) continue

            val aAvgDb = a.meanRmsDb(aStart, aStart + overlapUs)
            val aSectionScore = (1f - ((a.referenceRmsDb - aAvgDb).coerceIn(0f, 16f) / 16f))
            val bContentStartUs = (b.startUs + b.leadingSilenceUs).coerceIn(0L, durationBUs)
            val minBStart = maxOf(bContentStartUs, b.startUs)
            val maxBStart = minOf(
                bContentStartUs + 28_000_000L,
                durationBUs - overlapUs - 1_500_000L,
                b.startUs + b.segmentDurationUs - overlapUs - 200_000L,
            )
            val originB = b.startUs + b.barOffsetUs
            val minBarIdx = ceil((minBStart - originB).toDouble() / b.barPeriodUs).toLong()
            val maxBarIdx = ((maxBStart - originB).toDouble() / b.barPeriodUs).toLong()
            if (maxBStart < minBStart || b.barPeriodUs <= 0L) continue
            for (barIdx in minBarIdx..maxBarIdx) {
                val bStart = originB + barIdx * b.barPeriodUs
                if (bStart < bContentStartUs || bStart < b.startUs) continue
                val bSectionDb = b.meanRmsDb(bStart, bStart + overlapUs)
                // 新异度/响度规则：避免把 B 的极弱氛围引子直接抬进来盖过 A 的副歌尾
                if (bSectionDb < b.referenceRmsDb - 10f) continue

                val phraseScore = when {
                    barIdx.mod(8L) == 0L -> 0.30f
                    barIdx.mod(4L) == 0L -> 0.22f
                    barIdx.mod(2L) == 0L -> 0.14f
                    else -> 0.06f
                }
                val switchNovelty = b.noveltyAt(bStart + overlapUs / 2)
                val energyScore = 1f - ((b.referenceRmsDb - bSectionDb).coerceIn(0f, 12f) / 12f)
                val loudnessDeltaPenalty = (abs(aAvgDb - bSectionDb) / 20f).coerceIn(0f, 1f) * 0.15f
                val durationBonus = when (beats) {
                    16 -> 0.08f
                    32 -> 0.05f
                    else -> 0.02f
                }
                val score = phraseScore + energyScore * 0.20f + switchNovelty * 0.15f +
                    aSectionScore * 0.15f - loudnessDeltaPenalty + durationBonus
                val candidate = Candidate(aStart, bStart, overlapUs, beats, score, aAvgDb, bSectionDb)
                if (best == null || score > best.score) best = candidate
            }
        }
        val chosen = best ?: return null
        if (chosen.score < MIN_OVERLAP_SCORE) return null
        val trimDb = (chosen.aAvgDb - chosen.bAvgDb).toDouble().coerceIn(-4.0, 4.0)
        return AutoMixPlan(
            mode = AutoMixMode.BEAT_MATCH,
            outgoingStartUs = chosen.aStartUs,
            incomingStartUs = chosen.bStartUs,
            overlapDurationUs = chosen.overlapUs,
            switchFraction = 0.5f,
            matchSourceRate = rate.coerceIn(0.90f, 1.12f),
            gainTrimB = expDb(trimDb),
        )
    }

    private fun crossfadePlan(
        a: AutoMixSegmentFeatures,
        b: AutoMixSegmentFeatures,
        durationBUs: Long,
        aEndUs: Long,
        currentPositionUs: Long,
    ): AutoMixPlan? {
        val maxOverlap = minOf(CROSSFADE_DURATION_US, aEndUs - currentPositionUs - 500_000L)
        if (maxOverlap < MIN_FADE_DURATION_US) return null
        val overlapUs = maxOverlap
        val aStartUs = (aEndUs - overlapUs).coerceAtLeast(currentPositionUs + 400_000L)
        val bContentStartUs = (b.startUs + b.leadingSilenceUs).coerceIn(0L, durationBUs)
        val bStartUs = bContentStartUs.coerceIn(0L, (durationBUs - overlapUs).coerceAtLeast(0L))
        if (durationBUs - bStartUs < overlapUs / 2) return null
        val aRefDb = a.meanRmsDb(
            maxOf(a.startUs, aStartUs - overlapUs),
            aStartUs.coerceAtLeast(a.startUs + 50_000L),
        )
        val bRefDb = b.meanRmsDb(bStartUs, minOf(b.startUs + b.segmentDurationUs, bStartUs + overlapUs))
        val trimDb = if (bRefDb > -85f && aRefDb > -85f) (aRefDb - bRefDb).toDouble().coerceIn(-4.0, 4.0) else 0.0
        return AutoMixPlan(
            mode = AutoMixMode.CROSSFADE,
            outgoingStartUs = aStartUs,
            incomingStartUs = bStartUs,
            overlapDurationUs = overlapUs,
            switchFraction = 0.5f,
            matchSourceRate = 1f,
            gainTrimB = expDb(trimDb),
        )
    }

    private data class Candidate(
        val aStartUs: Long,
        val bStartUs: Long,
        val overlapUs: Long,
        val beats: Int,
        val score: Float,
        val aAvgDb: Float,
        val bAvgDb: Float,
    )
}
