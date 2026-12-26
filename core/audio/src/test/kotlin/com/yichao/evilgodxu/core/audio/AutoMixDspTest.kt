package com.yichao.evilgodxu.core.audio

import com.yichao.evilgodxu.core.audio.automix.AutoMixMode
import com.yichao.evilgodxu.core.audio.automix.AutoMixPlan
import com.yichao.evilgodxu.core.audio.automix.AutoMixPlanner
import com.yichao.evilgodxu.core.audio.automix.AutoMixRenderSession
import com.yichao.evilgodxu.core.audio.automix.AutoMixSegmentAnalyzer
import com.yichao.evilgodxu.core.audio.automix.FloatFrameSource
import com.yichao.evilgodxu.core.audio.automix.MusicalKey
import com.yichao.evilgodxu.core.audio.automix.Radix2Fft
import com.yichao.evilgodxu.core.audio.automix.WsolaTimeStretcher
import com.yichao.evilgodxu.core.audio.automix.areMusicalKeysCompatible
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoMixDspTest {

    @Test
    fun `FFT 正弦主峰落在正确频点`() {
        val size = 1024
        val sr = 22050
        val freq = 1000.0
        val real = FloatArray(size) { sin(2.0 * PI * freq * it / sr).toFloat() }
        val imag = FloatArray(size)
        Radix2Fft(size).forward(real, imag)
        var peakBin = 0
        var peakMag = 0.0
        for (k in 1 until size / 2) {
            val mag = real[k].toDouble() * real[k] + imag[k].toDouble() * imag[k]
            if (mag > peakMag) {
                peakMag = mag
                peakBin = k
            }
        }
        assertEquals(freq, peakBin * sr.toDouble() / size, 25.0)
    }

    @Test
    fun `纯节拍信号估算 BPM 与节拍网格`() {
        val bpm = 124.0
        val sr = 22050
        val period = sr * 60.0 / bpm
        val samples = clickTrack(sr, durationSec = 24.0, periodSamples = period)
        val features = AutoMixSegmentAnalyzer.analyze(samples, sr, 0L)
        assertTrue("置信度过低：${features.tempoConfidence}", features.tempoConfidence > 0.4f)
        assertEquals("实测 bpm=${features.tempoBpm} periodUs=${features.beatPeriodUs}", bpm, features.tempoBpm.toDouble(), 1.0)
        assertTrue(abs(features.beatPeriodUs - (60_000_000.0 / bpm)) < 1_200.0)
    }

    @Test
    fun `关系大小调与五度调兼容而三全音不兼容`() {
        val cMajor = MusicalKey(0, minor = false, 0.8f)
        val aMinor = MusicalKey(9, minor = true, 0.8f)
        val gMajor = MusicalKey(7, minor = false, 0.8f)
        val fsMajor = MusicalKey(6, minor = false, 0.8f)
        assertTrue(areMusicalKeysCompatible(cMajor, aMinor))
        assertTrue(areMusicalKeysCompatible(aMinor, cMajor))
        assertTrue(areMusicalKeysCompatible(cMajor, gMajor))
        assertTrue(areMusicalKeysCompatible(cMajor, cMajor))
        assertTrue(!areMusicalKeysCompatible(cMajor, fsMajor))
    }

    @Test
    fun `规划器对同速兼容曲目选择节拍对齐并落在双方节拍上`() {
        val sr = 22050
        val aFeatures = AutoMixSegmentAnalyzer.analyze(
            clickTrack(sr, durationSec = 50.0, periodSamples = sr * 60.0 / 120.0, startTimeSec = 0.0),
            sr,
            startUs = 150_000_000L,
        )
        val bFeatures = AutoMixSegmentAnalyzer.analyze(
            clickTrack(sr, durationSec = 50.0, periodSamples = sr * 60.0 / 122.0, startTimeSec = 0.2),
            sr,
            startUs = 0L,
        )
        val plan = AutoMixPlanner.plan(
            outgoing = aFeatures,
            incoming = bFeatures,
            outgoingDurationUs = 200_000_000L,
            incomingDurationUs = 210_000_000L,
            currentPositionUs = 150_000_000L,
        )
        assertNotNull(plan)
        plan!!
        assertEquals(
            "aBpm=${aFeatures.tempoBpm} aConf=${aFeatures.tempoConfidence} bBpm=${bFeatures.tempoBpm} bConf=${bFeatures.tempoConfidence} " +
                "fold=${AutoMixPlanner.foldedSourceRate(aFeatures, bFeatures)} aPeriod=${aFeatures.beatPeriodUs} bPeriod=${bFeatures.beatPeriodUs} " +
                "trail=${aFeatures.trailingSilenceUs} leadB=${bFeatures.leadingSilenceUs} barOffB=${bFeatures.barOffsetUs}",
            AutoMixMode.BEAT_MATCH,
            plan.mode,
        )
        assertTrue(abs(plan.matchSourceRate - 1f) in 0.001f..0.05f)
        // A、B 起点分别落在各自分析出的节拍网格上
        val ka = (plan.outgoingStartUs - (aFeatures.startUs + aFeatures.beatOffsetUs)).toDouble() / aFeatures.beatPeriodUs
        val kb = (plan.incomingStartUs - (bFeatures.startUs + bFeatures.beatOffsetUs)).toDouble() / bFeatures.beatPeriodUs
        assertEquals(kotlin.math.round(ka), ka, 1e-3)
        assertEquals(kotlin.math.round(kb), kb, 1e-3)
        assertTrue(plan.outgoingStartUs >= 150_000_000L)
    }

    @Test
    fun `规划器对八度速度差折叠后不强行两倍变速`() {
        val sr = 22050
        val a = AutoMixSegmentAnalyzer.analyze(clickTrack(sr, 40.0, sr * 0.5), sr, 0L) // 120 BPM
        val b = AutoMixSegmentAnalyzer.analyze(clickTrack(sr, 40.0, sr * 1.0), sr, 0L) // 60 BPM
        val folded = AutoMixPlanner.foldedSourceRate(a, b)
        assertNotNull(folded)
        assertEquals(1.0, folded!!.first.toDouble(), 0.05)
    }

    @Test
    fun `规划器在曲末太近或曲目过短时不混`() {
        val f = AutoMixSegmentAnalyzer.analyze(clickTrack(22050, 40.0, 11025.0), 22050, 0L)
        assertNull(AutoMixPlanner.plan(f, f, 40_000_000L, 40_000_000L, currentPositionUs = 38_500_000L))
        assertNull(AutoMixPlanner.plan(f, f, 12_000_000L, 12_000_000L, currentPositionUs = 2_000_000L))
    }

    @Test
    fun `速率曲线交接前回到原速且积分与数值积分一致`() {
        val plan = AutoMixPlan(
            mode = AutoMixMode.BEAT_MATCH,
            outgoingStartUs = 0L,
            incomingStartUs = 0L,
            overlapDurationUs = 8_000_000L,
            switchFraction = 0.5f,
            matchSourceRate = 1.06f,
            gainTrimB = 1.1f,
        )
        assertEquals(1.06f, plan.sourceRateAt(0.2f), 1e-5f)
        assertEquals(1f, plan.sourceRateAt(1f), 1e-5f)
        val sr = 48000
        val totalFrames = (plan.overlapDurationUs * sr / 1_000_000L)
        val advanceUs = plan.bSourceAdvanceUsAt(totalFrames, sr, plan.overlapDurationUs)
        var numericSum = 0.0
        val steps = 20_000
        for (i in 0 until steps) numericSum += plan.sourceRateAt(i.toFloat() / steps)
        val expectedUs = (plan.overlapDurationUs.toDouble() * numericSum / steps)
        assertEquals(expectedUs, advanceUs.toDouble(), expectedUs * 0.002)
    }

    @Test
    fun `WSOLA 变速后仍保持原音高`() {
        val sr = 48000
        val freq = 440.0
        val seconds = 3.0
        val input = FloatArray((sr * seconds).toInt()) {
            (0.6 * sin(2.0 * PI * freq * it / sr)).toFloat()
        }
        for (rate in listOf(1.15f, 0.88f)) {
            val stretcher = WsolaTimeStretcher(sr, 1)
            var cursor = 0
            val outDurationSec = 2.0
            val outFrames = (sr * outDurationSec).toInt()
            val out = FloatArray(outFrames)
            var filled = 0
            while (filled < outFrames) {
                val chunk = minOf(960, outFrames - filled)
                stretcher.pull(out, filled, chunk, rate) { buf, max ->
                    val n = minOf(max, input.size - cursor)
                    if (n <= 0) return@pull 0
                    input.copyInto(buf, 0, cursor, cursor + n)
                    cursor += n
                    n
                }
                filled += chunk
            }
            val start = sr / 2
            val end = start + sr * 3 / 2
            var crossings = 0
            for (i in start + 1 until end) {
                if (out[i - 1] <= 0f && out[i] > 0f) crossings++
            }
            val measuredFreq = crossings / 1.5
            assertEquals("rate=$rate 的实测频率", freq, measuredFreq, 8.0)
        }
    }

    @Test
    fun `混音会话从 A 平滑交接到 B 且样本不越界`() {
        val sr = 48000
        val plan = AutoMixPlan(
            mode = AutoMixMode.CROSSFADE,
            outgoingStartUs = 0L,
            incomingStartUs = 0L,
            overlapDurationUs = 4_000_000L,
            switchFraction = 0.5f,
            matchSourceRate = 1f,
            gainTrimB = 1f,
        )
        val aSource = object : FloatFrameSource {
            override fun readFrames(out: FloatArray, maxFrames: Int): Int {
                for (i in 0 until maxFrames) out[i] = 0.2f
                return maxFrames
            }
        }
        val bSource = object : FloatFrameSource {
            override fun readFrames(out: FloatArray, maxFrames: Int): Int {
                for (i in 0 until maxFrames) out[i] = 0.4f
                return maxFrames
            }
        }
        val session = AutoMixRenderSession(plan, sr, 1, 1f, 1f, aSource, bSource)
        val out = FloatArray(sr / 50)
        var firstMean = 0.0
        var lastMean = 0.0
        var blocks = 0
        while (!session.finished) {
            val n = session.renderNext(out)
            assertTrue(n > 0)
            var sum = 0.0
            for (i in 0 until n) {
                assertTrue(abs(out[i]) <= 1.0001f)
                sum += out[i]
            }
            if (blocks < 5) firstMean += sum / n / 5
            blocks++
            if (session.finished) lastMean = sum / n
        }
        assertEquals(0.2, firstMean, 0.02)
        assertEquals(0.4, lastMean, 0.02)
    }

    private fun clickTrack(
        sr: Int,
        durationSec: Double,
        periodSamples: Double,
        startTimeSec: Double = 0.0,
    ): FloatArray {
        val samples = FloatArray((sr * durationSec).toInt())
        val firstOffset = (startTimeSec * sr).toInt()
        val clickLen = sr / 100
        var start = firstOffset
        while (start < samples.size - clickLen) {
            for (i in 0 until clickLen) {
                val env = (1.0 - i.toDouble() / clickLen)
                val tone = sin(2.0 * PI * 1800.0 * i / sr)
                samples[start + i] = (0.9 * env * tone).toFloat()
            }
            start = (start + periodSamples).toInt()
        }
        return samples
    }
}