package com.yichao.evilgodxu.data.music.playback.aiff

import com.yichao.evilgodxu.data.music.playback.pcm.PcmConversion
import com.yichao.evilgodxu.data.music.playback.codec.InProcessDecoder
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.data.music.playback.codec.pcmEncoding
import com.yichao.evilgodxu.data.music.playback.container.AiffCompression
import com.yichao.evilgodxu.data.music.playback.container.AiffCompressedStreamFormat
import java.nio.ByteBuffer

/**
 * AIFF-C 压缩码流解码：G.711 µ-law / A-law 与 Apple IMA4 ADPCM。
 *
 * G.711 每字节一个样本；IMA4 每个 34 字节声道块解出 64 个样本，
 * 多声道时按声道顺序整块排列，输出交错 16 位 PCM。
 */
internal class AiffCompressedDecoder(
    private val format: AiffCompressedStreamFormat,
) : InProcessDecoder {

    override val channelCount: Int = format.channelCount
    override val sampleRate: Int = format.sampleRate
    override var sampleCount: Int = 0
        private set

    private var samples = ShortArray(0)
    private val imaPredictor = IntArray(channelCount)
    private val imaStepIndex = IntArray(channelCount)

    override fun decode(data: ByteArray, length: Int) {
        require(length in 0..data.size) { "解码长度非法：$length" }
        when (format.compression) {
            AiffCompression.Ulaw, AiffCompression.Alaw -> decodeG711(data, length)
            AiffCompression.Ima4 -> decodeIma4(data, length)
        }
    }

    private fun decodeG711(data: ByteArray, length: Int) {
        val frames = length / channelCount
        if (frames <= 0) {
            sampleCount = 0
            return
        }
        val total = frames * channelCount
        ensureSamples(total)
        val ulaw = format.compression == AiffCompression.Ulaw
        for (i in 0 until total) {
            val value = if (ulaw) decodeUlaw(data[i].toInt() and 0xFF) else decodeAlaw(data[i].toInt() and 0xFF)
            samples[i] = value.toShort()
        }
        sampleCount = frames
    }

    private fun decodeIma4(data: ByteArray, length: Int) {
        val blockBytes = format.compression.encodedBytesPerUnit(channelCount)
        require(length >= blockBytes) { "IMA4 包长度不足：$length < $blockBytes" }
        val frames = AiffCompression.Ima4.framesPerUnit
        ensureSamples(frames * channelCount)
        for (channel in 0 until channelCount) {
            val blockOffset = channel * AiffCompression.IMA4_CHANNEL_BLOCK_BYTES
            val rawHeader = ((data[blockOffset].toInt() and 0xFF) shl 8) or
                (data[blockOffset + 1].toInt() and 0xFF)
            val signedHeader = rawHeader.toShort().toInt()
            val headerStep = signedHeader and 0x7F
            val headerPredictor = signedHeader and 0x7F.inv()
            // 与参考实现一致：步长索引相同且预测值偏差不大时沿用已有状态，抑制包间累计漂移
            val sameState = imaStepIndex[channel] == headerStep &&
                kotlin.math.abs(headerPredictor - imaPredictor[channel]) <= 0x7F
            if (!sameState) {
                imaStepIndex[channel] = headerStep
                imaPredictor[channel] = headerPredictor
            }
            if (imaStepIndex[channel] > MAX_STEP_INDEX) {
                throw IllegalArgumentException("IMA4 步长索引非法：${imaStepIndex[channel]}")
            }
            var outAt = channel
            for (m in 0 until frames step 2) {
                val packed = data[blockOffset + 2 + (m / 2)].toInt() and 0xFF
                samples[outAt] = expandNibble(channel, packed and 0x0F).toShort()
                outAt += channelCount
                samples[outAt] = expandNibble(channel, (packed shr 4) and 0x0F).toShort()
                outAt += channelCount
            }
        }
        sampleCount = frames
    }

    private fun expandNibble(channel: Int, nibble: Int): Int {
        val step = STEP_TABLE[imaStepIndex[channel]]
        var diff = step shr 3
        if (nibble and 4 != 0) diff += step
        if (nibble and 2 != 0) diff += step shr 1
        if (nibble and 1 != 0) diff += step shr 2
        val predictor = imaPredictor[channel]
        val next = if (nibble and 8 != 0) predictor - diff else predictor + diff
        val clamped = next.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        imaPredictor[channel] = clamped
        imaStepIndex[channel] = (imaStepIndex[channel] + INDEX_TABLE[nibble]).coerceIn(0, MAX_STEP_INDEX)
        return clamped
    }

    private fun ensureSamples(size: Int) {
        if (samples.size < size) samples = ShortArray(size)
    }

    override fun frameByteCount(encoding: PcmEncoding): Int =
        sampleCount * channelCount * encoding.bytesPerSample

    override fun writePcm(out: ByteBuffer, encoding: PcmEncoding): Int {
        if (sampleCount <= 0) return 0
        val start = out.position()
        val pcmEncoding = encoding.pcmEncoding()
        val total = sampleCount * channelCount
        for (i in 0 until total) {
            PcmConversion.write32BitIntPcm(out, samples[i].toInt() shl 16, pcmEncoding)
        }
        return out.position() - start
    }

    private companion object {
        const val MAX_STEP_INDEX = 88

        val INDEX_TABLE = intArrayOf(-1, -1, -1, -1, 2, 4, 6, 8, -1, -1, -1, -1, 2, 4, 6, 8)

        val STEP_TABLE = intArrayOf(
            7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31,
            34, 37, 41, 45, 50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143,
            157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658,
            724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024,
            3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
            15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767,
        )

        fun decodeUlaw(byte: Int): Int {
            val u = byte.inv() and 0xFF
            val sign = u and 0x80
            val exponent = (u shr 4) and 0x07
            val mantissa = u and 0x0F
            val magnitude = (((mantissa shl 3) + 0x84) shl exponent) - 0x84
            return if (sign != 0) -magnitude else magnitude
        }

        fun decodeAlaw(byte: Int): Int {
            val a = byte xor 0x55
            var value = (a and 0x0F) shl 4
            val segment = (a and 0x70) shr 4
            when (segment) {
                0 -> value += 8
                1 -> value += 0x108
                else -> {
                    value += 0x108
                    value = value shl (segment - 1)
                }
            }
            return if (a and 0x80 != 0) value else -value
        }
    }
}