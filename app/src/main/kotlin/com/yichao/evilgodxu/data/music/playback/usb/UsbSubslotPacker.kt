package com.yichao.evilgodxu.data.music.playback.usb

import androidx.media3.common.C
import com.yichao.evilgodxu.data.music.playback.PcmConversion
import java.nio.ByteBuffer
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** 左对齐 32 位整型满幅对应的归一化刻度 */
private const val ALIGNED_FULL_SCALE = 2147483648f

/** 定点乘法右移前的舍入项：半个单位，语义同四舍五入 */
private const val GAIN_ROUND_Q31 = 1L shl 30

/**
 * 打包成设备子槽：样本左对齐 32 位，宽度由设备档位决定，优先 24 位。
 * 返回末尾不足一个样本的字节数。
 *
 * 整型源在定点域里施加增益：32 位样本乘 Q31 增益只在末尾舍入一次，
 * 不会像单精度那样先把有效位压到 24 位。浮点源留在浮点域，它本就没有更多位可保。
 *
 * 增益按**帧**从 [gainFrom] 线性走到 [gainTo]：块边界的增益跳变属于幅度不连续，听感是 zipper；
 * 改成块内斜坡后只有斜率在块边界变化，幅度连续。逐帧而非逐样本推进——同一帧内各声道必须同增益，
 * 否则声像会在斜坡期间偏移（AAudio 的 RampLinear、media3 的 rampUpVolume 同样按帧推进）。
 */
internal fun packToSubslot(
    source: ByteBuffer,
    output: ByteBuffer,
    pcmEncoding: Int,
    subslotBytes: Int,
    frameBytes: Int,
    gainFrom: Float = 1f,
    gainTo: Float = gainFrom,
): Int {
    require(subslotBytes in 1..4) { "子槽宽度只能是 1..4 字节，收到 $subslotBytes" }
    require(frameBytes > 0) { "整帧字节数必须为正，收到 $frameBytes" }
    val bytesPerSample = PcmConversion.frameSize(pcmEncoding, 1)
    require(frameBytes % bytesPerSample == 0) {
        "整帧字节数 $frameBytes 不是单样本字节数 $bytesPerSample 的整数倍"
    }
    return if (pcmEncoding == C.ENCODING_PCM_FLOAT) {
        packFloat(source, output, subslotBytes, bytesPerSample, frameBytes, gainFrom, gainTo)
    } else {
        packInteger(source, output, pcmEncoding, subslotBytes, bytesPerSample, frameBytes, gainFrom, gainTo)
    }
}

/** 浮点源：读归一化样本，乘增益后按满幅折算 */
private fun packFloat(
    source: ByteBuffer,
    output: ByteBuffer,
    subslotBytes: Int,
    bytesPerSample: Int,
    frameBytes: Int,
    gainFrom: Float,
    gainTo: Float,
): Int {
    if (gainFrom != gainTo) {
        val frames = source.remaining() / frameBytes
        // 首帧在起点、末帧在目标，故分母是帧数减一；只有一帧时无从插值，直接落在目标
        val lastFrame = (frames - 1).coerceAtLeast(0)
        val delta = gainTo - gainFrom
        var frame = 0
        var bytesInFrame = 0
        var gain = gainFrom
        while (source.remaining() >= bytesPerSample) {
            if (bytesInFrame == 0) {
                gain = if (frame >= lastFrame) gainTo else gainFrom + delta * frame / lastFrame
            }
            val sample = PcmConversion.readLittleEndianFloat(source)
            writeSubslot(output, toAligned32(sample * gain), subslotBytes)
            bytesInFrame += bytesPerSample
            if (bytesInFrame >= frameBytes) {
                bytesInFrame = 0
                frame++
            }
        }
        return consumeLeftover(source)
    }
    // 满幅不动样本，省掉一次无意义的往返
    val unity = gainFrom >= 1f
    while (source.remaining() >= bytesPerSample) {
        val sample = PcmConversion.readLittleEndianFloat(source)
        writeSubslot(output, toAligned32(if (unity) sample else sample * gainFrom), subslotBytes)
    }
    return consumeLeftover(source)
}

/** 整型源：左对齐样本在定点域乘增益，末尾只舍入一次 */
private fun packInteger(
    source: ByteBuffer,
    output: ByteBuffer,
    pcmEncoding: Int,
    subslotBytes: Int,
    bytesPerSample: Int,
    frameBytes: Int,
    gainFrom: Float,
    gainTo: Float,
): Int {
    if (gainFrom != gainTo) {
        val frames = source.remaining() / frameBytes
        val lastFrame = (frames - 1).coerceAtLeast(0)
        val delta = gainTo - gainFrom
        var frame = 0
        var bytesInFrame = 0
        var gain = gainToQ31(gainFrom)
        while (source.remaining() >= bytesPerSample) {
            if (bytesInFrame == 0) {
                val frameGain = if (frame >= lastFrame) gainTo else gainFrom + delta * frame / lastFrame
                gain = gainToQ31(frameGain)
            }
            val sample = PcmConversion.readAs32BitIntPcm(source, pcmEncoding)
            writeSubslot(output, scaleQ31(sample, gain), subslotBytes)
            bytesInFrame += bytesPerSample
            if (bytesInFrame >= frameBytes) {
                bytesInFrame = 0
                frame++
            }
        }
        return consumeLeftover(source)
    }
    // 满幅不动样本：整型同宽时逐位无损
    val unity = gainFrom >= 1f
    val gain = gainToQ31(gainFrom)
    while (source.remaining() >= bytesPerSample) {
        val sample = PcmConversion.readAs32BitIntPcm(source, pcmEncoding)
        writeSubslot(output, if (unity) sample else scaleQ31(sample, gain), subslotBytes)
    }
    return consumeLeftover(source)
}

/** 线性增益转 Q31，越界按 0..1 收口 */
private fun gainToQ31(gain: Float): Long =
    (gain.coerceIn(0f, 1f).toDouble() * ALIGNED_FULL_SCALE).roundToLong()

/** 32 位样本乘 Q31 增益，末尾一次四舍五入 */
private fun scaleQ31(value: Int, gainQ31: Long): Int =
    ((value.toLong() * gainQ31 + GAIN_ROUND_Q31) shr 31).toInt()

/**
 * 归一化浮点转左对齐 32 位，越界按定标钳住。
 * 乘 2 的幂在单精度里精确无舍入，越界由 [roundToInt] 按饱和处理。
 */
private fun toAligned32(sample: Float): Int = (sample * ALIGNED_FULL_SCALE).roundToInt()

/** 余数消费掉，否则同一缓冲会反复读出同样的余数 */
private fun consumeLeftover(source: ByteBuffer): Int {
    val leftover = source.remaining()
    if (leftover > 0) source.position(source.limit())
    return leftover
}

/**
 * 写一个样本的高 subslotBytes 字节，小端。
 * 丢低位前按目标 LSB 四舍五入。
 * 不做抖动，深衰减靠子槽余量。
 */
internal fun writeSubslot(output: ByteBuffer, value: Int, subslotBytes: Int) {
    val skip = 4 - subslotBytes
    // 满幅加半 LSB 会越过 Int，先在 Long 加
    val rounded = if (skip == 0) {
        value
    } else {
        (value.toLong() + (1L shl (8 * skip - 1)))
            .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())
            .toInt()
    }
    for (index in 0 until subslotBytes) {
        output.put((rounded shr (8 * (skip + index))).toByte())
    }
}

/** 读一个子槽样本为左对齐 32 位，与 [writeSubslot] 互逆 */
internal fun readSubslot(source: ByteBuffer, subslotBytes: Int): Int {
    require(subslotBytes in 1..4) { "子槽宽度只能是 1..4 字节，收到 $subslotBytes" }
    val skip = 4 - subslotBytes
    var value = 0
    for (index in 0 until subslotBytes) {
        value = value or ((source.get().toInt() and 0xFF) shl (8 * (skip + index)))
    }
    return value
}
