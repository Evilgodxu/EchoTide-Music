package com.yichao.evilgodxu.data.music.analysis

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 原生核与纯 Kotlin 参考实现的等价性 */
@RunWith(AndroidJUnit4::class)
class NativeSpectrumTest {

    @Test
    fun `原生分带功率与参考实现一致`() {
        val window = Fft.hannWindow(FFT_SIZE)
        val worker = SpectrogramDecoder.AnalysisWorker()
        try {
            listOf("滑音", "脉冲", "噪声").forEachIndexed { index, name ->
                val samples = samplesOf(index)
                val native = worker.analyse(samples)
                val reference = referenceRows(window, samples)
                val peak = reference.max().coerceAtLeast(1e-20f)
                val worst = native.indices.maxOf { abs(native[it] - reference[it]) / peak }
                // 浮点求和次序不同，允许每点相对满量程千分之一
                assertTrue("$name 最大相对偏差 $worst", worst < 1e-3f)
            }
        } finally {
            worker.close()
        }
    }

    @Test
    fun `原生降混与 Kotlin 切片逐窗一致`() {
        val encodings = intArrayOf(
            PcmFormat.ENCODING_8BIT,
            PcmFormat.ENCODING_16BIT,
            PcmFormat.ENCODING_FLOAT,
            PcmFormat.ENCODING_24BIT_PACKED,
            PcmFormat.ENCODING_32BIT,
        )
        val channelCounts = intArrayOf(1, 2, 3, 6)
        val frames = 3600
        val prefix = 13
        for (encoding in encodings) {
            for (channels in channelCounts) {
                val payload = randomPcm(encoding, frames, channels)
                val buffer = ByteBuffer.allocateDirect(prefix + payload.size)
                    .order(ByteOrder.LITTLE_ENDIAN)
                repeat(prefix) { buffer.put(0) }
                buffer.put(payload)
                val expected = slice(buffer, prefix, payload.size, channels, encoding, native = false)
                val actual = slice(buffer, prefix, payload.size, channels, encoding, native = true)
                val label = "encoding=$encoding channels=$channels"
                assertEquals("$label 窗数", expected.size, actual.size)
                assertTrue("$label 未产出整窗", expected.isNotEmpty())
                expected.indices.forEach { index ->
                    assertTrue(
                        "$label 第 $index 窗不一致",
                        expected[index].contentEquals(actual[index]),
                    )
                }
            }
        }
    }

    @Test
    fun `峰值非正时归一化不改写输出`() {
        val columns = 4
        val total = columns * 512
        val power = FloatArray(total + 3) { 1e-3f }
        val out = ByteArray(total + 5) { 7 }
        NativeSpectrum.normalise(power, 3, columns, 0f, out, 5)
        assertTrue(out.all { it == 7.toByte() })
    }

    @Test
    fun `原生归一化与 DecibelTable 逐点一致`() {
        val columns = 16
        val rows = 512
        val total = columns * rows
        val random = Random(0x51EEDL)
        val power = FloatArray(total) { index ->
            when (index % 17) {
                0 -> 0f
                1 -> 1e-12f
                2 -> 1e-9f
                3 -> 1f
                4 -> 1e-5f
                else -> {
                    // 覆盖跨多个数量级的功率比，并保证有精确的峰值点
                    val exponent = -8f + random.nextFloat() * 13f
                    if (index == total / 2) 1e4f else 10f.powFast(exponent)
                }
            }
        }
        val peak = power.max()
        val powerPrefix = 3
        val outPrefix = 4
        val paddedPower = FloatArray(powerPrefix + total) { 123f }
        power.copyInto(paddedPower, powerPrefix)
        val paddedOut = ByteArray(outPrefix + total + 5) { 0x5A }
        NativeSpectrum.normalise(paddedPower, powerPrefix, columns, peak, paddedOut, outPrefix)
        repeat(outPrefix) { assertEquals("前缀字节被改", 0x5A.toByte(), paddedOut[it]) }
        for (tail in outPrefix + total until paddedOut.size) {
            assertEquals("尾部字节被改", 0x5A.toByte(), paddedOut[tail])
        }
        for (index in 0 until total) {
            val expected = DecibelTable.level(power[index] / peak).toByte()
            assertEquals("index=$index", expected, paddedOut[outPrefix + index])
        }
    }

    private fun Float.powFast(exponent: Float): Float = Math.pow(10.0, exponent.toDouble()).toFloat()

    private fun randomPcm(encoding: Int, frames: Int, channels: Int): ByteArray {
        val bytesPerSample = PcmFormat.bytesPerSample(encoding)
        val samples = frames * channels
        val out = ByteArray(samples * bytesPerSample)
        val random = Random((0x5EED + encoding * 31 + channels).toLong())
        var cursor = 0
        for (index in 0 until samples) {
            when (encoding) {
                PcmFormat.ENCODING_8BIT -> out[cursor++] = random.nextInt(256).toByte()
                PcmFormat.ENCODING_16BIT -> {
                    val value = random.nextInt(65536) - 32768
                    out[cursor++] = (value and 0xFF).toByte()
                    out[cursor++] = ((value shr 8) and 0xFF).toByte()
                }
                PcmFormat.ENCODING_24BIT_PACKED -> {
                    val value = random.nextInt(0x1000000) - 0x800000
                    out[cursor++] = (value and 0xFF).toByte()
                    out[cursor++] = ((value shr 8) and 0xFF).toByte()
                    out[cursor++] = ((value shr 16) and 0xFF).toByte()
                }
                PcmFormat.ENCODING_32BIT -> {
                    val value = random.nextInt()
                    out[cursor++] = (value and 0xFF).toByte()
                    out[cursor++] = ((value shr 8) and 0xFF).toByte()
                    out[cursor++] = ((value shr 16) and 0xFF).toByte()
                    out[cursor++] = ((value shr 24) and 0xFF).toByte()
                }
                PcmFormat.ENCODING_FLOAT -> {
                    val value = when (index % 97) {
                        0 -> -1.5f
                        1 -> 1.0f
                        2 -> -1.0f
                        3 -> 0f
                        else -> (random.nextFloat() * 2f - 1f) * 0.99f
                    }
                    val bits = value.toRawBits()
                    out[cursor++] = (bits and 0xFF).toByte()
                    out[cursor++] = ((bits shr 8) and 0xFF).toByte()
                    out[cursor++] = ((bits shr 16) and 0xFF).toByte()
                    out[cursor++] = ((bits shr 24) and 0xFF).toByte()
                }
            }
        }
        return out
    }

    private fun slice(
        buffer: ByteBuffer,
        offset: Int,
        size: Int,
        channels: Int,
        encoding: Int,
        native: Boolean,
    ): List<FloatArray> = runBlocking {
        val free = Channel<FloatArray>(8)
        repeat(8) { free.trySend(FloatArray(FFT_SIZE)) }
        val windows = Channel<SpectrogramDecoder.IndexedWindow>(16)
        val slicer = SpectrogramDecoder.WindowSlicer(free, nativeDownmix = native)
        slicer.feedBuffer(buffer, offset, size, channels, encoding, windows)
        slicer.flush(windows)
        buildList {
            while (true) {
                val result = windows.tryReceive()
                if (!result.isSuccess) break
                add(result.getOrThrow().samples.copyOf())
            }
        }
    }

    private fun samplesOf(kind: Int): FloatArray = FloatArray(FFT_SIZE) { i ->
        val t = i.toFloat() / SAMPLE_RATE
        when (kind) {
            0 -> 0.4f * sin(2.0 * PI * (200 + 120 * sin(2.0 * PI * 3 * t)) * t).toFloat()
            1 -> if (i < 8) 0.9f - i * 0.1f else 0f
            else -> 0.2f * (((i * 2654435761L) ushr 24 and 0xFF) / 255f - 0.5f) * 2f
        }
    }

    /** 与改造前同一套算式：加窗、基 2 复数 FFT、行内平均功率 */
    private fun referenceRows(window: FloatArray, samples: FloatArray): FloatArray {
        val re = FloatArray(FFT_SIZE) { samples[it] * window[it] }
        val im = FloatArray(FFT_SIZE)
        Fft.transform(re, im)
        val rows = FloatArray(OUT_ROWS)
        var bin = 0
        for (row in 0 until OUT_ROWS) {
            val end = ((row + 1) * HALF_SPECTRUM + OUT_ROWS - 1) / OUT_ROWS
            var acc = 0f
            var count = 0
            while (bin < end && bin < HALF_SPECTRUM) {
                acc += re[bin] * re[bin] + im[bin] * im[bin]
                bin++
                count++
            }
            rows[row] = if (count > 0) acc / count else 0f
        }
        return rows
    }

    private companion object {
        const val FFT_SIZE = 2048
        const val HALF_SPECTRUM = FFT_SIZE / 2 + 1
        const val OUT_ROWS = 512
        const val SAMPLE_RATE = 44_100
    }
}
