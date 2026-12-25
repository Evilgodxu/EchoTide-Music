package com.yichao.evilgodxu.data.music.playback.resample

import com.yichao.evilgodxu.data.music.playback.pcm.PcmSampleEncoding
import com.yichao.evilgodxu.data.music.playback.pcm.PcmConversion
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** 重采样核的最小接口，便于写出端在纯 JVM 单测里替换原生依赖 */
internal interface PcmSampleResampler : Closeable {
    fun process(input: ByteBuffer): ByteBuffer
    fun drain(): ByteBuffer
    fun reset()
}

/**
 * 交错 PCM 的有理比重采样，输出小端双精度浮点。
 *
 * 独占写出侧在设备接不下源采样率时用它把信号搬到设备声明的档位，链路仍是直送。
 *
 * 算法是窗函数加权的多相 sinc，也就是理想带限插值的直接近似：卷积核与历史管理在 native，
 * 系数由 [ResamplerFilter] 在 Kotlin 侧按 Kaiser 窗设计后整表传入。全程双精度，
 * 系数逐相位归一化到直流增益 1，相位用整数累加推演，长曲不漂移。
 * 阻带按 145 dB 设计、通带保留到 20 kHz，误差远低于 24 位 LSB 的一半。
 */
internal class PcmResampler(
    inputRate: Int,
    outputRate: Int,
    private val channels: Int,
    private val inputEncoding: Int,
) : PcmSampleResampler {

    /** 输出一帧对应的源帧前进量，与 [phases] 构成最简整数比 */
    private val sourceStep: Int
    private val phases: Int
    private val taps: Int

    private val handle: Long

    private var output = allocateOutput(0)
    private val empty = allocateOutput(0)
    private var closed = false

    init {
        require(inputRate > 0 && outputRate > 0) { "采样率必须为正：$inputRate -> $outputRate" }
        require(inputRate != outputRate) { "采样率相同不该重采样：$inputRate" }
        require(channels > 0) { "声道数必须为正：$channels" }
        require(inputEncoding in SUPPORTED_ENCODINGS) { "不支持的输入编码：$inputEncoding" }
        val divisor = gcd(inputRate, outputRate)
        sourceStep = inputRate / divisor
        phases = outputRate / divisor
        taps = ResamplerFilter.tapCount(inputRate, outputRate)
        handle = NativeResampler.create(
            coefficients = ResamplerFilter.coefficients(phases, taps, ResamplerFilter.cutoff(inputRate, outputRate)),
            phases = phases,
            taps = taps,
            sourceStep = sourceStep,
            channels = channels,
        )
        check(handle != 0L) { "重采样核建立失败：$inputRate -> $outputRate，$channels 声道" }
    }

    /**
     * 重采样一块输入，返回可直接打包送出的小端双精度缓冲。
     * 输入须整帧，末尾不足一帧的字节忽略并消费掉。
     */
    override fun process(input: ByteBuffer): ByteBuffer {
        val frames = input.remaining() / (PcmConversion.byteDepth(inputEncoding) * channels)
        val offset = input.position()
        input.position(input.limit())
        if (frames <= 0) return emptyOutput()
        // 每块输出至多 ceil(输入帧 × 输出/输入) 帧，多留八帧防边界取整
        val maxFrames = (frames.toLong() * phases / sourceStep).toInt() + EXTRA_FRAMES
        ensureOutput(maxFrames)
        val written = NativeResampler.process(handle, input, offset, frames, inputEncoding, output, maxFrames)
        check(written >= 0) { "重采样失败：$written" }
        return slicedExport(written)
    }

    /**
     * 曲末吐尽滤波器尾部：补零后再推一遍。
     * 只在曲末生效一次，之后返回空。
     */
    override fun drain(): ByteBuffer {
        val maxFrames = (taps.toLong() * phases / sourceStep).toInt() + EXTRA_FRAMES
        ensureOutput(maxFrames)
        val written = NativeResampler.drain(handle, output, maxFrames)
        check(written >= 0) { "重采样收尾失败：$written" }
        return slicedExport(written)
    }

    /** 冲刷：丢掉历史与相位，回到刚建立时的状态 */
    override fun reset() {
        if (!closed) NativeResampler.reset(handle)
    }

    override fun close() {
        if (closed) return
        closed = true
        NativeResampler.destroy(handle)
    }

    private fun slicedExport(frames: Int): ByteBuffer {
        output.position(0)
        output.limit(frames * channels * DOUBLE_BYTES)
        return output
    }

    private fun emptyOutput(): ByteBuffer {
        empty.clear()
        return empty
    }

    private fun ensureOutput(frames: Int) {
        if (output.capacity() >= frames * channels * DOUBLE_BYTES) return
        output = allocateOutput(frames)
    }

    private fun allocateOutput(frames: Int): ByteBuffer =
        ByteBuffer.allocateDirect(frames * channels * DOUBLE_BYTES).order(ByteOrder.LITTLE_ENDIAN)

    private companion object {

        const val DOUBLE_BYTES = 8

        /** 输出帧数估算的安全余量 */
        const val EXTRA_FRAMES = 8

        /** native 侧支持的输入编码：解码器实际交出的那几种 */
        val SUPPORTED_ENCODINGS = setOf(
            PcmSampleEncoding.PCM_8BIT,
            PcmSampleEncoding.PCM_16BIT,
            PcmSampleEncoding.PCM_24BIT,
            PcmSampleEncoding.PCM_32BIT,
            PcmSampleEncoding.PCM_FLOAT,
        )

        fun gcd(a: Int, b: Int): Int {
            var x = a
            var y = b
            while (y != 0) {
                val remainder = x % y
                x = y
                y = remainder
            }
            return x
        }
    }
}

/**
 * 重采样滤波器的设计：抽头数、截止频率与多相系数表。
 *
 * 窗函数加权 sinc 的经典做法——通带保住 20 kHz，过渡带铺到下限奈奎斯特，
 * 阻带按 145 dB 定 Kaiser 窗形，长度按过渡带宽度估算。
 * 系数逐相位归一化到直流增益 1，避免相位间的周期性电平起伏。
 */
internal object ResamplerFilter {

    /** 抽头数，按过渡带宽度自适应 */
    fun tapCount(inputRate: Int, outputRate: Int): Int {
        val nyquist = lowerNyquist(inputRate, outputRate)
        val transition = (nyquist - passbandEdge(inputRate, nyquist)).coerceAtLeast(nyquist * MIN_TRANSITION)
        val length = ((STOPBAND_DB - 8.0) / (2.285 * 2.0 * PI * transition)).toInt()
        return (length.coerceIn(MIN_TAPS, MAX_TAPS) + 1) / 2 * 2
    }

    /** 滤波器截止频率，取通带边与下限奈奎斯特的中点，过渡带对称铺在两侧 */
    fun cutoff(inputRate: Int, outputRate: Int): Double {
        val nyquist = lowerNyquist(inputRate, outputRate)
        return (passbandEdge(inputRate, nyquist) + nyquist) / 2.0
    }

    /** 按下限奈奎斯特归一化的截止频率 */
    fun lowerNyquist(inputRate: Int, outputRate: Int): Double =
        0.5 * min(1.0, outputRate.toDouble() / inputRate)

    /** 通带边：保住 20 kHz 的完整听感，取样率本身不够时留出 91.3% 的奈奎斯特 */
    fun passbandEdge(inputRate: Int, nyquist: Double): Double =
        min(PASSBAND_TARGET_HZ / inputRate, PASSBAND_ROLLOFF * nyquist)

    /** 生成 [phases] 行 × [taps] 列的系数表，每行和为 1 */
    fun coefficients(phases: Int, taps: Int, cutoff: Double): DoubleArray {
        val half = taps / 2
        val beta = 0.1102 * (STOPBAND_DB - 8.7)
        val windowNormal = besselI0(beta)
        // 窗随抽头序号变化，与相位无关，只算一份
        val window = DoubleArray(taps) { tap ->
            val distance = (tap - (taps - 1) / 2.0) / half
            if (abs(distance) >= 1.0) {
                0.0
            } else {
                besselI0(beta * sqrt(1.0 - distance * distance)) / windowNormal
            }
        }
        val table = DoubleArray(phases * taps)
        for (phase in 0 until phases) {
            val fraction = phase.toDouble() / phases
            var sum = 0.0
            val row = phase * taps
            for (tap in 0 until taps) {
                // 输出点在源帧 floor(t)+fraction，抽头 tap 对应相对位移
                val offset = fraction + (half - 1) - tap
                val argument = 2.0 * cutoff * offset
                val sinc = if (abs(argument) < 1e-12) 1.0 else sin(PI * argument) / (PI * argument)
                val value = 2.0 * cutoff * sinc * window[tap]
                table[row + tap] = value
                sum += value
            }
            if (sum != 0.0) {
                for (tap in 0 until taps) table[row + tap] /= sum
            }
        }
        return table
    }

    /** 零阶第一类贝塞尔函数，级数到收敛为止 */
    fun besselI0(x: Double): Double {
        var sum = 1.0
        var term = 1.0
        val quarter = x * x / 4.0
        var index = 1
        while (index < 64) {
            term *= quarter / (index * index)
            sum += term
            if (term < 1e-15) break
            index++
        }
        return sum
    }

    /** 阻带衰减目标：145 dB 时数值误差已低于 24 位 LSB 的一半 */
    private const val STOPBAND_DB = 145.0

    /** 通带占到下限奈奎斯特的比例：取样率本身撑不满 20 kHz 时的兜底 */
    private const val PASSBAND_ROLLOFF = 0.913

    /** 听感上限，过渡带从这里铺到下限奈奎斯特 */
    private const val PASSBAND_TARGET_HZ = 20_000.0

    /** 过渡带相对奈奎斯特的下限，防止极端取样比算出畸长的滤波器 */
    private const val MIN_TRANSITION = 0.01

    /** 抽头上下限：下限保住基本形状，上限守住实时性 */
    private const val MIN_TAPS = 64
    private const val MAX_TAPS = 768
}
