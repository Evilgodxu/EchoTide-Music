package com.yichao.evilgodxu.core.audio

import com.yichao.evilgodxu.core.audio.automix.AutoMixFadeCurve
import com.yichao.evilgodxu.core.audio.automix.AutoMixMode
import com.yichao.evilgodxu.core.audio.automix.AutoMixPlan
import com.yichao.evilgodxu.core.audio.automix.AutoMixPlanner
import com.yichao.evilgodxu.core.audio.automix.AutoMixRenderSession
import com.yichao.evilgodxu.core.audio.automix.AutoMixSegmentFeatures
import com.yichao.evilgodxu.core.audio.automix.FloatFrameSource
import com.yichao.evilgodxu.core.audio.automix.MusicalKey
import com.yichao.evilgodxu.core.audio.automix.areMusicalKeysCompatible
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 过渡规划的回退阶梯：拍速差在容差内可变速对齐，超出容差或调性冲突时仍有等功率 EQ 淡化兜底 */
class AutoMixFallbackTest {

    @Test
    fun `拍速差一成在十五个点容差内仍走节拍对齐变速`() {
        val a = synthetic(beatPeriodUs = 500_000L) // 120 BPM
        val b = synthetic(beatPeriodUs = 454_545L) // 132 BPM，与 A 相差 10%
        val plan = AutoMixPlanner.plan(a, b, 60_000_000L, 200_000_000L, currentPositionUs = 20_000_000L)
        assertNotNull(plan)
        plan!!
        assertEquals(AutoMixMode.BEAT_MATCH, plan.mode)
        assertEquals(454_545.0 / 500_000.0, plan.matchSourceRate.toDouble(), 0.002)
        val ka = (plan.outgoingStartUs - a.beatOffsetUs).toDouble() / a.beatPeriodUs
        assertEquals(kotlin.math.round(ka), ka, 1e-3)
        val kb = (plan.incomingStartUs - b.barOffsetUs).toDouble() / b.barPeriodUs
        assertEquals(kotlin.math.round(kb), kb, 1e-3)
    }

    @Test
    fun `拍速差两成超出容差时回退等功率淡化而不是放弃`() {
        val a = synthetic(beatPeriodUs = 500_000L) // 120 BPM
        val b = synthetic(beatPeriodUs = 416_667L) // 144 BPM，与 A 相差 20%
        val plan = AutoMixPlanner.plan(a, b, 60_000_000L, 200_000_000L, currentPositionUs = 20_000_000L)
        assertNotNull(plan)
        plan!!
        assertEquals(AutoMixMode.EQ_CROSSFADE, plan.mode)
        assertEquals(AutoMixFadeCurve.EQUAL_POWER, plan.fadeCurve)
        assertEquals(1f, plan.matchSourceRate, 1e-6f)
        assertEquals(AutoMixPlanner.FALLBACK_OVERLAP_US, plan.overlapDurationUs)
        assertTrue(plan.outgoingStartUs in 20_000_000L..60_000_000L)
        assertTrue(plan.incomingStartUs >= 0L && plan.incomingStartUs + plan.overlapDurationUs <= 200_000_000L)
        // A 起点贴到 A 自己的节拍网格上
        val ka = (plan.outgoingStartUs).toDouble() / a.beatPeriodUs
        assertEquals(kotlin.math.round(ka), ka, 1e-3)
    }

    @Test
    fun `调性三全音冲突只扣分不否决节拍对齐`() {
        val a = synthetic(beatPeriodUs = 500_000L, key = MusicalKey(0, minor = false, confidence = 0.9f))
        val b = synthetic(beatPeriodUs = 500_000L, key = MusicalKey(6, minor = false, confidence = 0.9f))
        assertTrue(!areMusicalKeysCompatible(a.key!!, b.key!!))
        val plan = AutoMixPlanner.plan(a, b, 60_000_000L, 200_000_000L, currentPositionUs = 20_000_000L)
        assertNotNull(plan)
        assertEquals(AutoMixMode.BEAT_MATCH, plan!!.mode)
    }

    @Test
    fun `双方都无可靠节拍网格时仍给出等功率淡化`() {
        val a = synthetic(beatPeriodUs = 0L, tempoConfidence = 0f, durationUs = 60_000_000L)
        val b = synthetic(beatPeriodUs = 0L, tempoConfidence = 0f, durationUs = 200_000_000L)
        val plan = AutoMixPlanner.plan(a, b, 60_000_000L, 200_000_000L, currentPositionUs = 54_000_000L)
        assertNotNull(plan)
        plan!!
        assertEquals(AutoMixMode.EQ_CROSSFADE, plan.mode)
        assertEquals(AutoMixFadeCurve.EQUAL_POWER, plan.fadeCurve)
        assertTrue("overlapUs=${plan.overlapDurationUs}", plan.overlapDurationUs >= AutoMixPlanner.FALLBACK_MIN_OVERLAP_US)
        assertTrue(plan.outgoingStartUs >= 54_000_000L)
        assertTrue(plan.outgoingStartUs + plan.overlapDurationUs <= 60_000_000L)
    }

    @Test
    fun `A 有末句锚点且 B 无首句人声时回退淡化保持 A 唱到末句结束`() {
        val a = synthetic(
            beatPeriodUs = 0L,
            lastPhraseEndUs = 50_000_000L,
            durationUs = 60_000_000L,
            trailingSilenceUs = 2_000_000L,
        )
        val b = synthetic(beatPeriodUs = 0L, durationUs = 200_000_000L)
        val plan = AutoMixPlanner.plan(a, b, 60_000_000L, 200_000_000L, currentPositionUs = 30_000_000L)
        assertNotNull(plan)
        plan!!
        assertEquals(AutoMixMode.EQ_CROSSFADE, plan.mode)
        assertEquals(AutoMixFadeCurve.VOCAL_HANDOFF, plan.fadeCurve)
        val holdUs = (plan.outgoingHoldFraction * plan.overlapDurationUs).toLong()
        assertTrue(
            "hold 结束=${plan.outgoingStartUs + holdUs} 应贴住 50s",
            abs((plan.outgoingStartUs + holdUs) - 50_000_000L) <= 100_000L,
        )
        assertTrue(plan.outgoingStartUs + plan.overlapDurationUs <= 60_000_000L)
    }

    @Test
    fun `接缝平移只挪 B 源起点并保持 A 锚点与 B 锚点的输出时刻重合`() {
        val base = AutoMixPlan(
            mode = AutoMixMode.BEAT_MATCH,
            outgoingStartUs = 26_000_000L,
            incomingStartUs = 5_000_000L,
            overlapDurationUs = 8_000_000L,
            switchFraction = 0.5f,
            matchSourceRate = 1.1f,
            gainTrimB = 1f,
        )
        val aAnchorUs = 27_000_000L // 计划起点后 1s 的 A 锚点
        val bAnchorUs = 5_000_000L + 1_100_000L // 对应 B 源锚点

        val earlySeam = 25_970_000L // 接缝比计划早 30ms
        val early = base.realignedToSeam(earlySeam)
        assertEquals(earlySeam, early.outgoingStartUs)
        assertEquals(base.incomingStartUs - 33_000L, early.incomingStartUs)
        val earlyOutputUs = earlySeam + (aAnchorUs - early.outgoingStartUs)
        val earlyBOutputUs = earlySeam + ((bAnchorUs - early.incomingStartUs) / 1.1).toLong()
        assertTrue(abs(earlyOutputUs - earlyBOutputUs) <= 1_000L)

        val lateSeam = 26_025_000L // 接缝比计划晚 25ms
        val late = base.realignedToSeam(lateSeam)
        assertEquals(base.incomingStartUs + 27_500L, late.incomingStartUs)
        val lateOutputUs = lateSeam + (aAnchorUs - late.outgoingStartUs)
        val lateBOutputUs = lateSeam + ((bAnchorUs - late.incomingStartUs) / 1.1).toLong()
        assertTrue(abs(lateOutputUs - lateBOutputUs) <= 1_000L)

        val crossfade = base.copy(mode = AutoMixMode.EQ_CROSSFADE, incomingStartUs = 1_000_000L, matchSourceRate = 1f)
        assertEquals(1_000_000L - 30_000L, crossfade.realignedToSeam(earlySeam).incomingStartUs)
    }

    @Test
    fun `拍速对齐速率保持到八成进度再最后两成平滑回原速`() {
        val plan = AutoMixPlan(
            mode = AutoMixMode.BEAT_MATCH,
            outgoingStartUs = 0L,
            incomingStartUs = 0L,
            overlapDurationUs = 10_000_000L,
            switchFraction = 0.5f,
            matchSourceRate = 1.12f,
            gainTrimB = 1f,
        )
        assertEquals(1.12f, plan.sourceRateAt(0.3f), 1e-5f)
        assertEquals(1.12f, plan.sourceRateAt(0.79f), 1e-5f)
        val mid = plan.sourceRateAt(0.9f)
        assertTrue("0.9 处应在回原速途中：$mid", mid in 1.001f..1.119f)
        assertEquals(1f, plan.sourceRateAt(1f), 1e-5f)
        val sr = 48_000
        val totalFrames = plan.overlapDurationUs * sr / 1_000_000L
        val advanceUs = plan.bSourceAdvanceUsAt(totalFrames, sr, plan.overlapDurationUs)
        val numeric = (0 until 20_000).sumOf { i -> plan.sourceRateAt(i / 20_000f).toDouble() } / 20_000
        assertEquals(10_000_000.0 * numeric, advanceUs.toDouble(), 20_000.0)
    }

    @Test
    fun `等功率 EQ 淡化中点前低频留在 A 中点后交换给 B`() {
        val sr = 8_000
        val plan = AutoMixPlan(
            mode = AutoMixMode.EQ_CROSSFADE,
            outgoingStartUs = 0L,
            incomingStartUs = 0L,
            overlapDurationUs = 2_000_000L,
            switchFraction = 0.5f,
            matchSourceRate = 1f,
            gainTrimB = 1f,
        )
        val aSource = FloatFrameSource { out, maxFrames ->
            for (i in 0 until maxFrames) out[i] = 0.2f
            maxFrames
        }
        val bSource = FloatFrameSource { out, maxFrames ->
            for (i in 0 until maxFrames) out[i] = 0.4f
            maxFrames
        }
        val session = AutoMixRenderSession(plan, sr, 1, 1f, 1f, aSource, bSource)
        val totalFrames = (plan.overlapDurationUs * sr / 1_000_000L).toInt()
        val buf = FloatArray(session.chunkFrames)
        var earlyMean = 0.0
        var lateMean = 0.0
        while (!session.finished) {
            val prev = session.renderedFrames
            val n = session.renderNext(buf)
            var sum = 0.0
            for (i in 0 until n) {
                assertTrue(abs(buf[i]) <= 1.0001f)
                sum += buf[i]
            }
            val center = prev + n / 2
            val earlyCenter = totalFrames / 4
            val lateCenter = totalFrames * 99 / 100
            val tolerance = n / 2 + 1
            if (abs(center - earlyCenter) <= tolerance) earlyMean = sum / n
            if (abs(center - lateCenter) <= tolerance + 160) lateMean = sum / n
        }
        // 前 1/4 只有 A 的低频在场（A=0.2）；接近尾声时低频已全部交给 B（B=0.4）
        assertEquals(0.2, earlyMean, 0.01)
        assertTrue("lateMean=$lateMean 应接近 B 的 0.4", lateMean in 0.38..0.41)
    }

    private fun synthetic(
        beatPeriodUs: Long,
        tempoConfidence: Float = if (beatPeriodUs > 0L) 0.9f else 0f,
        key: MusicalKey? = null,
        lastPhraseEndUs: Long = -1L,
        durationUs: Long = 45_000_000L,
        trailingSilenceUs: Long = 3_000_000L,
    ): AutoMixSegmentFeatures {
        val frames = (durationUs / 50_000L).toInt()
        return AutoMixSegmentFeatures(
            startUs = 0L,
            segmentDurationUs = durationUs,
            leadingSilenceUs = 0L,
            trailingSilenceUs = trailingSilenceUs,
            tempoBpm = if (beatPeriodUs > 0L) 60_000_000f / beatPeriodUs else 0f,
            tempoConfidence = tempoConfidence,
            beatPeriodUs = beatPeriodUs,
            beatOffsetUs = 0L,
            barOffsetUs = 0L,
            key = key,
            chroma = FloatArray(12),
            featureStepUs = 50_000L,
            rmsDb = FloatArray(frames) { -14f },
            bassRatio = FloatArray(frames) { 0.2f },
            midRatio = FloatArray(frames) { 0.5f },
            lastPhraseEndUs = lastPhraseEndUs,
        )
    }
}