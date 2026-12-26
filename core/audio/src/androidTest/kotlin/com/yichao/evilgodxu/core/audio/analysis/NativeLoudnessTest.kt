package com.yichao.evilgodxu.core.audio.analysis

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 原生响度计量与 Kotlin 参考实现逐项对照，覆盖编码、声道、采样率与门限边界 */
@RunWith(AndroidJUnit4::class)
class NativeLoudnessTest {

    private data class Case(
        val sampleRate: Int,
        val channels: Int,
        val encoding: Int,
        val channelMask: Int = 0,
        val amplitude: Float = 1f,
        val weights: DoubleArray? = null,
        val framesOverride: Int? = null,
    )

    @Test
    fun `原生响度与真峰值与参考实现一致`() {
        val cases = listOf(
            Case(48_000, 2, PcmFormat.ENCODING_16BIT),
            Case(48_000, 1, PcmFormat.ENCODING_8BIT),
            Case(48_000, 2, PcmFormat.ENCODING_FLOAT),
            Case(48_000, 2, PcmFormat.ENCODING_24BIT_PACKED),
            Case(48_000, 2, PcmFormat.ENCODING_32BIT),
            Case(44_100, 2, PcmFormat.ENCODING_16BIT),
            Case(32_000, 2, PcmFormat.ENCODING_16BIT),
            Case(48_000, 3, PcmFormat.ENCODING_16BIT),
            Case(48_000, 6, PcmFormat.ENCODING_FLOAT, channelMask = 0x3F),
            Case(48_000, 2, PcmFormat.ENCODING_16BIT, weights = doubleArrayOf(0.5)),
            // 超出满幅的浮点样本验证真峰值不被截到 1.0
            Case(48_000, 2, PcmFormat.ENCODING_FLOAT, amplitude = 2.5f),
        )
        for (case in cases) {
            compareCase(case)
        }
    }

    @Test
    fun `不足一个计量块或静音时两边都无结果`() {
        val weights = doubleArrayOf(1.0, 1.0)
        val shortFrames = 14_400 // 48k 下 300ms，不足 400ms 块
        val shortSignal = FloatArray(shortFrames * 2) { index ->
            val frame = index / 2
            val channel = index % 2
            (0.4 * sin(2 * PI * 997.0 * frame / 48_000 + channel * 0.4)).toFloat()
        }
        val shortBytes = encode(shortSignal, PcmFormat.ENCODING_FLOAT)
        assertEquals(
            "短音频结果不一致",
            referenceResult(shortBytes, 48_000, 2, PcmFormat.ENCODING_FLOAT, weights) == null,
            !nativeResult(shortBytes, 48_000, 2, PcmFormat.ENCODING_FLOAT, weights).available,
        )

        val silenceBytes = ByteArray(48_000 * 2 * 2 * 2) // 2 秒 16bit 立体声全零
        val nativeSilence = nativeResult(silenceBytes, 48_000, 2, PcmFormat.ENCODING_16BIT, weights)
        assertFalse("静音时原生不应给出门限块", nativeSilence.available)
        assertNull(
            "静音时参考实现应为空",
            referenceResult(silenceBytes, 48_000, 2, PcmFormat.ENCODING_16BIT, weights),
        )
    }

    @Test
    fun `非直接缓冲拒绝送入且非法参数建不出句柄`() {
        val weights = doubleArrayOf(1.0, 1.0)
        assertEquals(0L, NativeLoudness.create(0, 2, weights))
        assertEquals(0L, NativeLoudness.create(48_000, 0, weights))
        val handle = NativeLoudness.create(48_000, 2, weights)
        try {
            assertTrue(handle != 0L)
            val heap = ByteBuffer.allocate(2 * 2 * 1024).order(ByteOrder.LITTLE_ENDIAN)
            assertFalse(
                "堆缓冲应返回 false 以便调用方退回 Kotlin 计量",
                NativeLoudness.acceptPcm(handle, heap, 0, 1024, PcmFormat.ENCODING_16BIT),
            )
            assertFalse(
                "空帧不应被接受",
                NativeLoudness.acceptPcm(
                    handle,
                    ByteBuffer.allocateDirect(16),
                    0,
                    0,
                    PcmFormat.ENCODING_16BIT,
                ),
            )
            val out = DoubleArray(3)
            assertFalse("未喂数据时没有结果", NativeLoudness.result(handle, out))
        } finally {
            NativeLoudness.destroy(handle)
        }
    }

    private data class NativeValues(
        val available: Boolean,
        val loudness: Double = 0.0,
        val gain: Double = 0.0,
        val peak: Double = 0.0,
    )

    private fun compareCase(case: Case) {
        val frames = case.framesOverride ?: (case.sampleRate * 1250 / 1000)
        val samples = FloatArray(frames * case.channels)
        for (frame in 0 until frames) {
            val t = frame.toDouble() / case.sampleRate
            for (channel in 0 until case.channels) {
                val phase = channel * 0.37
                val value = 0.28 * sin(2 * PI * 997 * t + phase) +
                    0.12 * sin(2 * PI * 83 * t + channel) +
                    0.04 * sin(2 * PI * 12_000 * t)
                samples[frame * case.channels + channel] = (value * case.amplitude).toFloat()
            }
        }
        val bytes = encode(samples, case.encoding)
        val weights = case.weights ?: LoudnessChannels.weights(case.channels, case.channelMask)
        val native = nativeResult(bytes, case.sampleRate, case.channels, case.encoding, weights)
        val reference = referenceResult(bytes, case.sampleRate, case.channels, case.encoding, weights)
        assertNotNull("参考实现应产出结果：$case", reference)
        assertTrue("原生实现应产出结果：$case", native.available)
        assertEquals("响度不一致：$case", reference!!.loudnessLufs, native.loudness, 1e-6)
        assertEquals("增益不一致：$case", reference.gainDb, native.gain, 1e-6)
        assertEquals("真峰值不一致：$case", reference.peak, native.peak, 1e-6)
    }

    private fun nativeResult(
        bytes: ByteArray,
        sampleRate: Int,
        channels: Int,
        encoding: Int,
        weights: DoubleArray,
    ): NativeValues {
        val frameBytes = channels * PcmFormat.bytesPerSample(encoding)
        val totalFrames = bytes.size / frameBytes
        val handle = NativeLoudness.create(sampleRate, channels, weights)
        try {
            assertTrue("句柄创建失败", handle != 0L)
            val chunks = intArrayOf(1, 137, 4096, 257, 8192, 13)
            var frame = 0
            var chunkIndex = 0
            while (frame < totalFrames) {
                val take = minOf(chunks[chunkIndex % chunks.size], totalFrames - frame)
                val byteCount = take * frameBytes
                val prefix = 7
                val buffer = ByteBuffer.allocateDirect(prefix + byteCount)
                    .order(ByteOrder.LITTLE_ENDIAN)
                repeat(prefix) { buffer.put(0) }
                buffer.put(bytes, frame * frameBytes, byteCount)
                assertTrue(
                    "直接缓冲送入失败 frame=$frame take=$take",
                    NativeLoudness.acceptPcm(handle, buffer, prefix, take, encoding),
                )
                frame += take
                chunkIndex++
            }
            val out = DoubleArray(3)
            val available = NativeLoudness.result(handle, out)
            return if (available) {
                NativeValues(true, out[0], out[1], out[2])
            } else {
                NativeValues(false)
            }
        } finally {
            NativeLoudness.destroy(handle)
        }
    }

    private fun referenceResult(
        bytes: ByteArray,
        sampleRate: Int,
        channels: Int,
        encoding: Int,
        weights: DoubleArray,
    ): ReplayGainMeasurement? {
        val frameBytes = channels * PcmFormat.bytesPerSample(encoding)
        val bytesPerSample = PcmFormat.bytesPerSample(encoding)
        val totalFrames = bytes.size / frameBytes
        val meter = LoudnessMeter(sampleRate, channels, weights)
        val view = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val chunks = intArrayOf(1, 137, 4096, 257, 8192, 13)
        var frame = 0
        var chunkIndex = 0
        while (frame < totalFrames) {
            val take = minOf(chunks[chunkIndex % chunks.size], totalFrames - frame)
            val samples = FloatArray(take * channels)
            var cursor = frame * frameBytes
            var index = 0
            for (i in 0 until take) {
                for (channel in 0 until channels) {
                    samples[index++] = PcmFormat.read(view, cursor, encoding)
                    cursor += bytesPerSample
                }
            }
            meter.accept(samples, take)
            frame += take
            chunkIndex++
        }
        return meter.result()
    }

    private fun encode(samples: FloatArray, encoding: Int): ByteArray {
        val bytesPerSample = PcmFormat.bytesPerSample(encoding)
        val out = ByteArray(samples.size * bytesPerSample)
        var cursor = 0
        for (sample in samples) {
            val clamped = sample.coerceIn(-1f, 1f)
            when (encoding) {
                PcmFormat.ENCODING_16BIT -> {
                    val value = (clamped * 32767f).toInt().coerceIn(-32768, 32767)
                    out[cursor++] = (value and 0xFF).toByte()
                    out[cursor++] = ((value shr 8) and 0xFF).toByte()
                }
                PcmFormat.ENCODING_8BIT -> {
                    val value = ((clamped * 127f).toInt() + 128).coerceIn(0, 255)
                    out[cursor++] = value.toByte()
                }
                PcmFormat.ENCODING_24BIT_PACKED -> {
                    val value = (clamped * 8388607f).toInt().coerceIn(-8388608, 8388607)
                    out[cursor++] = (value and 0xFF).toByte()
                    out[cursor++] = ((value shr 8) and 0xFF).toByte()
                    out[cursor++] = ((value shr 16) and 0xFF).toByte()
                }
                PcmFormat.ENCODING_32BIT -> {
                    val value = (clamped.toDouble() * 2147483647.0).toInt()
                    out[cursor++] = (value and 0xFF).toByte()
                    out[cursor++] = ((value shr 8) and 0xFF).toByte()
                    out[cursor++] = ((value shr 16) and 0xFF).toByte()
                    out[cursor++] = ((value shr 24) and 0xFF).toByte()
                }
                PcmFormat.ENCODING_FLOAT -> {
                    val bits = sample.toRawBits()
                    out[cursor++] = (bits and 0xFF).toByte()
                    out[cursor++] = ((bits shr 8) and 0xFF).toByte()
                    out[cursor++] = ((bits shr 16) and 0xFF).toByte()
                    out[cursor++] = ((bits shr 24) and 0xFF).toByte()
                }
            }
        }
        return out
    }
}