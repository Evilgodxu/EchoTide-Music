package com.yichao.evilgodxu.data.music.playback.automix

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * 纯 Kotlin 声学画像提取：静音边界、频谱通量起音、节拍梳状网格、小节重音相位、
 * 调式模板相关性调性与 50ms 频带特征。只持有紧凑特征数组，不保留 PCM。
 */
internal object AutoMixSegmentAnalyzer {
    const val ANALYSIS_SAMPLE_RATE = 22050
    const val FEATURE_STEP_US = 50_000L
    const val MIN_KEY_CORRELATION = 0.35f

    private const val ONSET_FFT_SIZE = 1024
    private const val ONSET_HOP = 256
    private const val CHROMA_FFT_SIZE = 4096

    private val MAJOR_PROFILE = doubleArrayOf(
        6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88,
    )
    private val MINOR_PROFILE = doubleArrayOf(
        6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17,
    )

    fun analyze(mono: FloatArray, sampleRate: Int, startUs: Long, sideMono: FloatArray? = null): AutoMixSegmentFeatures {
        require(sampleRate > 0)
        val durationUs = (mono.size.toDouble() * 1_000_000.0 / sampleRate).roundToLong()
        if (mono.size < sampleRate / 2) {
            return emptyFeatures(startUs, durationUs)
        }
        val x = if (sampleRate == ANALYSIS_SAMPLE_RATE) mono else resampleLinear(mono, sampleRate, ANALYSIS_SAMPLE_RATE)
        // 侧信号与主信号走同一重采样路径，保证 rms/自相关帧索引与 sideRatio 严格同一时间戳
        val side: FloatArray? = if (sideMono != null && sideMono.size >= mono.size) {
            val trimmedSide = if (sideMono.size == mono.size) sideMono else sideMono.copyOf(mono.size)
            if (sampleRate == ANALYSIS_SAMPLE_RATE) trimmedSide else resampleLinear(trimmedSide, sampleRate, ANALYSIS_SAMPLE_RATE)
        } else {
            null
        }
        val sr = ANALYSIS_SAMPLE_RATE

        val silenceFrame = sr / 50 // 20ms
        val silenceHop = sr / 100 // 10ms
        val rmsDb20 = FloatArray(max(1, (x.size - silenceFrame) / silenceHop + 1))
        var peakDb = -120f
        for (i in rmsDb20.indices) {
            val offset = i * silenceHop
            var sumSq = 0.0
            val end = minOf(offset + silenceFrame, x.size)
            for (j in offset until end) sumSq += x[j].toDouble() * x[j]
            val rms = sqrt(sumSq / silenceFrame.coerceAtMost(end - offset).coerceAtLeast(1))
            val db = (20.0 * ln(max(rms, 1e-7)) / ln(10.0)).toFloat()
            rmsDb20[i] = db
            if (db > peakDb) peakDb = db
        }
        val silenceThreshold = maxOf(-52f, peakDb - 42f)
        val firstActive = rmsDb20.indexOfFirst { it >= silenceThreshold }.takeIf { it >= 0 } ?: 0
        val lastActive = rmsDb20.indexOfLast { it >= silenceThreshold }.takeIf { it >= 0 } ?: (rmsDb20.lastIndex)
        val leadingSilenceUs = (firstActive.toLong() * 10_000L - 10_000L).coerceIn(0L, durationUs)
        val contentEndUs = minOf(durationUs, lastActive * 10_000L + 20_000L)
        val trailingSilenceUs = (durationUs - contentEndUs).coerceAtLeast(0L)

        val window = hann(ONSET_FFT_SIZE)
        val fft = Radix2Fft(ONSET_FFT_SIZE)
        val real = FloatArray(ONSET_FFT_SIZE)
        val imag = FloatArray(ONSET_FFT_SIZE)
        val prevLogMag = FloatArray(ONSET_FFT_SIZE / 2)
        val logMag = FloatArray(ONSET_FFT_SIZE / 2)
        val fluxCount = ((x.size - ONSET_FFT_SIZE) / ONSET_HOP + 1).coerceAtLeast(0)
        val fluxRaw = FloatArray(fluxCount)
        val bandBass = FloatArray(fluxCount)
        val bandMid = FloatArray(fluxCount)
        val bandTotal = FloatArray(fluxCount)
        val maxBin = (8000.0 / sr * ONSET_FFT_SIZE).toInt().coerceIn(2, ONSET_FFT_SIZE / 2 - 1)
        val bassEnd = (200.0 / sr * ONSET_FFT_SIZE).toInt().coerceAtLeast(1)
        val midEnd = (2500.0 / sr * ONSET_FFT_SIZE).toInt().coerceAtMost(maxBin)
        for (f in 0 until fluxCount) {
            val base = f * ONSET_HOP
            for (n in 0 until ONSET_FFT_SIZE) {
                real[n] = x[base + n] * window[n]
                imag[n] = 0f
            }
            fft.forward(real, imag)
            var flux = 0.0
            var bBass = 0.0
            var bMid = 0.0
            var bTotal = 0.0
            for (k in 1..maxBin) {
                val power = real[k].toDouble() * real[k] + imag[k].toDouble() * imag[k]
                bTotal += power
                when {
                    k <= bassEnd -> bBass += power
                    k <= midEnd -> bMid += power
                }
                if (k in 2..360) {
                    val lm = ln(1.0 + sqrt(power))
                    logMag[k] = lm.toFloat()
                    val diff = lm - prevLogMag[k]
                    if (diff > 0.0) flux += diff
                    prevLogMag[k] = lm.toFloat()
                }
            }
            fluxRaw[f] = flux.toFloat()
            bandBass[f] = bBass.toFloat()
            bandMid[f] = bMid.toFloat()
            bandTotal[f] = bTotal.toFloat()
        }

        // 自适应局部均值门限，突出比背景更突出的起音峰
        val prefix = DoubleArray(fluxCount + 1)
        for (i in 0 until fluxCount) prefix[i + 1] = prefix[i] + fluxRaw[i]
        val onset = FloatArray(fluxCount)
        val radius = 14
        for (i in 0 until fluxCount) {
            val lo = (i - radius).coerceAtLeast(0)
            val hi = (i + radius + 1).coerceAtMost(fluxCount)
            val mean = (prefix[hi] - prefix[lo]) / (hi - lo)
            onset[i] = max(0.0, fluxRaw[i] - mean * 1.08).toFloat()
        }

        val fps = sr.toDouble() / ONSET_HOP
        val tempo = estimateTempoAndPhase(onset, fps, barAccentOf(bandBass, onset))

        val (chroma, key) = estimateChromaAndKey(x, sr)
        val featureCount = (durationUs / FEATURE_STEP_US).toInt().coerceIn(1, 2000)
        val rmsDb = FloatArray(featureCount)
        val bassRatio = FloatArray(featureCount)
        val midRatio = FloatArray(featureCount)
        val hopUs = ONSET_HOP.toDouble() * 1_000_000.0 / sr
        val sideAvailable = side != null && side.size >= x.size
        for (i in 0 until featureCount) {
            val fromSample = (i * sr.toLong() * FEATURE_STEP_US / 1_000_000L).toInt()
            val toSample = minOf(x.size, ((i + 1) * sr.toLong() * FEATURE_STEP_US / 1_000_000L).toInt())
            var sumSq = 0.0
            for (j in fromSample until toSample) sumSq += x[j].toDouble() * x[j]
            val countSamples = (toSample - fromSample).coerceAtLeast(1)
            val rms = if (toSample > fromSample) sqrt(sumSq / countSamples) else 0.0
            rmsDb[i] = (20.0 * ln(max(rms, 1e-7)) / ln(10.0)).toFloat()

            val frameStart = floor((i * FEATURE_STEP_US - ONSET_FFT_SIZE * 500_000.0 / sr) / hopUs)
                .toInt().coerceIn(0, (fluxCount - 1).coerceAtLeast(0))
            val frameEndExclusive = ceil(((i + 1) * FEATURE_STEP_US - ONSET_FFT_SIZE * 500_000.0 / sr) / hopUs)
                .toInt().coerceIn(frameStart + 1, fluxCount.coerceAtLeast(1))
            var b = 0.0
            var m = 0.0
            var t = 0.0
            if (fluxCount > 0) {
                for (f in frameStart until minOf(frameEndExclusive, fluxCount)) {
                    b += bandBass[f]
                    m += bandMid[f]
                    t += bandTotal[f]
                }
            }
            if (t > 1e-12) {
                bassRatio[i] = (b / t).toFloat()
                midRatio[i] = (m / t).toFloat()
            }
        }

        val referenceDb = computeReferenceDb(rmsDb, featureCount, FEATURE_STEP_US)
        val vocalBand = computeVocalBandStats(x, if (sideAvailable) side else null, featureCount)
        val (firstVocalOnsetUs, vocalConfidence) = findFirstVocalOnset(
            vocalBand,
            startUs,
            leadingSilenceUs,
        )
        val lastPhraseEndUs = findLastPhraseEnd(
            rmsDb,
            vocalBand,
            referenceDb,
            startUs,
            durationUs,
            trailingSilenceUs,
        )
        return AutoMixSegmentFeatures(
            startUs = startUs,
            segmentDurationUs = durationUs,
            leadingSilenceUs = leadingSilenceUs,
            trailingSilenceUs = trailingSilenceUs,
            tempoBpm = tempo.bpm,
            tempoConfidence = tempo.confidence,
            beatPeriodUs = tempo.beatPeriodUs,
            beatOffsetUs = tempo.beatOffsetUs,
            barOffsetUs = tempo.barOffsetUs,
            key = key,
            chroma = chroma,
            featureStepUs = FEATURE_STEP_US,
            rmsDb = rmsDb,
            bassRatio = bassRatio,
            midRatio = midRatio,
            firstVocalOnsetUs = firstVocalOnsetUs,
            lastPhraseEndUs = lastPhraseEndUs,
            firstVocalCueConfidence = vocalConfidence,
        )
    }

    private fun computeReferenceDb(rmsDb: FloatArray, featureCount: Int, stepUs: Long): Float {
        if (featureCount <= 0) return -90f
        val windowFrames = (2_000_000L / stepUs).toInt().coerceIn(1, featureCount)
        var bestPower = 0.0
        val prefix = DoubleArray(featureCount + 1)
        for (i in 0 until featureCount) {
            val db = rmsDb[i]
            prefix[i + 1] = prefix[i] + (if (db <= -120f) 0.0 else Math.pow(10.0, db.toDouble() / 10.0))
        }
        for (s in 0..featureCount - windowFrames) {
            val avg = (prefix[s + windowFrames] - prefix[s]) / windowFrames
            if (avg > bestPower) bestPower = avg
        }
        val db = if (bestPower <= 1e-13) -120.0 else 10.0 * ln(bestPower) / ln(10.0)
        return if (db <= -89.0) rmsDb.maxOrNull() ?: -90f else db.toFloat()
    }

    private fun meanDbFrames(rmsDb: FloatArray, fromIdx: Int, toIdxExclusive: Int): Double {
        val lo = fromIdx.coerceIn(0, rmsDb.size)
        val hi = toIdxExclusive.coerceIn(lo, rmsDb.size)
        if (hi <= lo) return -120.0
        var power = 0.0
        for (i in lo until hi) {
            val db = rmsDb[i]
            if (db > -120f) power += Math.pow(10.0, db.toDouble() / 10.0)
        }
        return if (power <= 1e-14) -120.0 else 10.0 * ln(power / (hi - lo)) / ln(10.0)
    }

    private class VocalBandStats(
        val db: FloatArray,
        val power: DoubleArray,
        val sideRatio: FloatArray,
        val acf: FloatArray,
    )

    /**
     * 轻量人声前端分离：用 210Hz–3400Hz 带通把贝斯/底鼓等低频伴奏滤出中侧信号，
     * 在人声频段内计算能量、立体声侧中比与 110–500Hz 基频自相关，避免全频能量被低频重音带偏。
     */
    private fun computeVocalBandStats(x: FloatArray, side: FloatArray?, featureCount: Int): VocalBandStats {
        val sr = ANALYSIS_SAMPLE_RATE
        val vbMid = bandpassVocalBand(x)
        val vbSide = if (side != null && side.size >= x.size) bandpassVocalBand(side) else null
        val db = FloatArray(featureCount)
        val power = DoubleArray(featureCount)
        val sideRatio = FloatArray(featureCount) { -1f }
        val acf = FloatArray(featureCount)
        val acfRate = sr / 2
        val acfWin = acfRate * 90 / 1000
        val lagMin = (acfRate / 500.0).toInt().coerceAtLeast(2)
        val lagMax = (acfRate / 110.0).toInt().coerceAtMost(acfWin - 8)
        val acfBuf = DoubleArray(acfWin)
        for (i in 0 until featureCount) {
            val fromSample = (i * sr.toLong() * FEATURE_STEP_US / 1_000_000L).toInt().coerceIn(0, x.size)
            val toSample = minOf(x.size, ((i + 1) * sr.toLong() * FEATURE_STEP_US / 1_000_000L).toInt())
            var sumSq = 0.0
            var sideSq = 0.0
            for (j in fromSample until toSample) {
                sumSq += vbMid[j].toDouble() * vbMid[j]
                if (vbSide != null) sideSq += vbSide[j].toDouble() * vbSide[j]
            }
            val countSamples = (toSample - fromSample).coerceAtLeast(1)
            val p = if (toSample > fromSample) sumSq / countSamples else 0.0
            power[i] = p
            db[i] = (10.0 * ln(max(p, 1e-12)) / ln(10.0)).toFloat()
            sideRatio[i] = if (vbSide != null && sumSq > 1e-12) (sideSq / sumSq).toFloat() else -1f

            val centerSample = (fromSample + toSample) / 2
            val baseDec = (centerSample - acfWin).coerceAtLeast(0)
            if (baseDec + acfWin * 2 < x.size) {
                var mean = 0.0
                for (j in 0 until acfWin) mean += vbMid[(baseDec + j * 2).coerceIn(0, vbMid.lastIndex)]
                mean /= acfWin
                var energy = 0.0
                for (j in 0 until acfWin) {
                    val v = vbMid[(baseDec + j * 2).coerceIn(0, vbMid.lastIndex)] - mean
                    acfBuf[j] = v
                    energy += v * v
                }
                var bestAcf = 0.0
                if (energy > 1e-10) {
                    for (lag in lagMin..lagMax) {
                        var c = 0.0
                        for (j in 0 until acfWin - lag) c += acfBuf[j] * acfBuf[j + lag]
                        val norm = c / energy
                        if (norm > bestAcf) bestAcf = norm
                    }
                }
                acf[i] = bestAcf.toFloat().coerceIn(0f, 1f)
            }
        }
        return VocalBandStats(db, power, sideRatio, acf)
    }

    private fun bandpassVocalBand(input: FloatArray): FloatArray {
        val sr = ANALYSIS_SAMPLE_RATE.toDouble()
        return applyBiquad(applyBiquad(input, biquadCoeffs(sr, 210.0, highPass = true)), biquadCoeffs(sr, 3400.0, highPass = false))
    }

    private fun biquadCoeffs(sr: Double, f0: Double, highPass: Boolean): DoubleArray {
        val w0 = 2.0 * Math.PI * f0 / sr
        val cosw = kotlin.math.cos(w0)
        val alpha = kotlin.math.sin(w0) / sqrt(2.0)
        val a0 = 1.0 + alpha
        val b0: Double
        val b1: Double
        if (highPass) {
            b0 = (1.0 + cosw) / 2.0
            b1 = -(1.0 + cosw)
        } else {
            b0 = (1.0 - cosw) / 2.0
            b1 = 1.0 - cosw
        }
        val b2 = b0
        return doubleArrayOf(b0 / a0, b1 / a0, b2 / a0, (-2.0 * cosw) / a0, (1.0 - alpha) / a0)
    }

    private fun applyBiquad(input: FloatArray, c: DoubleArray): FloatArray {
        val out = FloatArray(input.size)
        var x1 = 0.0
        var x2 = 0.0
        var y1 = 0.0
        var y2 = 0.0
        for (i in input.indices) {
            val x0 = input[i].toDouble()
            val y0 = c[0] * x0 + c[1] * x1 + c[2] * x2 - c[3] * y1 - c[4] * y2
            x2 = x1
            x1 = x0
            y2 = y1
            y1 = y0
            out[i] = y0.toFloat()
        }
        return out
    }

    /**
     * 小节重音包络：低频能量正向变化（底鼓/贝斯落点）与宽带起音通量各自归一后等权相加。
     * 只看低频能量会把持续铺底的贝斯当成重拍，叠加起音通量后只有真正「换拍」的位置才会突出。
     */
    private fun barAccentOf(bandBass: FloatArray, onset: FloatArray): FloatArray {
        val n = bandBass.size
        val bassFlux = FloatArray(n)
        for (i in 0 until n) {
            val diff = bandBass[i] - if (i > 0) bandBass[i - 1] else 0f
            if (diff > 0f) bassFlux[i] = diff
        }
        var bassMax = 0f
        var onsetMax = 0f
        for (i in 0 until n) {
            if (bassFlux[i] > bassMax) bassMax = bassFlux[i]
            if (onset[i] > onsetMax) onsetMax = onset[i]
        }
        if (bassMax <= 1e-9f && onsetMax <= 1e-9f) return FloatArray(n)
        val out = FloatArray(n)
        for (i in 0 until n) {
            val b = if (bassMax > 1e-9f) bassFlux[i] / bassMax else 0f
            val o = if (onsetMax > 1e-9f) onset[i] / onsetMax else 0f
            out[i] = b * 0.5f + o * 0.5f
        }
        return out
    }

    /** 首句人声起点：基于人声频段特征的局部抬升（相对前 4 秒底噪 >=7dB）+ 人声频段能量接近峰值
     * + 人声频段中置度 + 110–500Hz 谐波周期性联合判定，并要求随后持续约一秒不塌落。
     * 可滤除前奏中低基频贝斯/合成器重音与宽立体声间奏，只对真正的开唱抬升触发。
     */
    private fun findFirstVocalOnset(
        vb: VocalBandStats,
        startUs: Long,
        leadingSilenceUs: Long,
    ): Pair<Long, Float> {
        val n = vb.db.size
        if (n < 48) return -1L to 0f
        val minIdx = (leadingSilenceUs / FEATURE_STEP_US).toInt().coerceIn(0, n - 24)
        // 长前奏歌曲的首句人声常落在 30 秒之后，搜索窗覆盖整段头部分析窗
        val maxIdx = n - 30
        if (maxIdx <= minIdx) return -1L to 0f

        val powerPrefix = DoubleArray(n + 1)
        for (i in 0 until n) powerPrefix[i + 1] = powerPrefix[i] + vb.power[i]

        val refSearchStart = minIdx.coerceAtLeast(1)
        var refPower = 0.0
        for (s in refSearchStart..(maxIdx - 10).coerceAtLeast(refSearchStart)) {
            val avg = (powerPrefix[s + 10] - powerPrefix[s]) / 10.0
            if (avg > refPower) refPower = avg
        }
        if (refPower <= 1e-14) return -1L to 0f
        val refDb = 10.0 * ln(refPower) / ln(10.0)

        val scores = FloatArray(n)
        val windowFrames = 24
        val sideScratch = FloatArray(windowFrames)
        val acfScratch = FloatArray(windowFrames)
        // 先完整预计算逐帧得分，避免首帧命中早退时读不到后续乐句成熟帧的得分
        for (i in minIdx..maxIdx) {
            val nW = minOf(windowFrames, n - i)
            var sideCount = 0
            for (j in i until i + nW) {
                val srVal = vb.sideRatio[j]
                if (srVal >= 0f) sideScratch[sideCount++] = srVal
            }
            val meanSr = if (sideCount > 0) {
                var s = 0f
                for (k in 0 until sideCount) s += sideScratch[k]
                (s / sideCount).toDouble()
            } else {
                0.3
            }
            val energyScore = ((vb.db[i] - (refDb - 12.0)) / 5.0).coerceIn(0.0, 1.0)
            val centerScore = if (sideCount > 0) ((0.45 - meanSr) / 0.30).coerceIn(0.0, 1.0) else 0.55
            val harmScore = ((vb.acf[i] - 0.35) / 0.30).coerceIn(0.0, 1.0)
            scores[i] = (energyScore * 0.40 + centerScore * 0.30 + harmScore * 0.30).toFloat()
        }

        for (pass in 0..1) {
            val secondary = pass == 1
            for (i in minIdx..maxIdx) {
                val nW = minOf(windowFrames, n - i)
                val winPower = (powerPrefix[i + nW] - powerPrefix[i]) / nW
                val winDb = 10.0 * ln(max(winPower, 1e-12)) / ln(10.0)
                val relWin = winDb - refDb

                val baseLo = maxOf(minIdx, i - 80)
                var base: Double? = null
                var lift = Double.POSITIVE_INFINITY
                if (i - baseLo >= 16) {
                    val hist = DoubleArray(i - baseLo) { k -> vb.db[baseLo + k].toDouble() }
                    hist.sort()
                    val floorDb = hist[(hist.size * 0.3).toInt()]
                    base = floorDb
                    lift = winDb - floorDb
                }

                var sideCount = 0
                for (j in i until i + nW) {
                    val srVal = vb.sideRatio[j]
                    if (srVal >= 0f) sideScratch[sideCount++] = srVal
                }
                val meanSr = if (sideCount > 0) {
                    var s = 0f
                    for (k in 0 until sideCount) s += sideScratch[k]
                    (s / sideCount).toDouble()
                } else {
                    0.3
                }

                for (j in 0 until nW) acfScratch[j] = vb.acf[i + j]
                val sortedAcf = acfScratch.copyOf(nW).apply { sort() }
                val medAcf = sortedAcf[nW / 2]

                val fScore = scores[i]
                val hasLift = if (base != null) {
                    if (secondary) lift >= 2.5 else lift >= 7.0
                } else {
                    relWin >= -6.5
                }
                // 拨弦/打击类前奏音头峰值高但音符间衰减深，要求 1.2s 窗内 25 分位能量也维持在参考电平附近
                val sortedWinDb = DoubleArray(nW) { vb.db[i + it].toDouble() }.apply { sort() }
                val winFloorRelDb = sortedWinDb[(nW * 0.25).toInt()] - refDb
                val passGate = if (!secondary) {
                    relWin >= -6.0 && winFloorRelDb >= -9.5 && hasLift && meanSr <= 0.45 && medAcf >= 0.45 && fScore >= 0.50f
                } else {
                    relWin >= -6.5 && winFloorRelDb >= -9.5 && hasLift && meanSr <= 0.30 && medAcf >= 0.38 && fScore >= 0.42f
                }
                if (!passGate) continue

                var goodNext = 0
                val nextEnd = minOf(maxIdx, i + 18)
                for (j in i until nextEnd) {
                    if (vb.db[j] >= refDb - 15.0 && vb.acf[j] >= 0.35) goodNext++
                }
                if (goodNext < (if (secondary) 12 else 13)) continue

                // 渐强型前奏垫音常在 1.2s 内伪中置、随后 3.6s 变宽；要求后向 3.6s 仍有足够强中置帧占比
                val spanEnd = minOf(n, i + 72)
                var sideSpanCount = 0
                var centeredSpanCount = 0
                for (j in i until spanEnd) {
                    val srVal = vb.sideRatio[j]
                    if (srVal >= 0f) {
                        sideSpanCount++
                        if (srVal <= 0.40f) centeredSpanCount++
                    }
                }
                if (sideSpanCount > 0) {
                    val centeredFraction = centeredSpanCount.toFloat() / sideSpanCount
                    val minCentered = if (secondary) 0.55f else 0.35f
                    if (centeredFraction < minCentered) continue
                }

                val bIdx = if (secondary) {
                    // 触发窗可能已越过第一拍音节，从触发前 0.8s 的局部谷底正向找回起音帧，并留 2 帧气口
                    val vLo = maxOf(minIdx, i - 16)
                    var vIdx = vLo
                    for (j in vLo + 1..i) {
                        if (vb.db[j] < vb.db[vIdx]) vIdx = j
                    }
                    val valleyDb = vb.db[vIdx]
                    var onsetIdx = i
                    for (j in vIdx..i) {
                        if (vb.db[j] >= valleyDb + 6.0 && vb.acf[j] >= 0.35) {
                            onsetIdx = (j - 2).coerceAtLeast(vIdx)
                            break
                        }
                    }
                    onsetIdx
                } else {
                    val floorRef = if (base != null) base + 4.0 else refDb - 9.0
                    var backIdx = i
                    var k = i
                    val stopIdx = maxOf(minIdx, i - 16)
                    while (k > stopIdx && vb.db[k - 1] >= floorRef) {
                        backIdx = k - 1
                        k--
                    }
                    backIdx
                }
                var confidence = scores[i]
                for (j in i + 1 until minOf(n, i + 12)) {
                    if (scores[j] > confidence) confidence = scores[j]
                }
                return (startUs + bIdx * FEATURE_STEP_US) to confidence.coerceIn(0f, 1f)
            }
        }
        return -1L to 0f
    }

    /** 末句唱词收尾：最后一段高能量乐句跌入随后 1.2 秒不再回升的尾混响前的最后一个强帧 */
    private fun findLastPhraseEnd(
        rmsDb: FloatArray,
        vb: VocalBandStats,
        referenceDb: Float,
        startUs: Long,
        segmentDurationUs: Long,
        trailingSilenceUs: Long,
    ): Long {
        val n = rmsDb.size
        if (n < 30) return -1L
        val peakDb = rmsDb.maxOrNull() ?: return -1L
        val strongThreshold = maxOf(peakDb - 15f, referenceDb - 12f)
        val minIdx = 16
        val contentEndIdx = ((segmentDurationUs - trailingSilenceUs) / FEATURE_STEP_US).toInt()
            .coerceIn(minIdx, n - 1)
        // 只要求唱词结束后至少留有一段低能量尾（混响衰减或静音），尾部太近没有观测窗时不强行判
        val searchEndIdx = minOf(contentEndIdx + 10, n - 12).coerceAtLeast(minIdx)
        var lastStrongIdx = -1
        for (i in minIdx until searchEndIdx) {
            if (rmsDb[i] >= strongThreshold) lastStrongIdx = i
        }
        if (lastStrongIdx >= minIdx) {
            val framesAfter = minOf(24, n - lastStrongIdx - 1)
            if (framesAfter >= 16) {
                val beforeDb = meanDbFrames(rmsDb, (lastStrongIdx - 16).coerceAtLeast(0), lastStrongIdx + 1)
                val afterDb = meanDbFrames(rmsDb, lastStrongIdx + 1, lastStrongIdx + 1 + framesAfter)
                if (beforeDb - afterDb >= 12.0) {
                    return startUs + (lastStrongIdx + 1) * FEATURE_STEP_US
                }
            }
        }

        // 末句唱完后仍有较长纯器乐尾奏时，全频最后强帧会落在曲末收束上且后 1.2s 落差不够；
        // 兜底退回「人声频段最后一个高能平台退场处」，但要求全曲确有收束到静音且存在足够谐波人声帧（排除纯打击轨）
        val beforeTailDb = meanDbFrames(rmsDb, (contentEndIdx - 30).coerceAtLeast(0), contentEndIdx)
        val endDb = meanDbFrames(rmsDb, maxOf(contentEndIdx, n - 16), n)
        if (beforeTailDb - endDb < 20.0) return -1L

        val vbPowerPrefix = DoubleArray(n + 1)
        for (i in 0 until n) vbPowerPrefix[i + 1] = vbPowerPrefix[i] + vb.power[i]
        fun vbMeanDb(fromIdx: Int, frames: Int): Double {
            val s = fromIdx.coerceIn(0, n)
            val e = (s + frames).coerceIn(s, n)
            if (e <= s) return -120.0
            val avg = (vbPowerPrefix[e] - vbPowerPrefix[s]) / (e - s)
            return if (avg <= 1e-13) -120.0 else 10.0 * ln(avg) / ln(10.0)
        }
        val refSearchEnd = (contentEndIdx - 40).coerceAtLeast(1)
        var vbRefDb = -120.0
        for (s in 0 until refSearchEnd) {
            val v = vbMeanDb(s, 40)
            if (v > vbRefDb) vbRefDb = v
        }
        var harmFrames = 0
        for (i in 0 until contentEndIdx) {
            if (vb.acf[i] >= 0.45f && vb.db[i] >= vbRefDb - 10.0) harmFrames++
        }
        if (harmFrames < 120) return -1L

        var lastPlateauIdx = -1
        for (i in 0 until contentEndIdx) {
            if (vbMeanDb(i, 30) >= vbRefDb - 4.5 && vbMeanDb((i + 20).coerceAtMost(n - 1), 40) < vbRefDb - 5.5) {
                lastPlateauIdx = i
            }
        }
        if (lastPlateauIdx < 0) return -1L
        val endIdx = minOf(contentEndIdx, lastPlateauIdx + 12)
        return startUs + endIdx * FEATURE_STEP_US
    }

    private fun emptyFeatures(startUs: Long, durationUs: Long): AutoMixSegmentFeatures =
        AutoMixSegmentFeatures(
            startUs = startUs,
            segmentDurationUs = durationUs,
            leadingSilenceUs = 0L,
            trailingSilenceUs = 0L,
            tempoBpm = 0f,
            tempoConfidence = 0f,
            beatPeriodUs = 0L,
            beatOffsetUs = 0L,
            barOffsetUs = 0L,
            key = null,
            chroma = FloatArray(12),
            featureStepUs = FEATURE_STEP_US,
            rmsDb = floatArrayOf(-90f),
            bassRatio = floatArrayOf(0f),
            midRatio = floatArrayOf(0f),
        )

    private data class TempoEstimate(
        val bpm: Float,
        val confidence: Float,
        val beatPeriodUs: Long,
        val beatOffsetUs: Long,
        val barOffsetUs: Long,
    )

    private fun estimateTempoAndPhase(
        onset: FloatArray,
        fps: Double,
        barAccentWeights: FloatArray,
    ): TempoEstimate {
        val n = onset.size
        if (n < 64) return TempoEstimate(0f, 0f, 0L, 0L, 0L)
        val meanOnset = onset.sum().toDouble() / n
        if (meanOnset < 1e-7) return TempoEstimate(0f, 0f, 0L, 0L, 0L)

        val minPeriod = (60.0 * fps / 180.0).coerceAtLeast(2.0)
        val maxPeriod = (60.0 * fps / 68.0).coerceAtMost((n - 8).toDouble() / 3)
        if (maxPeriod <= minPeriod) return TempoEstimate(0f, 0f, 0L, 0L, 0L)

        var bestP = minPeriod
        var bestPhase = 0.0
        var bestScore = -1.0
        val coarsePhases = 16
        val periodSteps = ceil((maxPeriod - minPeriod) / 0.1).toInt().coerceAtLeast(1)
        for (pIdx in 0..periodSteps) {
            val period = minPeriod + (maxPeriod - minPeriod) * pIdx / periodSteps
            val bpm = 60.0 * fps / period
            val prior = 0.88 + 0.12 * exp(-0.5 * (ln(bpm / 120.0) / 0.5).let { it * it })
            for (step in 0 until coarsePhases) {
                val phase = period * step.toDouble() / coarsePhases
                val meanOnGrid = gridPeakMean(onset, phase, period)
                val score = meanOnGrid * prior
                if (score > bestScore) {
                    bestScore = score
                    bestP = period
                    bestPhase = phase
                }
            }
        }

        // 细修分数周期与相位，消除剩余量化误差
        var refinedP = bestP
        var refinedPhase = bestPhase
        var refinedGridMean = -1.0
        for (pIdx in -10..10) {
            val p = bestP + pIdx * 0.01
            if (p < minPeriod || p > maxPeriod) continue
            for (phIdx in -8..8) {
                val ph = (bestPhase + phIdx * 0.15).mod(p)
                val gridMean = gridPeakMean(onset, ph, p)
                if (gridMean > refinedGridMean) {
                    refinedGridMean = gridMean
                    refinedP = p
                    refinedPhase = ph
                }
            }
        }

        // 周期确定后再用线性插值把相位精确收拢到脉冲峰位
        var exactPhase = refinedPhase
        var exactPhaseScore = -1.0
        var stepPhase = refinedPhase - 2.0
        while (stepPhase <= refinedPhase + 2.0) {
            val score = gridMean(onset, stepPhase, refinedP)
            if (score > exactPhaseScore) {
                exactPhaseScore = score
                exactPhase = stepPhase.mod(refinedP)
            }
            stepPhase += 0.05
        }
        val actualGridMean = gridPeakMean(onset, exactPhase, refinedP)
        val bpm = (60.0 * fps / refinedP).toFloat()
        val periodUs = (60_000_000.0 / bpm).roundToLong().coerceAtLeast(100_000L)
        // 能量集中度：网格采样均值相对整段均值越高，说明起音越锁在周期网格上
        val confidence = (1.0 - meanOnset / actualGridMean.coerceAtLeast(meanOnset)).toFloat().coerceIn(0f, 1f)

        val offsetUs = ((exactPhase / fps) * 1_000_000.0).roundToLong().mod(periodUs)
        var bestBarResidue = 0
        var bestAccent = -1.0
        for (r in 0 until BEATS_PER_BAR.toInt()) {
            var accent = 0.0
            var count = 0
            var pos = exactPhase + r * refinedP
            while (pos < n) {
                // 起音峰与理论拍点有 1–2 帧抖动，取 ±2 帧内的局部峰值作该拍重音
                val frameIndex = pos.roundToInt()
                var peak = 0f
                val lo = (frameIndex - 2).coerceAtLeast(0)
                val hi = (frameIndex + 2).coerceAtMost(barAccentWeights.lastIndex)
                for (j in lo..hi) if (barAccentWeights[j] > peak) peak = barAccentWeights[j]
                if (frameIndex in barAccentWeights.indices) accent += peak
                count++
                pos += refinedP * BEATS_PER_BAR
            }
            val avg = if (count > 0) accent / count else 0.0
            if (avg > bestAccent) {
                bestAccent = avg
                bestBarResidue = r
            }
        }
        val barUs = ((exactPhase + bestBarResidue * refinedP) / fps * 1_000_000.0)
            .roundToLong().mod(periodUs * BEATS_PER_BAR)
        return TempoEstimate(bpm, confidence, periodUs, offsetUs, barUs)
    }

    private fun gridPeakMean(onset: FloatArray, phase: Double, periodFrames: Double): Double {
        val n = onset.size
        if (n < 3 || periodFrames <= 0.0) return 0.0
        var sum = 0.0
        var count = 0
        var pos = phase
        while (pos < n - 2) {
            val i = pos.toInt()
            if (i >= 1 && i + 1 < n) {
                sum += maxOf(onset[i - 1], onset[i], onset[i + 1])
                count++
            }
            pos += periodFrames
        }
        return if (count >= 8) sum / count else 0.0
    }

    private fun gridMean(onset: FloatArray, phase: Double, periodFrames: Double): Double {
        val n = onset.size
        if (n < 2 || periodFrames <= 0.0) return 0.0
        var sum = 0.0
        var count = 0
        var pos = phase
        while (pos < n - 1) {
            if (pos >= 0.0) {
                sum += interpolated(onset, pos)
                count++
            }
            pos += periodFrames
        }
        return if (count > 0) sum / count else 0.0
    }

    private fun estimateChromaAndKey(x: FloatArray, sr: Int): Pair<FloatArray, MusicalKey?> {
        val fft = Radix2Fft(CHROMA_FFT_SIZE)
        val window = hann(CHROMA_FFT_SIZE)
        val real = FloatArray(CHROMA_FFT_SIZE)
        val imag = FloatArray(CHROMA_FFT_SIZE)
        val hop = sr / 5
        val minFreq = 55.0
        val maxFreq = 1760.0
        val binPitch = IntArray(CHROMA_FFT_SIZE / 2) { -1 }
        for (k in 1 until CHROMA_FFT_SIZE / 2) {
            val f = k.toDouble() * sr / CHROMA_FFT_SIZE
            if (f in minFreq..maxFreq) {
                binPitch[k] = (12.0 * ln(f / 440.0) / ln(2.0)).roundToInt().mod(12)
            }
        }
        val chroma = FloatArray(12)
        var start = 0
        var windows = 0
        while (start + CHROMA_FFT_SIZE <= x.size && windows < 240) {
            for (n in 0 until CHROMA_FFT_SIZE) {
                real[n] = x[start + n] * window[n]
                imag[n] = 0f
            }
            fft.forward(real, imag)
            for (k in 1 until CHROMA_FFT_SIZE / 2) {
                val pc = binPitch[k]
                if (pc >= 0) {
                    val mag = sqrt(real[k].toDouble() * real[k] + imag[k].toDouble() * imag[k])
                    chroma[pc] += sqrt(mag).toFloat()
                }
            }
            start += hop
            windows++
        }
        var normSq = 0.0
        for (v in chroma) normSq += v.toDouble() * v
        val norm = sqrt(normSq)
        if (norm <= 1e-9) return chroma to null
        for (i in chroma.indices) chroma[i] = (chroma[i] / norm).toFloat()

        var bestCorr = -1.0
        var bestRoot = 0
        var bestMinor = false
        for (minor in listOf(false, true)) {
            val profile = if (minor) MINOR_PROFILE else MAJOR_PROFILE
            for (root in 0 until 12) {
                val rotated = DoubleArray(12) { chroma[(root + it) % 12].toDouble() }
                val corr = pearson(rotated, profile)
                if (corr > bestCorr) {
                    bestCorr = corr
                    bestRoot = root
                    bestMinor = minor
                }
            }
        }
        val key = if (bestCorr >= MIN_KEY_CORRELATION) MusicalKey(bestRoot, bestMinor, bestCorr.toFloat()) else null
        return chroma to key
    }

    private fun pearson(a: DoubleArray, b: DoubleArray): Double {
        val n = a.size
        var ma = 0.0
        var mb = 0.0
        for (i in 0 until n) {
            ma += a[i]
            mb += b[i]
        }
        ma /= n
        mb /= n
        var cov = 0.0
        var va = 0.0
        var vb = 0.0
        for (i in 0 until n) {
            val da = a[i] - ma
            val db = b[i] - mb
            cov += da * db
            va += da * da
            vb += db * db
        }
        val d = sqrt(va * vb)
        return if (d > 1e-12) cov / d else 0.0
    }

    private fun interpolated(arr: FloatArray, pos: Double): Double {
        val i = pos.toInt()
        if (i < 0 || i >= arr.size - 1) return 0.0
        val frac = pos - i
        return arr[i] * (1.0 - frac) + arr[i + 1] * frac
    }

    internal fun resampleLinear(input: FloatArray, fromRate: Int, toRate: Int): FloatArray {
        if (input.isEmpty()) return FloatArray(0)
        if (fromRate == toRate) return input.copyOf()
        val outSize = (input.size.toLong() * toRate / fromRate).toInt().coerceAtLeast(1)
        val out = FloatArray(outSize)
        val ratio = fromRate.toDouble() / toRate
        for (i in 0 until outSize) {
            val src = i * ratio
            val i0 = src.toInt().coerceIn(0, input.lastIndex)
            val i1 = (i0 + 1).coerceAtMost(input.lastIndex)
            val frac = (src - i0).toFloat()
            out[i] = input[i0] * (1f - frac) + input[i1] * frac
        }
        return out
    }

    private fun hann(size: Int): FloatArray = FloatArray(size) { i ->
        (0.5 - 0.5 * kotlin.math.cos(2.0 * Math.PI * i / (size - 1))).toFloat()
    }
}

/** 迭代式 radix-2 FFT，供后台声学分析使用（与频谱显示链解耦） */
internal class Radix2Fft(private val size: Int) {
    private val bitRev = IntArray(size)
    private val cosTable = FloatArray(size / 2)
    private val sinTable = FloatArray(size / 2)

    init {
        require(size > 0 && (size and (size - 1)) == 0) { "FFT 长度须为 2 的幂" }
        var bits = 0
        var tmp = size
        while (tmp > 1) {
            bits++
            tmp = tmp shr 1
        }
        for (i in 0 until size) {
            var rev = 0
            for (b in 0 until bits) if (i and (1 shl b) != 0) rev = rev or (1 shl (bits - 1 - b))
            bitRev[i] = rev
        }
        for (i in 0 until size / 2) {
            val angle = -2.0 * Math.PI * i / size
            cosTable[i] = kotlin.math.cos(angle).toFloat()
            sinTable[i] = kotlin.math.sin(angle).toFloat()
        }
    }

    fun forward(real: FloatArray, imag: FloatArray) {
        for (i in 0 until size) {
            val j = bitRev[i]
            if (j > i) {
                val tr = real[i]
                real[i] = real[j]
                real[j] = tr
                val ti = imag[i]
                imag[i] = imag[j]
                imag[j] = ti
            }
        }
        var len = 2
        while (len <= size) {
            val half = len / 2
            val step = size / len
            var i = 0
            while (i < size) {
                var k = 0
                for (j in i until i + half) {
                    val wr = cosTable[k]
                    val wi = sinTable[k]
                    val xr = real[j + half] * wr - imag[j + half] * wi
                    val xi = real[j + half] * wi + imag[j + half] * wr
                    real[j + half] = real[j] - xr
                    imag[j + half] = imag[j] - xi
                    real[j] += xr
                    imag[j] += xi
                    k += step
                }
                i += len
            }
            len = len shl 1
        }
    }
}
