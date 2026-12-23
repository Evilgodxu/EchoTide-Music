package com.yichao.evilgodxu.data.music.playback.automix

import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/**
 * 流式 WSOLA（Waveform Similarity Overlap-Add）变速不变调。
 *
 * rate 表示源/出采样速率比：每输出 1 帧在逻辑上消耗 rate 帧源样本；rate=1 原速、<1 放慢、>1 加快，
 * 音高由所选波形段自身周期保持。只供引擎线程单线程调用。
 */
internal class WsolaTimeStretcher(
    sampleRate: Int,
    private val channels: Int,
) {
    private val windowFrames: Int = (((sampleRate * 0.030).toInt() + 3) / 4 * 4).coerceAtLeast(64)
    private val hopOutFrames: Int = windowFrames / 4
    private val searchRadiusFrames: Int = (sampleRate * 0.010).toInt().coerceAtLeast(64)
    private val corrStride: Int = 2
    private val corrSampleCount: Int =
        (minOf(windowFrames - hopOutFrames, (sampleRate * 0.015).toInt()) / corrStride).coerceAtLeast(16)

    private val hann = FloatArray(windowFrames) { i ->
        (0.5 - 0.5 * cos(2.0 * Math.PI * i / (windowFrames - 1))).toFloat()
    }

    private var inputBuf = FloatArray(windowFrames * 16 * channels)
    private var bufferStartGlobalFrame = 0L
    private var pushedEndGlobalFrame = 0L
    private var inputEof = false

    private var nominalInputFrame = 0.0
    private var hasPrevSegment = false
    private val prevSegment = FloatArray(windowFrames * channels)

    private val olaAccum = FloatArray(windowFrames * channels)
    private val olaNorm = FloatArray(windowFrames)

    private var outQueue = FloatArray(windowFrames * 8 * channels)
    private var outHeadFrames = 0
    private var outCountFrames = 0

    private val pushScratch = FloatArray(maxOf(1024, windowFrames) * channels)

    /** 当前逻辑输入位置（相对首帧输入的全局帧坐标） */
    val logicalInputFrame: Double get() = nominalInputFrame

    fun pull(
        out: FloatArray,
        outOffsetFrames: Int,
        frames: Int,
        rate: Float,
        input: (FloatArray, Int) -> Int,
    ): Int {
        if (frames <= 0) return 0
        val safeRate = rate.coerceIn(0.4f, 2.5f)
        while (outCountFrames < frames) {
            synthesizeHop(safeRate, input)
        }
        System.arraycopy(outQueue, outHeadFrames * channels, out, outOffsetFrames * channels, frames * channels)
        outHeadFrames += frames
        outCountFrames -= frames
        return frames
    }

    private fun synthesizeHop(rate: Float, input: (FloatArray, Int) -> Int) {
        val expected = nominalInputFrame
        ensureInput(ceil(expected + searchRadiusFrames + windowFrames).toLong(), input)
        val bestStart = chooseWindowStart(expected)
        val baseArrayFrame = (bestStart - bufferStartGlobalFrame).toInt()

        for (i in 0 until windowFrames) {
            val weight = hann[i]
            olaNorm[i] = olaNorm[i] + weight
            val dstIdx = i * channels
            val sampleFrame = bestStart + i
            if (sampleFrame >= bufferStartGlobalFrame && sampleFrame < pushedEndGlobalFrame) {
                val srcIdx = (baseArrayFrame + i) * channels
                for (c in 0 until channels) {
                    val sample = inputBuf[srcIdx + c]
                    olaAccum[dstIdx + c] += sample * weight
                    prevSegment[dstIdx + c] = sample
                }
            } else {
                for (c in 0 until channels) prevSegment[dstIdx + c] = 0f
            }
        }

        ensureOutCapacity(outCountFrames + hopOutFrames)
        val outBaseFrame = outHeadFrames + outCountFrames
        for (i in 0 until hopOutFrames) {
            val invNorm = (1.0 / max(olaNorm[i].toDouble(), 1e-4)).toFloat()
            val srcIdx = i * channels
            val dstIdx = (outBaseFrame + i) * channels
            for (c in 0 until channels) {
                outQueue[dstIdx + c] = olaAccum[srcIdx + c] * invNorm
            }
        }
        outCountFrames += hopOutFrames

        // 累加器与权重左移一个合成 hop，尾部清零供下一跳继续累加
        val tailFrames = windowFrames - hopOutFrames
        System.arraycopy(olaAccum, hopOutFrames * channels, olaAccum, 0, tailFrames * channels)
        for (i in tailFrames * channels until windowFrames * channels) olaAccum[i] = 0f
        System.arraycopy(olaNorm, hopOutFrames, olaNorm, 0, tailFrames)
        for (i in tailFrames until windowFrames) olaNorm[i] = 0f

        nominalInputFrame += rate.toDouble() * hopOutFrames
        hasPrevSegment = true
    }

    private fun chooseWindowStart(expected: Double): Long {
        val baseStart = expected.toLong()
        val upperBound = minOf(
            baseStart + searchRadiusFrames,
            (pushedEndGlobalFrame - windowFrames).coerceAtLeast(0L),
        ).coerceAtLeast(0L)
        val minStart = minOf((baseStart - searchRadiusFrames).coerceAtLeast(0L), upperBound)
        if (!hasPrevSegment || upperBound <= minStart) return baseStart.coerceIn(minStart, upperBound)

        val overlapBase = hopOutFrames
        var targetEnergy = 0.0
        val targets = FloatArray(corrSampleCount)
        for (j in 0 until corrSampleCount) {
            val idx = (overlapBase + j * corrStride) * channels
            var sum = 0f
            for (c in 0 until channels) sum += prevSegment[idx + c]
            val mono = sum / channels
            targets[j] = mono
            targetEnergy += mono.toDouble() * mono
        }

        var bestPos = baseStart.coerceIn(minStart, upperBound)
        var bestScore = -Double.MAX_VALUE
        val step = 2L
        var pos = minStart
        while (pos <= upperBound) {
            var dot = 0.0
            var energy = 0.0
            for (j in 0 until corrSampleCount) {
                val globalFrame = pos + j * corrStride
                val arrIdx = (globalFrame - bufferStartGlobalFrame).toInt() * channels
                var sample = 0f
                if (globalFrame >= bufferStartGlobalFrame && globalFrame < pushedEndGlobalFrame) {
                    for (c in 0 until channels) sample += inputBuf[arrIdx + c]
                    sample /= channels
                }
                val s = sample.toDouble()
                dot += targets[j] * s
                energy += s * s
            }
            val score = dot / kotlin.math.sqrt(max(energy * targetEnergy, 1e-12))
            if (score > bestScore) {
                bestScore = score
                bestPos = pos
            }
            pos += step
        }
        return bestPos
    }

    private fun ensureInput(requiredEndGlobal: Long, input: (FloatArray, Int) -> Int) {
        while (!inputEof && pushedEndGlobalFrame < requiredEndGlobal) {
            val maxFrames = pushScratch.size / channels
            val framesRead = input(pushScratch, maxFrames).coerceIn(0, maxFrames)
            if (framesRead <= 0) {
                inputEof = true
                break
            }
            appendInput(pushScratch, framesRead)
        }
    }

    private fun appendInput(frames: FloatArray, count: Int) {
        compactInputIfNeeded(count)
        val writeOffsetFrames = (pushedEndGlobalFrame - bufferStartGlobalFrame).toInt()
        System.arraycopy(frames, 0, inputBuf, writeOffsetFrames * channels, count * channels)
        pushedEndGlobalFrame += count
    }

    private fun compactInputIfNeeded(extraFrames: Int) {
        val validFrames = (pushedEndGlobalFrame - bufferStartGlobalFrame).toInt()
        if ((validFrames + extraFrames) * channels <= inputBuf.size) return
        val keepFromGlobal = (nominalInputFrame.toLong() - searchRadiusFrames - 64L)
            .coerceAtLeast(bufferStartGlobalFrame)
            .coerceAtLeast(0L)
        val dropFrames = (keepFromGlobal - bufferStartGlobalFrame).toInt().coerceIn(0, validFrames)
        if (dropFrames > 0) {
            val remain = validFrames - dropFrames
            System.arraycopy(inputBuf, dropFrames * channels, inputBuf, 0, remain * channels)
            bufferStartGlobalFrame += dropFrames
        }
        val afterDrop = (pushedEndGlobalFrame - bufferStartGlobalFrame).toInt()
        if ((afterDrop + extraFrames) * channels > inputBuf.size) {
            val newFrames = afterDrop + extraFrames + windowFrames * 4
            inputBuf = inputBuf.copyOf(maxOf(inputBuf.size * 2, newFrames * channels))
        }
    }

    private fun ensureOutCapacity(neededFrames: Int) {
        val writeEndFrames = outHeadFrames + outCountFrames
        if (writeEndFrames + neededFrames <= outQueue.size / channels) return
        System.arraycopy(outQueue, outHeadFrames * channels, outQueue, 0, outCountFrames * channels)
        outHeadFrames = 0
        if (outCountFrames + neededFrames > outQueue.size / channels) {
            val newFrames = outCountFrames + neededFrames + hopOutFrames * 4
            outQueue = outQueue.copyOf(maxOf(outQueue.size * 2, newFrames * channels))
        }
    }
}
