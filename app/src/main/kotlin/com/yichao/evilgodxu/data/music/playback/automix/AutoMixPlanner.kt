package com.yichao.evilgodxu.data.music.playback.automix

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.ln

/**
 * 过渡规划器：按「人声交接 → 节拍打齐混音 → 等功率 EQ 交叉淡化」逐级降级。
 * 不适合强对齐的曲目也要给出一个不中断播放的保守过渡，只有数据本身不足（曲目过短、B 无可用内容）才放弃。
 */
internal object AutoMixPlanner {
    const val MAX_RATE_DEVIATION = 0.15
    const val MIN_TEMPO_CONFIDENCE = 0.30f
    const val MIN_OVERLAP_SCORE = 0.42f
    const val MIN_TRACK_DURATION_US = 20_000_000L
    const val MIN_LOOKAHEAD_US = 1_500_000L
    const val MIN_FADE_DURATION_US = 2_000_000L
    /** 等功率回退的最大重叠时长；拍速不一致时长时间叠加只会放大错拍噪声 */
    const val FALLBACK_OVERLAP_US = 3_000_000L
    const val FALLBACK_MIN_OVERLAP_US = 1_200_000L

    private const val MIN_VOCAL_CUE_CONFIDENCE = 0.55f
    private const val VOCAL_GRID_MIN_CONFIDENCE = 0.5f
    private const val MIN_PICKUP_BREATH_US = 120_000L
    private const val MAX_PICKUP_LEAD_US = 1_200_000L
    private const val VOCAL_TAIL_FADE_US = 3_800_000L
    private const val VOCAL_BLOOM_US = 350_000L
    private const val MAX_B_START_OFFSET_US = 40_000_000L
    /** 调性不兼容只扣分不否决：强行拒绝会让流行歌单里大半相邻对直接失去过渡 */
    private const val KEY_CLASH_PENALTY = 0.12f
    private const val FALLBACK_LOOKAHEAD_US = 300_000L
    private const val FALLBACK_PHRASE_TAIL_US = 2_500_000L
    private const val FALLBACK_BLOOM_FRACTION = 0.85f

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

        val hasOutgoingPhrase = outgoing.lastPhraseEndUs > outgoing.startUs
        val hasIncomingVocal = incoming.firstVocalCueConfidence >= MIN_VOCAL_CUE_CONFIDENCE &&
            incoming.firstVocalOnsetUs >= incoming.startUs + incoming.leadingSilenceUs
        // 有可靠人声锚点时优先「A 唱完 → B 开唱」；锚点不可用则继续尝试节拍对齐与等功率回退
        if (hasOutgoingPhrase || hasIncomingVocal) {
            vocalHandoffCrossfadePlan(outgoing, incoming, outgoingDurationUs, incomingDurationUs, aEndUs, currentPositionUs)
                ?.let { return it }
        }
        beatMatchPlan(outgoing, incoming, outgoingDurationUs, incomingDurationUs, currentPositionUs, aEndUs)
            ?.let { return it }
        return eqCrossfadePlan(outgoing, incoming, outgoingDurationUs, incomingDurationUs, currentPositionUs, aEndUs)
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
        val keyPenalty = if (keysCompatible) 0f else KEY_CLASH_PENALTY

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
                bContentStartUs + MAX_B_START_OFFSET_US,
                durationBUs - overlapUs - 1_500_000L,
                b.startUs + b.segmentDurationUs - overlapUs - 200_000L,
            )
            val originB = b.startUs + b.barOffsetUs
            val minBarIdx = ceil((minBStart - originB).toDouble() / b.barPeriodUs).toLong()
            val maxBarIdx = ((maxBStart - originB).toDouble() / b.barPeriodUs).toLong()
            val bFirstVocalUs = b.firstVocalOnsetUs.takeIf {
                it >= bContentStartUs && b.firstVocalCueConfidence >= MIN_VOCAL_CUE_CONFIDENCE
            }
            if (maxBStart < minBStart || b.barPeriodUs <= 0L) continue
            for (barIdx in minBarIdx..maxBarIdx) {
                val bStart = originB + barIdx * b.barPeriodUs
                if (bStart < bContentStartUs || bStart < b.startUs) continue
                // 重叠结束早于 B 首句人声会把交接点留在纯前奏里，直接排除该候选
                if (bFirstVocalUs != null && bStart + overlapUs < bFirstVocalUs) continue
                val bSectionDb = b.meanRmsDb(bStart, bStart + overlapUs)
                // 避免把 B 的极弱氛围引子直接抬进来盖过 A 的副歌尾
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
                    aSectionScore * 0.15f - loudnessDeltaPenalty - keyPenalty + durationBonus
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
            matchSourceRate = rate.coerceIn(
                (1.0 - MAX_RATE_DEVIATION).toFloat(),
                (1.0 + MAX_RATE_DEVIATION).toFloat(),
            ),
            gainTrimB = expDb(trimDb),
        )
    }

    /**
     * 人声交接交叉淡化：B 跳过前奏从首句人声前的节拍呼吸点起播，重叠起点前移到
     * 「A 末句唱完时刻 - B 呼吸提前量」，使 A 唱完末字的瞬间恰好是 B 开唱的时刻。
     */
    private fun vocalHandoffCrossfadePlan(
        a: AutoMixSegmentFeatures,
        b: AutoMixSegmentFeatures,
        durationAUs: Long,
        durationBUs: Long,
        aEndUs: Long,
        currentPositionUs: Long,
    ): AutoMixPlan? {
        if (b.firstVocalCueConfidence < MIN_VOCAL_CUE_CONFIDENCE) return null
        val bVocalStartUs = b.firstVocalOnsetUs
        val bContentStartUs = (b.startUs + b.leadingSilenceUs).coerceIn(0L, durationBUs)
        if (bVocalStartUs < bContentStartUs) return null
        val aPhraseEndRaw = a.lastPhraseEndUs
        if (aPhraseEndRaw <= a.startUs) return null
        val aPhraseEndUs = minOf(aPhraseEndRaw, aEndUs)
        val bCueStartUs = if (b.beatPeriodUs > 0L && b.tempoConfidence >= VOCAL_GRID_MIN_CONFIDENCE) {
            val originB = b.startUs + b.beatOffsetUs
            val targetUs = (bVocalStartUs - MIN_PICKUP_BREATH_US).coerceAtLeast(bContentStartUs)
            val k = kotlin.math.floor((targetUs - originB).toDouble() / b.beatPeriodUs).toLong()
            val gridUs = originB + k * b.beatPeriodUs
            val cue = maxOf(bContentStartUs, gridUs)
            if (bVocalStartUs - cue > MAX_PICKUP_LEAD_US) {
                maxOf(bContentStartUs, bVocalStartUs - 500_000L)
            } else {
                cue
            }
        } else {
            maxOf(bContentStartUs, bVocalStartUs - 400_000L)
        }

        val pickupLeadUs = (bVocalStartUs - bCueStartUs).coerceIn(0L, MAX_PICKUP_LEAD_US)
        val aStartUs = aPhraseEndUs - pickupLeadUs
        if (aStartUs < currentPositionUs + 400_000L) return null
        if (aStartUs < a.startUs || aStartUs >= durationAUs - 500_000L) return null

        // A 末句后文件余量较短时缩短重叠，让 B 在 A 唱完后独唱一小段，不把重叠拖进过长纯静音
        val maxDInTrackUs = durationAUs - aStartUs
        val overlapUs = maxOf(
            minOf(pickupLeadUs + VOCAL_TAIL_FADE_US, maxDInTrackUs),
            MIN_FADE_DURATION_US + 200_000L,
        )
        if (bCueStartUs < 0L || bCueStartUs + overlapUs > durationBUs - 500_000L) return null

        val holdFraction = (pickupLeadUs.toFloat() / overlapUs.toFloat()).coerceIn(0f, 0.6f)
        // A 的淡出长度受限于唱完后到文件尾的实际余量，保证 A 在 EOF 前恰好淡到 0
        val fadeUs = minOf(VOCAL_TAIL_FADE_US, (durationAUs - aPhraseEndUs - 80_000L).coerceAtLeast(0L))
        val fadeEndFraction = ((holdFraction * overlapUs + fadeUs) / overlapUs)
            .coerceIn(holdFraction, 1f)
        val fullFraction = ((pickupLeadUs + VOCAL_BLOOM_US).toFloat() / overlapUs.toFloat())
            .coerceIn(holdFraction + 0.03f, 1f)
        val aRefDb = a.meanRmsDb((aPhraseEndUs - 4_000_000L).coerceAtLeast(a.startUs), aPhraseEndUs)
        val bRefDb = b.meanRmsDb(
            bVocalStartUs,
            minOf(b.startUs + b.segmentDurationUs, bVocalStartUs + 4_000_000L),
        )
        val trimDb = if (aRefDb > -85f && bRefDb > -85f) (aRefDb - bRefDb).toDouble().coerceIn(-4.0, 4.0) else 0.0
        return AutoMixPlan(
            mode = AutoMixMode.CROSSFADE,
            outgoingStartUs = aStartUs,
            incomingStartUs = bCueStartUs,
            overlapDurationUs = overlapUs,
            switchFraction = holdFraction.coerceIn(0.05f, 0.95f),
            matchSourceRate = 1f,
            gainTrimB = expDb(trimDb),
            fadeCurve = AutoMixFadeCurve.VOCAL_HANDOFF,
            outgoingHoldFraction = holdFraction,
            outgoingFadeEndFraction = fadeEndFraction,
            incomingFullFraction = fullFraction,
        )
    }

    /**
     * 等功率回退：两曲拍速或调性不足以做节拍对齐时，在 A 的尾部锚点处开一段短重叠（≤3 秒）。
     * A 若有可用的末句锚点，就保持满音量唱到末句结束再淡出（B 同时渐入），
     * 否则做等功率淡化 + 中点低频交换；起播点尽量贴各自的节拍网格，避免在明显重拍上硬切。
     */
    private fun eqCrossfadePlan(
        a: AutoMixSegmentFeatures,
        b: AutoMixSegmentFeatures,
        durationAUs: Long,
        durationBUs: Long,
        currentPositionUs: Long,
        aEndUs: Long,
    ): AutoMixPlan? {
        val bContentStartUs = (b.startUs + b.leadingSilenceUs).coerceIn(0L, durationBUs)
        val minStartUs = currentPositionUs + FALLBACK_LOOKAHEAD_US
        val phraseEndUs = a.lastPhraseEndUs.takeIf { it > minStartUs && it < durationAUs - 100_000L }
        // 有末句锚点时把窗口锚在「唱完 + 尾余量」上，让重叠终点正好落进尾奏而不是曲末静音
        val tailAnchorUs = if (phraseEndUs != null) {
            (phraseEndUs + FALLBACK_PHRASE_TAIL_US).coerceAtMost(durationAUs - 60_000L)
        } else {
            aEndUs
        }
        val overlapUs = minOf(
            FALLBACK_OVERLAP_US,
            tailAnchorUs - minStartUs,
            durationBUs - bContentStartUs - 150_000L,
        )
        if (overlapUs < FALLBACK_MIN_OVERLAP_US) return null

        var aStartUs = tailAnchorUs - overlapUs
        snapToBeat(a, aStartUs, earliestUs = a.startUs)?.let { snapped ->
            if (snapped + overlapUs <= durationAUs - 100_000L) aStartUs = snapped
        }
        var bStartUs = snapBeatAtOrAfter(b, bContentStartUs) ?: bContentStartUs
        if (bStartUs + overlapUs > durationBUs - 100_000L) bStartUs = bContentStartUs
        if (aStartUs < minStartUs) aStartUs = minStartUs
        if (aStartUs + overlapUs > durationAUs) return null

        val aRefEndUs = phraseEndUs?.coerceAtMost(aStartUs + overlapUs) ?: (aStartUs + overlapUs)
        val aAvgDb = a.meanRmsDb(aStartUs, aRefEndUs.coerceAtLeast(aStartUs + 200_000L))
        val bAvgDb = b.meanRmsDb(bStartUs, bStartUs + overlapUs)
        val trimDb = if (aAvgDb > -85f && bAvgDb > -85f) (aAvgDb - bAvgDb).toDouble().coerceIn(-4.0, 4.0) else 0.0

        if (phraseEndUs != null) {
            val holdFraction = ((phraseEndUs - aStartUs).toFloat() / overlapUs.toFloat()).coerceIn(0.02f, 0.9f)
            val fadeEndUs = minOf(aStartUs + overlapUs, durationAUs - 60_000L)
            val fadeEndFraction = ((fadeEndUs - aStartUs).toFloat() / overlapUs.toFloat()).coerceIn(holdFraction, 1f)
            return AutoMixPlan(
                mode = AutoMixMode.EQ_CROSSFADE,
                outgoingStartUs = aStartUs,
                incomingStartUs = bStartUs,
                overlapDurationUs = overlapUs,
                switchFraction = holdFraction,
                matchSourceRate = 1f,
                gainTrimB = expDb(trimDb),
                fadeCurve = AutoMixFadeCurve.VOCAL_HANDOFF,
                outgoingHoldFraction = holdFraction,
                outgoingFadeEndFraction = fadeEndFraction,
                incomingFullFraction = FALLBACK_BLOOM_FRACTION,
            )
        }
        return AutoMixPlan(
            mode = AutoMixMode.EQ_CROSSFADE,
            outgoingStartUs = aStartUs,
            incomingStartUs = bStartUs,
            overlapDurationUs = overlapUs,
            switchFraction = 0.5f,
            matchSourceRate = 1f,
            gainTrimB = expDb(trimDb),
        )
    }

    /** 贴到最近的节拍网格点（偏差须不超过半拍），无可靠网格返回 null */
    private fun snapToBeat(f: AutoMixSegmentFeatures, timeUs: Long, earliestUs: Long): Long? {
        if (f.tempoConfidence < MIN_TEMPO_CONFIDENCE || f.beatPeriodUs <= 0L) return null
        val origin = f.startUs + f.beatOffsetUs
        val k = kotlin.math.round((timeUs - origin).toDouble() / f.beatPeriodUs).toLong()
        val snapped = origin + k * f.beatPeriodUs
        if (kotlin.math.abs(snapped - timeUs) > f.beatPeriodUs / 2) return null
        return snapped.coerceAtLeast(earliestUs)
    }

    /** 取不早于 [timeUs] 的最近节拍网格点（最多提前半拍），无可靠网格返回 null */
    private fun snapBeatAtOrAfter(f: AutoMixSegmentFeatures, timeUs: Long): Long? {
        if (f.tempoConfidence < MIN_TEMPO_CONFIDENCE || f.beatPeriodUs <= 0L) return null
        val origin = f.startUs + f.beatOffsetUs
        val k = ceil((timeUs - origin).toDouble() / f.beatPeriodUs).toLong()
        val snapped = origin + k * f.beatPeriodUs
        if (snapped - timeUs > f.beatPeriodUs / 2) return null
        return snapped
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
