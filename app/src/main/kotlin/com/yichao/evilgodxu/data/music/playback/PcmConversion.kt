package com.yichao.evilgodxu.data.music.playback

import android.media.AudioFormat
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.roundToLong

/** 线性 PCM 读写：样本统一按左对齐 32 位整型中转 */
@OptIn(UnstableApi::class)
internal object PcmConversion {

    /** 播放头与帧计数都是按无符号 32 位回绕的值 */
    const val UNSIGNED_INT_MASK = 0xFFFFFFFFL

    private const val MICROS_PER_SECOND = 1_000_000L

    /** 每样本字节数；未知编码按调用方约定抛错，不做静默兜底 */
    fun byteDepth(pcmEncoding: Int): Int = when (pcmEncoding) {
        C.ENCODING_PCM_8BIT -> 1
        C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 2
        C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 3
        C.ENCODING_PCM_32BIT,
        C.ENCODING_PCM_32BIT_BIG_ENDIAN,
        C.ENCODING_PCM_FLOAT,
        C.ENCODING_PCM_FLOAT_BIG_ENDIAN -> 4

        C.ENCODING_PCM_DOUBLE, C.ENCODING_PCM_DOUBLE_BIG_ENDIAN -> 8
        else -> throw IllegalArgumentException("未知的 PCM 编码：$pcmEncoding")
    }

    /** 一帧（含全部声道）的字节数 */
    fun frameSize(pcmEncoding: Int, channelCount: Int): Int =
        byteDepth(pcmEncoding) * channelCount

    /** 是否为线性 PCM；压缩编码与直通编码都不在此列 */
    fun isLinearPcm(pcmEncoding: Int): Boolean = when (pcmEncoding) {
        C.ENCODING_PCM_8BIT,
        C.ENCODING_PCM_16BIT,
        C.ENCODING_PCM_16BIT_BIG_ENDIAN,
        C.ENCODING_PCM_24BIT,
        C.ENCODING_PCM_24BIT_BIG_ENDIAN,
        C.ENCODING_PCM_32BIT,
        C.ENCODING_PCM_32BIT_BIG_ENDIAN,
        C.ENCODING_PCM_FLOAT,
        C.ENCODING_PCM_FLOAT_BIG_ENDIAN,
        C.ENCODING_PCM_DOUBLE,
        C.ENCODING_PCM_DOUBLE_BIG_ENDIAN -> true

        else -> false
    }

    /** 声道掩码；不可映射时为 CHANNEL_INVALID */
    fun audioTrackChannelConfig(channelCount: Int): Int = when (channelCount) {
        1 -> AudioFormat.CHANNEL_OUT_MONO
        2 -> AudioFormat.CHANNEL_OUT_STEREO
        3 -> AudioFormat.CHANNEL_OUT_STEREO or AudioFormat.CHANNEL_OUT_FRONT_CENTER
        4 -> AudioFormat.CHANNEL_OUT_QUAD
        5 -> AudioFormat.CHANNEL_OUT_QUAD or AudioFormat.CHANNEL_OUT_FRONT_CENTER
        6 -> AudioFormat.CHANNEL_OUT_5POINT1
        7 -> AudioFormat.CHANNEL_OUT_5POINT1 or AudioFormat.CHANNEL_OUT_BACK_CENTER
        8 -> AudioFormat.CHANNEL_OUT_7POINT1_SURROUND
        10 -> AudioFormat.CHANNEL_OUT_5POINT1POINT4
        12 -> AudioFormat.CHANNEL_OUT_7POINT1POINT4
        13 -> AudioFormat.CHANNEL_OUT_FRONT_LEFT or
            AudioFormat.CHANNEL_OUT_FRONT_CENTER or
            AudioFormat.CHANNEL_OUT_FRONT_RIGHT or
            AudioFormat.CHANNEL_OUT_SIDE_LEFT or
            AudioFormat.CHANNEL_OUT_SIDE_RIGHT or
            AudioFormat.CHANNEL_OUT_TOP_FRONT_LEFT or
            AudioFormat.CHANNEL_OUT_TOP_FRONT_CENTER or
            AudioFormat.CHANNEL_OUT_TOP_FRONT_RIGHT or
            AudioFormat.CHANNEL_OUT_TOP_BACK_LEFT or
            AudioFormat.CHANNEL_OUT_TOP_BACK_RIGHT or
            AudioFormat.CHANNEL_OUT_BOTTOM_FRONT_LEFT or
            AudioFormat.CHANNEL_OUT_BOTTOM_FRONT_CENTER or
            AudioFormat.CHANNEL_OUT_BOTTOM_FRONT_RIGHT

        14 -> AudioFormat.CHANNEL_OUT_9POINT1POINT4
        16 -> AudioFormat.CHANNEL_OUT_9POINT1POINT6
        24 -> AudioFormat.CHANNEL_OUT_7POINT1POINT4 or
            AudioFormat.CHANNEL_OUT_FRONT_LEFT_OF_CENTER or
            AudioFormat.CHANNEL_OUT_FRONT_RIGHT_OF_CENTER or
            AudioFormat.CHANNEL_OUT_BACK_CENTER or
            AudioFormat.CHANNEL_OUT_TOP_CENTER or
            AudioFormat.CHANNEL_OUT_TOP_FRONT_CENTER or
            AudioFormat.CHANNEL_OUT_TOP_BACK_CENTER or
            AudioFormat.CHANNEL_OUT_TOP_SIDE_LEFT or
            AudioFormat.CHANNEL_OUT_TOP_SIDE_RIGHT or
            AudioFormat.CHANNEL_OUT_BOTTOM_FRONT_LEFT or
            AudioFormat.CHANNEL_OUT_BOTTOM_FRONT_RIGHT or
            AudioFormat.CHANNEL_OUT_BOTTOM_FRONT_CENTER or
            AudioFormat.CHANNEL_OUT_LOW_FREQUENCY_2

        else -> AudioFormat.CHANNEL_INVALID
    }

    /** 读一个样本为左对齐 32 位；浮点先钳到 [-1,1] */
    fun readAs32BitIntPcm(buffer: ByteBuffer, pcmEncoding: Int): Int = when (pcmEncoding) {
        C.ENCODING_PCM_8BIT ->
            ((buffer.get().toInt() and 0xFF) - 128) shl 24

        C.ENCODING_PCM_16BIT ->
            ((buffer.get().toInt() and 0xFF) shl 16) or
                ((buffer.get().toInt() and 0xFF) shl 24)

        C.ENCODING_PCM_16BIT_BIG_ENDIAN ->
            ((buffer.get().toInt() and 0xFF) shl 24) or
                ((buffer.get().toInt() and 0xFF) shl 16)

        C.ENCODING_PCM_24BIT ->
            ((buffer.get().toInt() and 0xFF) shl 8) or
                ((buffer.get().toInt() and 0xFF) shl 16) or
                ((buffer.get().toInt() and 0xFF) shl 24)

        C.ENCODING_PCM_24BIT_BIG_ENDIAN ->
            ((buffer.get().toInt() and 0xFF) shl 24) or
                ((buffer.get().toInt() and 0xFF) shl 16) or
                ((buffer.get().toInt() and 0xFF) shl 8)

        C.ENCODING_PCM_32BIT ->
            (buffer.get().toInt() and 0xFF) or
                ((buffer.get().toInt() and 0xFF) shl 8) or
                ((buffer.get().toInt() and 0xFF) shl 16) or
                ((buffer.get().toInt() and 0xFF) shl 24)

        C.ENCODING_PCM_32BIT_BIG_ENDIAN ->
            ((buffer.get().toInt() and 0xFF) shl 24) or
                ((buffer.get().toInt() and 0xFF) shl 16) or
                ((buffer.get().toInt() and 0xFF) shl 8) or
                (buffer.get().toInt() and 0xFF)

        C.ENCODING_PCM_FLOAT -> floatToPcm32(constrain(readLittleEndianFloat(buffer), -1f, 1f))

        C.ENCODING_PCM_FLOAT_BIG_ENDIAN ->
            floatToPcm32(
                constrain(
                    java.lang.Float.intBitsToFloat(reverseBytes(readLittleEndianInt(buffer))),
                    -1f,
                    1f,
                )
            )

        C.ENCODING_PCM_DOUBLE -> doubleToPcm32(constrain(readLittleEndianDouble(buffer), -1.0, 1.0))

        C.ENCODING_PCM_DOUBLE_BIG_ENDIAN ->
            doubleToPcm32(
                constrain(
                    java.lang.Double.longBitsToDouble(
                        reverseBytes(readLittleEndianLong(buffer))
                    ),
                    -1.0,
                    1.0,
                )
            )

        else -> throw IllegalStateException("未知的 PCM 编码：$pcmEncoding")
    }

    /**
     * 读一个小端浮点样本。
     *
     * 浮点与双精度分支不走 `ByteBuffer.getFloat`：那个方法按缓冲声明的 order 解释字节，而解码器交来的
     * 直接缓冲经 JNI 创建后一律是 BIG_ENDIAN，数据本身却是小端——按 order 读会让整段样本字节颠倒。
     * 字节序由编码本身给定（`ENCODING_PCM_FLOAT` 即小端），故与整型分支一样按字节显式拼装。
     */
    fun readLittleEndianFloat(buffer: ByteBuffer): Float =
        java.lang.Float.intBitsToFloat(readLittleEndianInt(buffer))

    private fun readLittleEndianDouble(buffer: ByteBuffer): Double =
        java.lang.Double.longBitsToDouble(readLittleEndianLong(buffer))

    private fun readLittleEndianInt(buffer: ByteBuffer): Int {
        val b0 = buffer.get().toInt() and 0xFF
        val b1 = buffer.get().toInt() and 0xFF
        val b2 = buffer.get().toInt() and 0xFF
        val b3 = buffer.get().toInt() and 0xFF
        return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
    }

    private fun readLittleEndianLong(buffer: ByteBuffer): Long {
        var value = 0L
        for (shift in 0 until 64 step 8) {
            value = value or ((buffer.get().toLong() and 0xFF) shl shift)
        }
        return value
    }

    private fun reverseBytes(value: Int): Int = Integer.reverseBytes(value)

    private fun reverseBytes(value: Long): Long = java.lang.Long.reverseBytes(value)

    /** 把左对齐的 32 位整型写成目标编码，取高位字节 */
    fun write32BitIntPcm(buffer: ByteBuffer, pcm32Bit: Int, pcmEncoding: Int) {
        when (pcmEncoding) {
            C.ENCODING_PCM_32BIT -> {
                buffer.put(pcm32Bit.toByte())
                buffer.put((pcm32Bit shr 8).toByte())
                buffer.put((pcm32Bit shr 16).toByte())
                buffer.put((pcm32Bit shr 24).toByte())
            }

            C.ENCODING_PCM_24BIT -> {
                buffer.put((pcm32Bit shr 8).toByte())
                buffer.put((pcm32Bit shr 16).toByte())
                buffer.put((pcm32Bit shr 24).toByte())
            }

            C.ENCODING_PCM_16BIT -> {
                buffer.put((pcm32Bit shr 16).toByte())
                buffer.put((pcm32Bit shr 24).toByte())
            }

            C.ENCODING_PCM_8BIT -> buffer.put(((pcm32Bit shr 24) + 128).toByte())

            C.ENCODING_PCM_32BIT_BIG_ENDIAN -> {
                buffer.put((pcm32Bit shr 24).toByte())
                buffer.put((pcm32Bit shr 16).toByte())
                buffer.put((pcm32Bit shr 8).toByte())
                buffer.put(pcm32Bit.toByte())
            }

            C.ENCODING_PCM_24BIT_BIG_ENDIAN -> {
                buffer.put((pcm32Bit shr 24).toByte())
                buffer.put((pcm32Bit shr 16).toByte())
                buffer.put((pcm32Bit shr 8).toByte())
            }

            C.ENCODING_PCM_16BIT_BIG_ENDIAN -> {
                buffer.put((pcm32Bit shr 24).toByte())
                buffer.put((pcm32Bit shr 16).toByte())
            }

            C.ENCODING_PCM_FLOAT -> buffer.putFloat(pcm32ToFloat(pcm32Bit))

            C.ENCODING_PCM_FLOAT_BIG_ENDIAN ->
                buffer.putInt(
                    Integer.reverseBytes(java.lang.Float.floatToIntBits(pcm32ToFloat(pcm32Bit)))
                )

            C.ENCODING_PCM_DOUBLE -> buffer.putDouble(pcm32ToDouble(pcm32Bit))

            C.ENCODING_PCM_DOUBLE_BIG_ENDIAN ->
                buffer.putLong(
                    java.lang.Long.reverseBytes(
                        java.lang.Double.doubleToLongBits(pcm32ToDouble(pcm32Bit))
                    )
                )

            else -> throw IllegalStateException("未知的 PCM 编码：$pcmEncoding")
        }
    }

    fun sampleCountToDurationUs(sampleCount: Long, sampleRate: Int): Long {
        if (sampleRate <= 0) return 0L
        return sampleCount * MICROS_PER_SECOND / sampleRate
    }

    fun durationUsToSampleCount(durationUs: Long, sampleRate: Int): Long {
        if (sampleRate <= 0) return 0L
        return (durationUs * sampleRate + MICROS_PER_SECOND - 1) / MICROS_PER_SECOND
    }

    fun mediaDurationForPlayoutDuration(playoutDurationUs: Long, speed: Float): Long {
        if (speed == 1f) return playoutDurationUs
        return (playoutDurationUs.toDouble() * speed).roundToLong()
    }

    fun usToMs(durationUs: Long): Long = durationUs / 1_000L

    fun constrain(value: Float, min: Float, max: Float): Float = value.coerceIn(min, max)

    fun constrain(value: Double, min: Double, max: Double): Double = value.coerceIn(min, max)

    /**
     * 左对齐 32 位样本乘线性增益，末尾一次四舍五入，越界饱和。
     * 增益可大于 1：安静曲目要抬，抬过头按满幅截住，不回绕。
     * 单次双精度乘只在 32 位末尾舍一等，比先压到 16/24 位再乘干净。
     */
    fun scalePcm32(pcm32Bit: Int, gain: Float): Int {
        if (gain == 1f) return pcm32Bit
        return (pcm32Bit.toDouble() * gain)
            .roundToLong()
            .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())
            .toInt()
    }

    private fun floatToPcm32(value: Float): Int =
        if (value < 0f) {
            (-value * Int.MIN_VALUE).toInt()
        } else {
            (value * Int.MAX_VALUE).toInt()
        }

    private fun doubleToPcm32(value: Double): Int =
        // 双精度到 32 位取四舍五入：截断会把误差留成向下的偏置，重采样输出不再有原始量化台阶
        (value * ALIGNED_FULL_SCALE).roundToLong()
            .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())
            .toInt()

    /** 左对齐 32 位整型的满幅刻度 */
    private const val ALIGNED_FULL_SCALE = 2147483648.0

    private fun pcm32ToFloat(pcm32Bit: Int): Float =
        if (pcm32Bit < 0) {
            -pcm32Bit.toFloat() / Int.MIN_VALUE
        } else {
            pcm32Bit.toFloat() / Int.MAX_VALUE
        }

    private fun pcm32ToDouble(pcm32Bit: Int): Double =
        if (pcm32Bit < 0) {
            -pcm32Bit.toDouble() / Int.MIN_VALUE
        } else {
            pcm32Bit.toDouble() / Int.MAX_VALUE
        }
}
