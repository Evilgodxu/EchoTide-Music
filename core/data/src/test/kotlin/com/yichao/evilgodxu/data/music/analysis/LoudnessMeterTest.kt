package com.yichao.evilgodxu.data.music.analysis

import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** K 加权 + 两级门限的整体响度 */
class LoudnessMeterTest {

    private fun feed(
        meter: LoudnessMeter,
        frequency: Double,
        amplitude: Double,
        seconds: Double,
        sampleRate: Int,
        phase: Double = 0.0,
    ) {
        val totalFrames = (sampleRate * seconds).toInt()
        val block = 1024
        val buffer = FloatArray(block)
        var written = 0
        while (written < totalFrames) {
            val frames = minOf(block, totalFrames - written)
            for (i in 0 until frames) {
                buffer[i] = (amplitude * sin(2.0 * Math.PI * frequency * (written + i) / sampleRate + phase)).toFloat()
            }
            meter.accept(buffer, frames)
            written += frames
        }
    }

    // 只给指定声道送信号，其余声道保持静音
    private fun feedChannel(
        meter: LoudnessMeter,
        channel: Int,
        channels: Int,
        frequency: Double,
        amplitude: Double,
        seconds: Double,
        sampleRate: Int,
    ) {
        val totalFrames = (sampleRate * seconds).toInt()
        val block = 1024
        val buffer = FloatArray(block * channels)
        var written = 0
        while (written < totalFrames) {
            val frames = minOf(block, totalFrames - written)
            buffer.fill(0f)
            for (i in 0 until frames) {
                buffer[i * channels + channel] =
                    (amplitude * sin(2.0 * Math.PI * frequency * (written + i) / sampleRate)).toFloat()
            }
            meter.accept(buffer, frames)
            written += frames
        }
    }

    @Test
    fun `满幅一半的千赫兹正弦响度约负九点零七LUFS`() {
        // -9.72 + K 加权 0.65dB 得 -9.07
        val meter = LoudnessMeter(sampleRate = 48_000, channels = 1)
        feed(meter, frequency = 1_000.0, amplitude = 0.5, seconds = 3.0, sampleRate = 48_000)
        val result = meter.result()!!

        assertEquals(-9.07, result.loudnessLufs, 0.1)
        assertEquals(0.5, result.peak, 0.001)
    }

    @Test
    fun `增益按十八LUFS目标换算`() {
        val meter = LoudnessMeter(sampleRate = 48_000, channels = 1)
        feed(meter, frequency = 1_000.0, amplitude = 0.5, seconds = 3.0, sampleRate = 48_000)
        val result = meter.result()!!

        // -18 目标，-9.07 增益 -8.93
        assertEquals(-8.93, result.gainDb, 0.1)
        assertEquals(-18.0, result.loudnessLufs + result.gainDb, 0.001)
    }

    @Test
    fun `静音不产生结果`() {
        val meter = LoudnessMeter(sampleRate = 44_100, channels = 2)
        meter.accept(FloatArray(44_100 * 2), 44_100)
        assertNull(meter.result())
    }

    @Test
    fun `样本不足一块时不产生结果`() {
        val meter = LoudnessMeter(sampleRate = 48_000, channels = 1)
        feed(meter, frequency = 1_000.0, amplitude = 0.9, seconds = 0.2, sampleRate = 48_000)
        assertNull(meter.result())
    }

    @Test
    fun `首块从零时刻起算并参与积分`() {
        val meter = LoudnessMeter(sampleRate = 48_000, channels = 1)
        feed(meter, frequency = 1_000.0, amplitude = 0.5, seconds = 0.4, sampleRate = 48_000)
        val result = meter.result()!!

        assertEquals(-9.07, result.loudnessLufs, 0.1)
    }

    @Test
    fun `五声道环绕声道比前置声道高一点五dB`() {
        val front = LoudnessMeter(48_000, 5, LoudnessChannels.weights(5, 0))
        feedChannel(front, channel = 0, channels = 5, frequency = 1_000.0, amplitude = 0.4, seconds = 3.0, sampleRate = 48_000)
        val surround = LoudnessMeter(48_000, 5, LoudnessChannels.weights(5, 0))
        feedChannel(surround, channel = 3, channels = 5, frequency = 1_000.0, amplitude = 0.4, seconds = 3.0, sampleRate = 48_000)

        val offset = surround.result()!!.loudnessLufs - front.result()!!.loudnessLufs
        assertEquals(1.49, offset, 0.05)
    }

    @Test
    fun `低频效果声道不计入响度`() {
        val meter = LoudnessMeter(48_000, 6, LoudnessChannels.weights(6, 0))
        feedChannel(meter, channel = 3, channels = 6, frequency = 1_000.0, amplitude = 0.8, seconds = 3.0, sampleRate = 48_000)

        assertNull(meter.result())
    }

    @Test
    fun `双声道同幅度的响度比单声道高三分贝`() {
        // BS.1770 按通道求和：两路同幅信号能量翻倍，正好 +3.01 dB
        val mono = LoudnessMeter(sampleRate = 44_100, channels = 1)
        feed(mono, frequency = 1_000.0, amplitude = 0.4, seconds = 2.0, sampleRate = 44_100)

        val stereo = LoudnessMeter(sampleRate = 44_100, channels = 2)
        val totalFrames = 44_100 * 2
        val block = 512
        val buffer = FloatArray(block * 2)
        var written = 0
        while (written < totalFrames) {
            val frames = minOf(block, totalFrames - written)
            for (i in 0 until frames) {
                val value = (0.4 * sin(2.0 * Math.PI * 1_000.0 * (written + i) / 44_100)).toFloat()
                buffer[i * 2] = value
                buffer[i * 2 + 1] = value
            }
            stereo.accept(buffer, frames)
            written += frames
        }

        val offset = stereo.result()!!.loudnessLufs - mono.result()!!.loudnessLufs
        assertEquals(3.01, offset, 0.02)
    }

    @Test
    fun `四倍过采样捕获采样点之间的峰值`() {
        // 12kHz 为 48kHz 的四分之一采样率，初相 45° 时采样点峰值只有 0.566，连续波形峰值 0.8
        val meter = LoudnessMeter(sampleRate = 48_000, channels = 1)
        feed(meter, frequency = 12_000.0, amplitude = 0.8, seconds = 1.0, sampleRate = 48_000, phase = Math.PI / 4)
        val result = meter.result()!!

        assertTrue(result.peak > 0.79)
    }

    @Test
    fun `低频正弦的真峰值接近采样峰值`() {
        val meter = LoudnessMeter(sampleRate = 48_000, channels = 1)
        feed(meter, frequency = 60.0, amplitude = 0.8, seconds = 2.0, sampleRate = 48_000)
        val result = meter.result()!!

        assertTrue(abs(result.peak - 0.8) < 0.01)
    }
}
