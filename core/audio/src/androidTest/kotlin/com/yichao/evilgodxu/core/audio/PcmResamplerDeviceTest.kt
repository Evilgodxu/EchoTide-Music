package com.yichao.evilgodxu.core.audio

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.yichao.evilgodxu.core.audio.pcm.PcmSampleEncoding
import com.yichao.evilgodxu.core.audio.resample.PcmResampler
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 重采样核的真机验收：卷积在 native，数值断言只能在设备上跑。
 * 滤波器设计本身由 ResamplerFilterTest 在 JVM 覆盖。
 */
@RunWith(AndroidJUnit4::class)
class PcmResamplerDeviceTest {

    @Test
    fun `输出帧数约等于采样率比例`() {
        val resampler = PcmResampler(96_000, 48_000, 1, PcmSampleEncoding.PCM_FLOAT)
        resampler.use {
            val produced = mutableListOf<Double>()
            produced.addAll(readSamples(it.process(pcm(FloatArray(9_600)))).toList())
            produced.addAll(readSamples(it.drain()).toList())

            assertTrue("9600 帧降到 48k 应约 4800 帧，实际 ${produced.size}", produced.size in 4_800..4_830)
        }
    }

    // 块边界不该产生跳变：同一段信号无论怎么切块，逐样本结果应逐位相同
    @Test
    fun `分块输入与整块输入结果一致`() {
        val samples = FloatArray(4_800) { sine(1_000.0, it) }
        val whole = PcmResampler(96_000, 48_000, 1, PcmSampleEncoding.PCM_FLOAT).use { resampler ->
            readSamples(resampler.process(pcm(samples))) + readSamples(resampler.drain())
        }
        val pieces = mutableListOf<Double>()
        PcmResampler(96_000, 48_000, 1, PcmSampleEncoding.PCM_FLOAT).use { chunked ->
            var offset = 0
            while (offset < samples.size) {
                val size = minOf(137, samples.size - offset)
                pieces.addAll(
                    readSamples(
                        chunked.process(pcm(samples.copyOfRange(offset, offset + size)))
                    ).toList()
                )
                offset += size
            }
            pieces.addAll(readSamples(chunked.drain()).toList())
        }

        assertEquals(whole.size, pieces.size)
        for (index in whole.indices) {
            assertEquals("第 $index 帧", whole[index], pieces[index], 0.0)
        }
    }

    @Test
    fun `冲刷后重新开始与新建一致`() {
        val samples = FloatArray(1_024) { sine(440.0, it) }
        val fresh = PcmResampler(96_000, 48_000, 1, PcmSampleEncoding.PCM_FLOAT).use { resampler ->
            readSamples(resampler.process(pcm(samples)))
        }
        val reused = PcmResampler(96_000, 48_000, 1, PcmSampleEncoding.PCM_FLOAT).use { resampler ->
            resampler.process(pcm(FloatArray(512) { 0.5f }))
            resampler.reset()
            readSamples(resampler.process(pcm(samples)))
        }

        assertEquals(fresh.size, reused.size)
        for (index in fresh.indices) assertEquals(fresh[index], reused[index], 0.0)
    }

    @Test
    fun `直流分量原样穿过`() {
        PcmResampler(44_100, 48_000, 1, PcmSampleEncoding.PCM_FLOAT).use { resampler ->
            val output = readSamples(resampler.process(pcm(FloatArray(4_800) { 0.25f }))) +
                readSamples(resampler.drain())

            // 系数按相位归一到直流增益 1，双精度下误差只剩舍入
            output.slice(1_000 until 1_100).forEach { assertEquals(0.25, it, 1e-12) }
        }
    }

    // 通带内的单音应被理想带限插值原样还原，逐样本误差即重采样核的数值精度
    @Test
    fun `通带内单音还原误差低于二十四位半 LSB`() {
        PcmResampler(96_000, 48_000, 1, PcmSampleEncoding.PCM_FLOAT).use { resampler ->
            val output = readSamples(resampler.process(pcm(FloatArray(9_600) { sine(1_000.0, it) })))

            var worst = 0.0
            for (index in 500 until output.size - 100) {
                val expected = sin(2.0 * PI * 1_000.0 * index / 48_000.0)
                worst = maxOf(worst, abs(output[index] - expected))
            }
            assertTrue("单音还原误差 $worst 应低于 24 位半 LSB（${HALF_LSB_24}）", worst < HALF_LSB_24)
        }
    }

    // 30 kHz 在 48k 的目标奈奎斯特之上，必须被阻带滤掉而不是折叠进来
    @Test
    fun `降采样把目标奈奎斯特以上的分量压到阻带`() {
        PcmResampler(96_000, 48_000, 1, PcmSampleEncoding.PCM_FLOAT).use { resampler ->
            val output = readSamples(resampler.process(pcm(FloatArray(9_600) { sine(30_000.0, it) })))

            val steady = output.drop(500)
            val rms = sqrt(steady.sumOf { it * it } / steady.size)
            assertTrue("30 kHz 应落在阻带，实测 RMS=$rms", rms < 1e-4)
        }
    }

    // 24 位整型源按 2 的幂归一化，缩放本身不引入舍入
    @Test
    fun `整型源按二的幂归一化`() {
        PcmResampler(96_000, 48_000, 1, PcmSampleEncoding.PCM_24BIT).use { resampler ->
            val quarter = 1 shl 21
            val buffer = ByteBuffer.allocateDirect(4_800 * 3).order(ByteOrder.LITTLE_ENDIAN)
            repeat(4_800) {
                buffer.put((quarter and 0xFF).toByte())
                buffer.put(((quarter shr 8) and 0xFF).toByte())
                buffer.put(((quarter shr 16) and 0xFF).toByte())
            }
            buffer.flip()

            val output = readSamples(resampler.process(buffer))

            output.slice(500 until 1_000).forEach { assertEquals(0.25, it, 1e-12) }
        }
    }

    // 96k 降到 44.1k 是抽样比里最难的一档，仍应保持通带完整
    @Test
    fun `非整数比降采样保持通带幅度`() {
        PcmResampler(96_000, 44_100, 1, PcmSampleEncoding.PCM_FLOAT).use { resampler ->
            val output = readSamples(resampler.process(pcm(FloatArray(9_600) { sine(1_000.0, it) })))

            val peak = output.drop(500).maxOf { abs(it) }
            assertEquals(1.0, peak, 1e-4)
        }
    }

    private fun sine(frequency: Double, index: Int): Float =
        sin(2.0 * PI * frequency * index / 96_000.0).toFloat()

    private fun pcm(samples: FloatArray): ByteBuffer {
        val buffer = ByteBuffer.allocateDirect(samples.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { buffer.putFloat(it) }
        buffer.flip()
        return buffer
    }

    private fun readSamples(buffer: ByteBuffer): DoubleArray {
        val copy = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val result = DoubleArray(copy.remaining() / 8)
        copy.asDoubleBuffer().get(result)
        return result
    }

    private companion object {
        /** 24 位满幅半个 LSB，数值误差低于它即对 24 位透明 */
        const val HALF_LSB_24 = 1.0 / 16_777_216.0 / 2.0
    }
}