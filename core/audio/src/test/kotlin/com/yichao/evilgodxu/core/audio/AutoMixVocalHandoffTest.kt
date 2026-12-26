package com.yichao.evilgodxu.core.audio

import com.yichao.evilgodxu.core.audio.automix.AutoMixFadeCurve
import com.yichao.evilgodxu.core.audio.automix.AutoMixMode
import com.yichao.evilgodxu.core.audio.automix.AutoMixPlan
import com.yichao.evilgodxu.core.audio.automix.AutoMixPlanner
import com.yichao.evilgodxu.core.audio.automix.AutoMixRenderSession
import com.yichao.evilgodxu.core.audio.automix.AutoMixSegmentAnalyzer
import com.yichao.evilgodxu.core.audio.automix.AutoMixSegmentFeatures
import com.yichao.evilgodxu.core.audio.automix.FloatFrameSource
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoMixVocalHandoffTest {

    private val sr = 22050

    @Test
    fun `立体声宽前奏之后的首句人声起点被准确检出`() {
        val (mono, side) = introThenVocalStereo(vocalStartSec = 6.0, durationSec = 18.0)
        val features = AutoMixSegmentAnalyzer.analyze(mono, sr, 0L, side)
        assertTrue(
            "人声起点=${features.firstVocalOnsetUs} 置信度=${features.firstVocalCueConfidence}",
            features.firstVocalOnsetUs in 5_400_000L..6_800_000L,
        )
        assertTrue(features.firstVocalCueConfidence >= 0.55f)
    }

    @Test
    fun `前奏含中置低贝斯重音时不误判首句人声而是检出后段开唱`() {
        val count = sr * 24
        val l = FloatArray(count)
        val r = FloatArray(count)
        for (i in 0 until count) {
            val t = i.toDouble() / sr
            if (t < 15.5) {
                // 模仿低频贝斯每拍重音（含二次谐波）叠加宽立体声和弦铺底
                val beatPhase = (t % 0.65)
                val bassEnv = if (beatPhase < 0.28) 1.0 - beatPhase / 0.35 else 0.0
                val bass = (0.32 * bassEnv * sin(2.0 * PI * 118.0 * t) + 0.14 * bassEnv * sin(2.0 * PI * 236.0 * t))
                l[i] = (bass + 0.07 * sin(2.0 * PI * 392.0 * t)).toFloat()
                r[i] = (bass + 0.07 * sin(2.0 * PI * 554.0 * t)).toFloat()
            } else {
                val v = 0.22 * sin(2.0 * PI * 233.0 * t) + 0.12 * sin(2.0 * PI * 466.0 * t) + 0.08 * sin(2.0 * PI * 699.0 * t)
                l[i] = v.toFloat()
                r[i] = v.toFloat()
            }
        }
        val mono = FloatArray(count)
        val side = FloatArray(count)
        for (i in 0 until count) {
            mono[i] = (l[i] + r[i]) * 0.5f
            side[i] = (l[i] - r[i]) * 0.5f
        }
        val features = AutoMixSegmentAnalyzer.analyze(mono, sr, 0L, side)
        assertTrue(
            "低贝斯前奏后的人声起点=${features.firstVocalOnsetUs} 置信度=${features.firstVocalCueConfidence}",
            features.firstVocalOnsetUs in 14_900_000L..16_300_000L,
        )
        assertTrue(features.firstVocalCueConfidence >= 0.55f)
    }

    @Test
    fun `非 22050Hz 采样率的立体声侧信号与人声时间轴保持一致`() {
        val srIn = 44_100
        val count = srIn * 18
        val l = FloatArray(count)
        val r = FloatArray(count)
        for (i in 0 until count) {
            val t = i.toDouble() / srIn
            if (t < 6.0) {
                l[i] = (0.06 * sin(2.0 * PI * 330.0 * t)).toFloat()
                r[i] = (0.06 * sin(2.0 * PI * 466.16 * t)).toFloat()
            } else {
                val v = 0.22 * sin(2.0 * PI * 220.0 * t) + 0.12 * sin(2.0 * PI * 440.0 * t) + 0.08 * sin(2.0 * PI * 660.0 * t)
                l[i] = v.toFloat()
                r[i] = v.toFloat()
            }
        }
        val mono = FloatArray(count)
        val side = FloatArray(count)
        for (i in 0 until count) {
            mono[i] = (l[i] + r[i]) * 0.5f
            side[i] = (l[i] - r[i]) * 0.5f
        }
        val features = AutoMixSegmentAnalyzer.analyze(mono, srIn, 0L, side)
        assertTrue("44.1kHz 人声起点=${features.firstVocalOnsetUs}", features.firstVocalOnsetUs in 5_400_000L..6_800_000L)
        assertTrue(features.firstVocalCueConfidence >= 0.55f)
    }

    @Test
    fun `无人声侧信号且只有纯打击节拍时不误判人声锚点`() {
        val click = clickTrack(durationSec = 24.0, periodSamples = sr * 0.5)
        val features = AutoMixSegmentAnalyzer.analyze(click, sr, 0L)
        assertEquals(-1L, features.firstVocalOnsetUs)
        assertEquals(0f, features.firstVocalCueConfidence, 1e-6f)
        assertEquals(-1L, features.lastPhraseEndUs)
    }

    @Test
    fun `末句唱词尾点收在唱词衰减处而非混响静音末尾`() {
        val samples = FloatArray(sr * 20)
        for (i in 0 until sr * 15) {
            val t = i.toDouble() / sr
            if (t < 2.0) continue
            val env = if (t > 14.85) ((15.0 - t) / 0.15).coerceIn(0.0, 1.0) else 1.0
            samples[i] = (0.25 * env * (sin(2.0 * PI * 220.0 * t) + 0.5 * sin(2.0 * PI * 440.0 * t))).toFloat()
        }
        val features = AutoMixSegmentAnalyzer.analyze(samples, sr, startUs = 10_000_000L)
        assertTrue(
            "lastPhraseEndUs=${features.lastPhraseEndUs} trailingSilenceUs=${features.trailingSilenceUs}",
            abs(features.lastPhraseEndUs - 25_000_000L) <= 150_000L,
        )
        assertTrue(features.trailingSilenceUs >= 4_000_000L)
    }

    @Test
    fun `人声交接规划裁掉 B 前奏并让 A 唱完时刻对齐 B 人声起点`() {
        val a = syntheticFeatures(
            startUs = 155_000_000L,
            durationUs = 45_000_000L,
            trailingSilenceUs = 4_800_000L,
            lastPhraseEndUs = 195_230_000L,
        )
        val b = syntheticFeatures(
            startUs = 0L,
            durationUs = 200_000_000L,
            leadingSilenceUs = 80_000L,
            beatPeriodUs = 857_000L,
            beatOffsetUs = 0L,
            barOffsetUs = 0L,
            tempoConfidence = 0.9f,
            firstVocalOnsetUs = 6_550_000L,
            firstVocalCueConfidence = 0.85f,
        )
        val durationAUs = 200_000_000L
        val plan = AutoMixPlanner.plan(a, b, durationAUs, b.segmentDurationUs, currentPositionUs = 178_000_000L)
        assertNotNull(plan)
        plan!!
        assertEquals(AutoMixMode.CROSSFADE, plan.mode)
        assertEquals(AutoMixFadeCurve.VOCAL_HANDOFF, plan.fadeCurve)
        // B 跳过绝大部分 6.5s 纯前奏，入点落在一拍网格上且紧贴人声起点之前
        assertTrue("incomingStartUs=${plan.incomingStartUs}", plan.incomingStartUs in 5_000_000L..6_430_000L)
        val holdUs = (plan.outgoingHoldFraction * plan.overlapDurationUs).toLong()
        val aFinishInPlan = plan.outgoingStartUs + holdUs
        val bVocalInPlan = plan.incomingStartUs + holdUs
        assertTrue("A 唱完对齐差=${aFinishInPlan - 195_230_000L}", abs(aFinishInPlan - 195_230_000L) <= 100_000L)
        assertTrue("B 人声入点差=${bVocalInPlan - 6_550_000L}", abs(bVocalInPlan - 6_550_000L) <= 250_000L)
        assertTrue(plan.overlapDurationUs > 3_000_000L)
    }

    @Test
    fun `A 末句后文件余量不足三秒时仍走人声交接且 A 在 EOF 前淡完`() {
        val a = syntheticFeatures(
            startUs = 152_851_088L,
            durationUs = 45_000_000L,
            trailingSilenceUs = 1_180_000L,
            lastPhraseEndUs = 196_351_088L,
        )
        val b = syntheticFeatures(
            startUs = 0L,
            durationUs = 238_000_000L,
            beatPeriodUs = 648_933L,
            beatOffsetUs = 283_378L,
            tempoConfidence = 0.85f,
            firstVocalOnsetUs = 3_650_000L,
            firstVocalCueConfidence = 0.88f,
        )
        val durationAUs = 197_851_088L
        val plan = AutoMixPlanner.plan(a, b, durationAUs, 238_000_000L, currentPositionUs = durationAUs - 22_000_000L)
        assertNotNull(plan)
        plan!!
        assertEquals(AutoMixMode.CROSSFADE, plan.mode)
        assertEquals(AutoMixFadeCurve.VOCAL_HANDOFF, plan.fadeCurve)
        assertTrue("overlapUs=${plan.overlapDurationUs}", plan.overlapDurationUs >= AutoMixPlanner.MIN_FADE_DURATION_US)
        val holdUs = (plan.outgoingHoldFraction * plan.overlapDurationUs).toLong()
        assertTrue(abs((plan.outgoingStartUs + holdUs) - 196_351_088L) <= 100_000L)

        val aEofFraction = (durationAUs - plan.outgoingStartUs).toFloat() / plan.overlapDurationUs.toFloat()
        assertTrue("fadeEndFraction=${plan.outgoingFadeEndFraction} eofFrac=$aEofFraction", plan.outgoingFadeEndFraction <= aEofFraction + 0.001f)
        val gainAAtEof = renderCurveValue(plan, 48_000, fromA = true, atFraction = aEofFraction.coerceAtMost(0.99f))
        assertEquals(0.0, gainAAtEof.toDouble(), 0.002)
    }

    @Test
    fun `B 人声起点置信度不足时不放弃过渡而是回退等功率淡化并让 A 唱完末句再淡出`() {
        val a = syntheticFeatures(
            startUs = 100_000_000L,
            durationUs = 45_000_000L,
            lastPhraseEndUs = 140_000_000L,
        )
        val b = syntheticFeatures(
            startUs = 0L,
            durationUs = 200_000_000L,
            leadingSilenceUs = 50_000L,
            firstVocalOnsetUs = 6_500_000L,
            firstVocalCueConfidence = 0.3f,
        )
        val plan = AutoMixPlanner.plan(a, b, 145_000_000L, 200_000_000L, currentPositionUs = 120_000_000L)
        assertNotNull(plan)
        plan!!
        assertEquals(AutoMixMode.EQ_CROSSFADE, plan.mode)
        assertEquals(AutoMixFadeCurve.VOCAL_HANDOFF, plan.fadeCurve)
        assertTrue("overlapUs=${plan.overlapDurationUs}", plan.overlapDurationUs <= AutoMixPlanner.FALLBACK_OVERLAP_US)
        val holdUs = (plan.outgoingHoldFraction * plan.overlapDurationUs).toLong()
        assertTrue(
            "A 唱完时刻=${plan.outgoingStartUs + holdUs} 应贴住末句尾点 140s",
            abs((plan.outgoingStartUs + holdUs) - 140_000_000L) <= 100_000L,
        )
    }

    @Test
    fun `B 有人声锚点但 A 缺尾句切点时仍可走节拍对齐`() {
        val clickA = clickTrack(40.0, sr * 0.5)
        val clickB = clickTrack(40.0, sr * 0.5)
        val aBase = AutoMixSegmentAnalyzer.analyze(clickA, sr, 0L)
        val bBase = AutoMixSegmentAnalyzer.analyze(clickB, sr, 0L)
        val b = bBase.copy(
            firstVocalOnsetUs = 3_200_000L,
            firstVocalCueConfidence = 0.9f,
        )
        val a = aBase.copy(lastPhraseEndUs = -1L)
        val plan = AutoMixPlanner.plan(a, b, 40_000_000L, 40_000_000L, currentPositionUs = 5_000_000L)
        assertNotNull(plan)
        assertEquals(AutoMixMode.BEAT_MATCH, plan!!.mode)
        assertTrue(plan.incomingStartUs >= 0L && plan.incomingStartUs + plan.overlapDurationUs <= 39_900_000L)
    }

    @Test
    fun `节拍参数相近的人声曲优先走人声交接而不让节拍重叠盖住末句`() {
        // A 末句在尾部、B 人声在 15.6s 前奏之后且拍速相近：仍应优先人声交接，避免节拍重叠从 A 末句开唱前十余秒就叠入 B
        val aPhraseEndUs = 222_526_190L
        val a = syntheticFeatures(
            startUs = 181_476_190L,
            durationUs = 45_000_000L,
            trailingSilenceUs = 3_590_000L,
            beatPeriodUs = 681_585L,
            barOffsetUs = 120_000L,
            tempoConfidence = 0.93f,
            lastPhraseEndUs = aPhraseEndUs,
        )
        val b = syntheticFeatures(
            startUs = 0L,
            durationUs = 269_317_302L,
            leadingSilenceUs = 80_000L,
            beatPeriodUs = 692_122L,
            barOffsetUs = 80_000L,
            tempoConfidence = 0.9f,
            firstVocalOnsetUs = 15_600_000L,
            firstVocalCueConfidence = 0.7f,
        )
        val plan = AutoMixPlanner.plan(a, b, 226_476_190L, 269_317_302L, currentPositionUs = 205_000_000L)
        assertNotNull(plan)
        plan!!
        assertEquals(AutoMixMode.CROSSFADE, plan.mode)
        assertEquals(AutoMixFadeCurve.VOCAL_HANDOFF, plan.fadeCurve)
        val holdUs = (plan.outgoingHoldFraction * plan.overlapDurationUs).toLong()
        assertTrue(abs((plan.outgoingStartUs + holdUs) - aPhraseEndUs) <= 100_000L)
        assertTrue(plan.incomingStartUs in 14_400_000L..15_600_000L)
    }

    @Test
    fun `双方都无人声锚点时才允许节拍对齐重叠`() {
        val a = AutoMixSegmentAnalyzer.analyze(clickTrack(40.0, sr * 0.5), sr, 0L)
            .copy(lastPhraseEndUs = -1L, firstVocalOnsetUs = -1L, firstVocalCueConfidence = 0f)
        val b = AutoMixSegmentAnalyzer.analyze(clickTrack(40.0, sr * 0.5), sr, 0L)
            .copy(lastPhraseEndUs = -1L, firstVocalOnsetUs = -1L, firstVocalCueConfidence = 0f)
        val plan = AutoMixPlanner.plan(a, b, 40_000_000L, 40_000_000L, currentPositionUs = 15_000_000L)
        if (plan != null) {
            assertEquals(AutoMixMode.BEAT_MATCH, plan.mode)
        }
    }

    @Test
    fun `A 末句距当前规划锚点仅两秒出头时仍安排人声交接`() {
        val aPhraseEndUs = 222_526_190L
        val a = syntheticFeatures(
            startUs = 181_476_190L,
            durationUs = 45_000_000L,
            trailingSilenceUs = 3_590_000L,
            lastPhraseEndUs = aPhraseEndUs,
        )
        val b = syntheticFeatures(
            startUs = 0L,
            durationUs = 200_000_000L,
            leadingSilenceUs = 50_000L,
            firstVocalOnsetUs = 6_000_000L,
            firstVocalCueConfidence = 0.9f,
        )
        val plan = AutoMixPlanner.plan(a, b, 226_476_190L, 200_000_000L, currentPositionUs = aPhraseEndUs - 2_100_000L)
        assertNotNull(plan)
        assertEquals(AutoMixFadeCurve.VOCAL_HANDOFF, plan!!.fadeCurve)
    }

    @Test
    fun `VOCAL_HANDOFF 曲线在 A 末句唱完前保持满音量并在之后交棒给 B`() {
        val srRender = 48_000
        val plan = AutoMixPlan(
            mode = AutoMixMode.CROSSFADE,
            outgoingStartUs = 0L,
            incomingStartUs = 0L,
            overlapDurationUs = 4_000_000L,
            switchFraction = 0.1f,
            matchSourceRate = 1f,
            gainTrimB = 1f,
            fadeCurve = AutoMixFadeCurve.VOCAL_HANDOFF,
            outgoingHoldFraction = 0.1f,
            incomingFullFraction = 0.2f,
        )
        val gainAAtHold = renderCurveValue(plan, srRender, fromA = true, atFraction = 0.09f)
        val gainAAtEnd = renderCurveValue(plan, srRender, fromA = true, atFraction = 0.99f)
        val gainBAtStart = renderCurveValue(plan, srRender, fromA = false, atFraction = 0.01f)
        val gainBAtHandoff = renderCurveValue(plan, srRender, fromA = false, atFraction = 0.1f)
        val gainBAtFull = renderCurveValue(plan, srRender, fromA = false, atFraction = 0.25f)

        assertEquals(0.2, gainAAtHold.toDouble(), 0.005)
        assertTrue(gainAAtEnd.toDouble() in 0.0..0.03)
        assertTrue(gainBAtStart.toDouble() in 0.0..0.03)
        assertTrue("交接瞬间 B 已抬起避免空档：$gainBAtHandoff", gainBAtHandoff > 0.1f)
        assertEquals(0.2, gainBAtFull.toDouble(), 0.005)
    }

    @Test
    fun `无 ACF 周期性的纯噪声音源不误判为 B 人声`() {
        var seed = 12345L
        val noise = FloatArray(sr * 20) {
            seed = (seed * 6364136223846793005L + 1442695040888963407L)
            ((seed ushr 33).toFloat() / Int.MAX_VALUE.toFloat()) * 0.15f
        }
        val features = AutoMixSegmentAnalyzer.analyze(noise, sr, 0L)
        assertEquals(-1L, features.firstVocalOnsetUs)
    }

    @Test
    fun `开头短暂居中但随即变宽的渐强前奏垫音不误判为开唱`() {
        // 渐强合成器前奏：0.3s 起约 1s 接近居中，随后 2s 拉宽立体声，再渐强铺垫，6s 才持续居中唱
        val durationSec = 22.0
        val count = (sr * durationSec).toInt()
        val l = FloatArray(count)
        val r = FloatArray(count)
        for (i in 0 until count) {
            val t = i.toDouble() / sr
            when {
                t < 0.3 -> { l[i] = 0f; r[i] = 0f }
                t < 3.6 -> {
                    val tone = (0.15 * sin(2.0 * PI * 240.0 * t) + 0.06 * sin(2.0 * PI * 480.0 * t)).toFloat()
                    val wide = (0.22 * sin(2.0 * PI * 392.0 * t) + 0.12 * sin(2.0 * PI * 523.25 * t)).toFloat()
                    val wideGain = ((t - 1.1) / 0.6).coerceIn(0.0, 1.0).toFloat()
                    l[i] = tone + wide * wideGain
                    r[i] = tone - wide * wideGain
                }
                t < 6.0 -> {
                    val g = (0.11 + 0.03 * ((t - 3.6) / 2.4)).toFloat()
                    l[i] = (g * sin(2.0 * PI * 247.0 * t)).toFloat()
                    r[i] = (g * 0.85f * sin(2.0 * PI * 370.0 * t)).toFloat()
                }
                else -> {
                    val v = (0.24 * sin(2.0 * PI * 220.0 * t) + 0.12 * sin(2.0 * PI * 440.0 * t) + 0.08 * sin(2.0 * PI * 660.0 * t)).toFloat()
                    l[i] = v
                    r[i] = v
                }
            }
        }
        val mono = FloatArray(count)
        val side = FloatArray(count)
        for (i in 0 until count) {
            mono[i] = (l[i] + r[i]) * 0.5f
            side[i] = (l[i] - r[i]) * 0.5f
        }
        val f = AutoMixSegmentAnalyzer.analyze(mono, sr, 0L, side)
        assertTrue(
            "不应卡在 0.3s 前奏垫音，应落在 6s 开唱附近：onset=${f.firstVocalOnsetUs} conf=${f.firstVocalCueConfidence}",
            f.firstVocalOnsetUs in 4_800_000L..7_200_000L && f.firstVocalCueConfidence >= 0.55f,
        )
    }

    @Test
    fun `末句唱完后有长器乐尾奏时尾点兜底不收在曲末也不退回无交接淡化`() {
        // 2–13s 主唱句，13–25s 仍有能量的纯器乐尾奏，随后缓慢指数衰减到静音；全频最后强帧落在曲末收束上，后 1.2s 落差不足，应退回人声频段平台退场处
        val durationSec = 30.0
        val samples = FloatArray((sr * durationSec).toInt())
        for (i in samples.indices) {
            val t = i.toDouble() / sr
            samples[i] = when {
                t in 2.0..13.0 -> (0.22 * sin(2.0 * PI * 220.0 * t) + 0.12 * sin(2.0 * PI * 440.0 * t)).toFloat()
                t in 13.0..25.0 -> (0.09 * sin(2.0 * PI * 293.66 * t) + 0.05 * sin(2.0 * PI * 587.33 * t)).toFloat()
                t > 25.0 -> {
                    val decay = exp(-2.4 * (t - 25.0))
                    (decay * (0.09 * sin(2.0 * PI * 293.66 * t) + 0.05 * sin(2.0 * PI * 587.33 * t))).toFloat()
                }
                else -> 0f
            }
        }
        val startUs = 100_000_000L
        val a = AutoMixSegmentAnalyzer.analyze(samples, sr, startUs)
        val endAbsUs = startUs + durationSec.toLong() * 1_000_000L
        assertTrue("尾点不应为 -1：${a.lastPhraseEndUs}", a.lastPhraseEndUs > startUs)
        assertTrue(
            "尾点应落在末唱句附近而非曲末（start=${a.lastPhraseEndUs} end=$endAbsUs）",
            a.lastPhraseEndUs in (startUs + 10_000_000L)..(startUs + 20_000_000L),
        )
        val b = syntheticFeatures(
            startUs = 0L,
            durationUs = 200_000_000L,
            firstVocalOnsetUs = 6_000_000L,
            firstVocalCueConfidence = 0.9f,
        )
        val plan = AutoMixPlanner.plan(a, b, startUs + durationSec.toLong() * 1_000_000L, 200_000_000L, currentPositionUs = a.lastPhraseEndUs - 5_000_000L)
        assertNotNull(plan)
        assertEquals(AutoMixFadeCurve.VOCAL_HANDOFF, plan!!.fadeCurve)
    }

    private fun renderCurveValue(plan: AutoMixPlan, srRender: Int, fromA: Boolean, atFraction: Float): Float {
        val totalFrames = (plan.overlapDurationUs * srRender / 1_000_000L).toInt()
        val targetFrame = (atFraction * totalFrames).toInt()
        val source = FloatFrameSource { out, maxFrames ->
            for (i in 0 until maxFrames) out[i] = 0.2f
            maxFrames
        }
        val silent = FloatFrameSource { out, maxFrames ->
            for (i in 0 until maxFrames) out[i] = 0f
            maxFrames
        }
        val session = AutoMixRenderSession(
            plan,
            srRender,
            1,
            1f,
            1f,
            if (fromA) source else silent,
            if (fromA) silent else source,
        )
        val buf = FloatArray(session.chunkFrames)
        var last = 0f
        while (!session.finished) {
            val prev = session.renderedFrames
            val n = session.renderNext(buf)
            if (targetFrame in prev until (prev + n)) last = buf[(targetFrame - prev).toInt()]
        }
        return last
    }

    private fun introThenVocalStereo(vocalStartSec: Double, durationSec: Double): Pair<FloatArray, FloatArray> {
        val count = (sr * durationSec).toInt()
        val l = FloatArray(count)
        val r = FloatArray(count)
        for (i in 0 until count) {
            val t = i.toDouble() / sr
            if (t < vocalStartSec) {
                // 宽立体声、低能量乐器铺底
                l[i] = (0.06 * sin(2.0 * PI * 330.0 * t)).toFloat()
                r[i] = (0.06 * sin(2.0 * PI * 466.16 * t)).toFloat()
            } else {
                val v = 0.22 * sin(2.0 * PI * 220.0 * t) + 0.12 * sin(2.0 * PI * 440.0 * t) + 0.08 * sin(2.0 * PI * 660.0 * t)
                l[i] = v.toFloat()
                r[i] = v.toFloat()
            }
        }
        val mono = FloatArray(count)
        val side = FloatArray(count)
        for (i in 0 until count) {
            mono[i] = (l[i] + r[i]) * 0.5f
            side[i] = (l[i] - r[i]) * 0.5f
        }
        return mono to side
    }

    private fun clickTrack(durationSec: Double, periodSamples: Double): FloatArray {
        val samples = FloatArray((sr * durationSec).toInt())
        val clickLen = sr / 100
        var start = 0
        while (start < samples.size - clickLen) {
            for (i in 0 until clickLen) {
                val env = 1.0 - i.toDouble() / clickLen
                samples[start + i] = (0.9 * env * sin(2.0 * PI * 1800.0 * i / sr)).toFloat()
            }
            start = (start + periodSamples).toInt()
        }
        return samples
    }

    private fun syntheticFeatures(
        startUs: Long,
        durationUs: Long,
        leadingSilenceUs: Long = 0L,
        trailingSilenceUs: Long = 4_000_000L,
        beatPeriodUs: Long = 0L,
        beatOffsetUs: Long = 0L,
        barOffsetUs: Long = 0L,
        tempoConfidence: Float = 0f,
        firstVocalOnsetUs: Long = -1L,
        firstVocalCueConfidence: Float = 0f,
        lastPhraseEndUs: Long = -1L,
    ): AutoMixSegmentFeatures {
        val frames = (durationUs / 50_000L).toInt()
        return AutoMixSegmentFeatures(
            startUs = startUs,
            segmentDurationUs = durationUs,
            leadingSilenceUs = leadingSilenceUs,
            trailingSilenceUs = trailingSilenceUs,
            tempoBpm = if (tempoConfidence > 0f && beatPeriodUs > 0L) (60_000_000f / beatPeriodUs) else 0f,
            tempoConfidence = tempoConfidence,
            beatPeriodUs = beatPeriodUs,
            beatOffsetUs = beatOffsetUs,
            barOffsetUs = barOffsetUs,
            key = null,
            chroma = FloatArray(12),
            featureStepUs = 50_000L,
            rmsDb = FloatArray(frames) { -14f },
            bassRatio = FloatArray(frames) { 0.2f },
            midRatio = FloatArray(frames) { 0.5f },
            firstVocalOnsetUs = firstVocalOnsetUs,
            lastPhraseEndUs = lastPhraseEndUs,
            firstVocalCueConfidence = firstVocalCueConfidence,
        )
    }
}