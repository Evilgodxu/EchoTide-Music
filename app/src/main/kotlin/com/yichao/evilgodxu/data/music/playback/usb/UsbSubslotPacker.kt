package com.yichao.evilgodxu.data.music.playback.usb

import com.yichao.evilgodxu.data.music.playback.pcm.PcmSampleEncoding
import com.yichao.evilgodxu.data.music.playback.pcm.PcmConversion
import java.nio.ByteBuffer
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** 左对齐 32 位整型满幅对应的归一化刻度 */
private const val ALIGNED_FULL_SCALE = 2147483648f

/** 左对齐样本的总位宽 */
private const val ALIGNED_BITS = 32

/** 定点乘法右移前的舍入项：半个单位，语义同四舍五入 */
private const val GAIN_ROUND_Q31 = 1L shl 30

/** Q31 的满幅增益（即 1 倍），超过它就得换算法避免乘积溢出 */
private const val GAIN_UNITY_Q31 = 1L shl 31

/** 左对齐 32 位满幅刻度，与增益同量纲 */
private const val ALIGNED_FULL_SCALE_Q31 = 2147483648.0

/** 抖动序列的默认种子；状态跨块延续，不会在块边界重复同一段噪声 */
private const val DITHER_SEED = 0x9E3779B9.toInt()

/**
 * 增益上限 +12dB。
 * 增益由标签峰值封顶，理论不会越界；这里只兜住坏标签，避免一路算到削波。
 */
internal const val MAX_PCM_GAIN = 4f

/**
 * 解码输出位深，仅在源位深未知时兜底。
 * 浮点按 24 位计：取 32 会挡掉大量 24 位解码器。
 */
internal fun sourceBitDepthOf(pcmEncoding: Int): Int = when (pcmEncoding) {
    PcmSampleEncoding.PCM_8BIT -> 8
    PcmSampleEncoding.PCM_16BIT -> 16
    PcmSampleEncoding.PCM_24BIT -> 24
    PcmSampleEncoding.PCM_32BIT -> 32
    PcmSampleEncoding.PCM_FLOAT -> 24
    // 重采样交出的双精度没有量化台阶，按 32 位口径参与打包判定
    PcmSampleEncoding.PCM_DOUBLE -> 32
    else -> 0
}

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
 *
 * [bitResolution] 是设备声明的有效位深，可与子槽位宽不等（24 位放 4 字节槽）。
 * 量化按有效位深舍入、不足位补零：设备按声明截断时，按字节舍入会把缩放余数留成向下的偏置。
 *
 * [dither] 只在「量化位深 ≤ 源位深」即没有子槽余量、且软件确实在缩放时施加。
 * 此时量化误差落在可闻底噪里，三角分布抖动把与信号相关的失真换成白噪；
 * 有子槽余量时误差远低于源 LSB，抖动只会抬高底噪，故不施加。满幅直送与静音同样不抖。
 * [alwaysDither] 供重采样后的信号使用：它没有原始量化台阶，落到设备位深时始终存在量化误差，
 * 满幅也要抖动。
 */
internal fun packToSubslot(
    source: ByteBuffer,
    output: ByteBuffer,
    pcmEncoding: Int,
    subslotBytes: Int,
    frameBytes: Int,
    gainFrom: Float = 1f,
    gainTo: Float = gainFrom,
    bitResolution: Int = subslotBytes * 8,
    dither: TpdfDither? = null,
    alwaysDither: Boolean = false,
): Int {
    require(subslotBytes in 1..4) { "子槽宽度只能是 1..4 字节，收到 $subslotBytes" }
    require(frameBytes > 0) { "整帧字节数必须为正，收到 $frameBytes" }
    require(bitResolution in 1..ALIGNED_BITS) { "有效位深只能是 1..$ALIGNED_BITS，收到 $bitResolution" }
    val bytesPerSample = PcmConversion.frameSize(pcmEncoding, 1)
    require(frameBytes % bytesPerSample == 0) {
        "整帧字节数 $frameBytes 不是单样本字节数 $bytesPerSample 的整数倍"
    }
    val shift = ALIGNED_BITS - bitResolution
    val ditherFor = if (shift > 0 && bitResolution <= sourceBitDepthOf(pcmEncoding)) dither else null
    return if (pcmEncoding == PcmSampleEncoding.PCM_FLOAT) {
        packFloat(source, output, subslotBytes, bytesPerSample, frameBytes, shift, gainFrom, gainTo, ditherFor, alwaysDither)
    } else {
        packInteger(source, output, pcmEncoding, subslotBytes, bytesPerSample, frameBytes, shift, gainFrom, gainTo, ditherFor, alwaysDither)
    }
}

/** 浮点源：读归一化样本，乘增益后按满幅折算 */
private fun packFloat(
    source: ByteBuffer,
    output: ByteBuffer,
    subslotBytes: Int,
    bytesPerSample: Int,
    frameBytes: Int,
    shift: Int,
    gainFrom: Float,
    gainTo: Float,
    dither: TpdfDither?,
    alwaysDither: Boolean,
): Int {
    if (gainFrom != gainTo) {
        val frames = source.remaining() / frameBytes
        // 首帧在起点、末帧在目标，故分母是帧数减一；只有一帧时无从插值，直接落在目标
        val lastFrame = (frames - 1).coerceAtLeast(0)
        val delta = gainTo - gainFrom
        var frame = 0
        var bytesInFrame = 0
        var gain = gainFrom
        var ditherFor = dither
        while (source.remaining() >= bytesPerSample) {
            if (bytesInFrame == 0) {
                gain = if (frame >= lastFrame) gainTo else gainFrom + delta * frame / lastFrame
                ditherFor = if (alwaysDither) dither else dither?.takeIf { isScaling(gain) }
            }
            val sample = PcmConversion.readLittleEndianFloat(source)
            writeSample(output, toAligned32(sample * gain), subslotBytes, shift, ditherFor)
            bytesInFrame += bytesPerSample
            if (bytesInFrame >= frameBytes) {
                bytesInFrame = 0
                frame++
            }
        }
        return consumeLeftover(source)
    }
    // 满幅不动样本，省掉一次无意义的往返
    val unity = gainFrom == 1f
    val ditherFor = if (alwaysDither) dither else dither?.takeIf { isScaling(gainFrom) }
    while (source.remaining() >= bytesPerSample) {
        val sample = PcmConversion.readLittleEndianFloat(source)
        writeSample(output, toAligned32(if (unity) sample else sample * gainFrom), subslotBytes, shift, ditherFor)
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
    shift: Int,
    gainFrom: Float,
    gainTo: Float,
    dither: TpdfDither?,
    alwaysDither: Boolean,
): Int {
    if (gainFrom != gainTo) {
        val frames = source.remaining() / frameBytes
        val lastFrame = (frames - 1).coerceAtLeast(0)
        val delta = gainTo - gainFrom
        var frame = 0
        var bytesInFrame = 0
        var gain = gainToQ31(gainFrom)
        var ditherFor = dither
        while (source.remaining() >= bytesPerSample) {
            if (bytesInFrame == 0) {
                val frameGain = if (frame >= lastFrame) gainTo else gainFrom + delta * frame / lastFrame
                gain = gainToQ31(frameGain)
                ditherFor = if (alwaysDither) dither else dither?.takeIf { isScaling(frameGain) }
            }
            val sample = PcmConversion.readAs32BitIntPcm(source, pcmEncoding)
            writeSample(output, scaleQ31(sample, gain), subslotBytes, shift, ditherFor)
            bytesInFrame += bytesPerSample
            if (bytesInFrame >= frameBytes) {
                bytesInFrame = 0
                frame++
            }
        }
        return consumeLeftover(source)
    }
    // 满幅不动样本：整型同宽时逐位无损
    val unity = gainFrom == 1f
    val gain = gainToQ31(gainFrom)
    val ditherFor = if (alwaysDither) dither else dither?.takeIf { isScaling(gainFrom) }
    while (source.remaining() >= bytesPerSample) {
        val sample = PcmConversion.readAs32BitIntPcm(source, pcmEncoding)
        writeSample(output, if (unity) sample else scaleQ31(sample, gain), subslotBytes, shift, ditherFor)
    }
    return consumeLeftover(source)
}

/**
 * 是否在缩放：满幅无需量化误差补偿，零增益必须保持数字静音。
 * 抬增益同样会落量化台阶，故只要不是恰好 1 都算。
 */
private fun isScaling(gain: Float): Boolean = gain > 0f && gain != 1f

/** 线性增益转 Q31，越界按 0..[MAX_PCM_GAIN] 收口 */
private fun gainToQ31(gain: Float): Long =
    (gain.coerceIn(0f, MAX_PCM_GAIN).toDouble() * ALIGNED_FULL_SCALE).roundToLong()

/** 32 位样本乘 Q31 增益，末尾一次四舍五入；抬增益越界按满幅饱和，不回绕 */
private fun scaleQ31(value: Int, gainQ31: Long): Int {
    // 抬增益时 value × gainQ31 会越过 Long 的 63 位，改走双精度：尾数够表示 32 位样本与增益之积，
    // 末尾仍只舍一次；过载由 coerceIn 饱和
    if (gainQ31 > GAIN_UNITY_Q31) {
        return (value.toDouble() * (gainQ31 / ALIGNED_FULL_SCALE_Q31))
            .roundToLong()
            .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())
            .toInt()
    }
    return ((value.toLong() * gainQ31 + GAIN_ROUND_Q31) shr 31)
        .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())
        .toInt()
}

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

/** 按有效位深量化后写入子槽，不满一字节的低位补零 */
private fun writeSample(output: ByteBuffer, value: Int, subslotBytes: Int, shift: Int, dither: TpdfDither?) {
    writeSubslot(output, if (shift == 0) value else quantize(value, shift, dither), subslotBytes)
}

/**
 * 把左对齐样本舍到 2^[shift] 的整数倍。
 *
 * 半 LSB 偏移做四舍五入；[dither] 再叠加峰峰值 2 LSB 的三角分布噪声，
 * 使量化误差与信号无关。结果按可表示范围钳住，满幅加舍入项不会越过 Int。
 */
private fun quantize(value: Int, shift: Int, dither: TpdfDither?): Int {
    val noise = dither?.next(1L shl shift) ?: 0L
    val units = ((value.toLong() + (1L shl (shift - 1)) + noise) shr shift)
        .coerceIn((Int.MIN_VALUE shr shift).toLong(), (Int.MAX_VALUE shr shift).toLong())
    return units.toInt() shl shift
}

/**
 * 写一个样本的高 subslotBytes 字节，小端。
 * 丢低位前按目标 LSB 四舍五入，不做抖动——抖动由 [quantize] 按有效位深施加。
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

/**
 * 三角分布抖动源，峰峰值 2 个 LSB。
 *
 * 每次取值消耗两个 16 位均匀样本，差值落在 (-LSB, LSB) 内、概率密度为三角，
 * 正是量化所需的 PDF。xorshift32 自行实现，避免引入随机库；状态随实例跨块延续，
 * 相邻块不会重复同一段噪声。
 */
internal class TpdfDither(seed: Int = DITHER_SEED) {

    private var state: Int = if (seed == 0) DITHER_SEED else seed

    /** 取一个 LSB 为 [lsb] 的抖动偏移 */
    fun next(lsb: Long): Long = (((nextUnit().toLong() - nextUnit()) * lsb) shr 16)

    // 取 16 位均匀样本，[0, 65535]
    private fun nextUnit(): Int {
        var x = state
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        state = x
        return x and 0xFFFF
    }
}
