package com.yichao.evilgodxu.data.music.playback.usb

import androidx.media3.common.C
import com.yichao.evilgodxu.data.music.playback.PcmConversion
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/** 左对齐 32 位整型满幅对应的归一化刻度 */
private const val ALIGNED_FULL_SCALE = 2147483648f

/** 满幅的倒数：整型样本按它归一化，2 的幂缩放不带舍入 */
private const val NORMALIZE_SCALE = 1f / ALIGNED_FULL_SCALE

/**
 * 打包成设备子槽：样本左对齐 32 位。
 *
 * 链路内部一律按归一化浮点处理（满幅 1.0），音量也在这里以浮点施加；
 * 写出仍是整型子槽，宽度由设备档位决定，优先 24 位。
 * 返回末尾不足一个样本的字节数。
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
    val bytesPerSourceSample = PcmConversion.frameSize(pcmEncoding, 1)
    require(frameBytes % bytesPerSourceSample == 0) {
        "整帧字节数 $frameBytes 不是单样本字节数 $bytesPerSourceSample 的整数倍"
    }
    if (gainFrom != gainTo) return packRamped(source, output, pcmEncoding, subslotBytes, frameBytes, gainFrom, gainTo)
    // 满幅不动样本，省掉一次无意义的往返
    val unity = gainFrom >= 1f
    while (source.remaining() >= bytesPerSourceSample) {
        val sample = readNormalized(source, pcmEncoding)
        writeSubslot(output, toAligned32(if (unity) sample else sample * gainFrom), subslotBytes)
    }
    val leftover = source.remaining()
    if (leftover > 0) {
        // 余数消费掉，否则同一缓冲会反复读出同样的余数
        source.position(source.limit())
    }
    return leftover
}

/** 块内按帧插值的写出路径；末帧精确落在 [gainTo] */
private fun packRamped(
    source: ByteBuffer,
    output: ByteBuffer,
    pcmEncoding: Int,
    subslotBytes: Int,
    frameBytes: Int,
    gainFrom: Float,
    gainTo: Float,
): Int {
    val bytesPerSample = PcmConversion.frameSize(pcmEncoding, 1)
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
        val sample = readNormalized(source, pcmEncoding)
        writeSubslot(output, toAligned32(sample * gain), subslotBytes)
        bytesInFrame += bytesPerSample
        if (bytesInFrame >= frameBytes) {
            bytesInFrame = 0
            frame++
        }
    }
    val leftover = source.remaining()
    if (leftover > 0) source.position(source.limit())
    return leftover
}

/** 读一个样本为归一化浮点，满幅 1.0 */
private fun readNormalized(source: ByteBuffer, pcmEncoding: Int): Float =
    if (pcmEncoding == C.ENCODING_PCM_FLOAT) {
        // 浮点按编码定序显式读，不经缓冲声明的字节序
        PcmConversion.readLittleEndianFloat(source)
    } else {
        PcmConversion.readAs32BitIntPcm(source, pcmEncoding) * NORMALIZE_SCALE
    }

/**
 * 归一化浮点转左对齐 32 位，越界按定标钳住。
 *
 * 全程单精度：这一步每样本都要走，双精度的除法与取整是整条打包链上最贵的两条指令；而乘 2 的幂在
 * 单精度里精确无舍入，故同宽直通与满幅增益仍然逐位一致。越界与 NaN 由 [roundToInt] 按饱和处理。
 */
private fun toAligned32(sample: Float): Int = (sample * ALIGNED_FULL_SCALE).roundToInt()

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
