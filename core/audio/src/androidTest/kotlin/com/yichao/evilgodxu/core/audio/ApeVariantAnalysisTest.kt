package com.yichao.evilgodxu.core.audio

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yichao.evilgodxu.core.audio.analysis.ReplayGainAnalyzer
import com.yichao.evilgodxu.core.audio.analysis.ReplayGainMeasurement
import com.yichao.evilgodxu.core.audio.analysis.Spectrogram
import com.yichao.evilgodxu.core.audio.analysis.SpectrogramDecoder
import com.yichao.evilgodxu.core.model.MusicTrack
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** APE 8bit、单声道与高压缩等级变体的响度与出图回归 */
@RunWith(AndroidJUnit4::class)
class ApeVariantAnalysisTest {

    @Test
    fun `APE 单声道与高压缩变体都能正确解码`() {
        val bench = File(
            InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null),
            "bench",
        )
        val mono16 = analyze(bench, "52-APE-16bit-mono.ape")
        val mono8 = analyze(bench, "53-APE-8bit-mono.ape")
        val high24 = analyze(bench, "54-APE-24bit-high.ape")
        val normal24 = analyze(bench, "51-APE-24bit-normal.ape")

        assertEquals("16bit 单声道应为 44.1k", 44_100, mono16.spectrum.sampleRate)
        assertEquals("8bit 单声道应为 44.1k", 44_100, mono8.spectrum.sampleRate)
        assertEquals("24bit 高压缩应为 48k", 48_000, high24.spectrum.sampleRate)
        assertEquals("单声道频谱列数应一致", mono16.spectrum.columns, mono8.spectrum.columns)
        assertEquals("24bit 高压缩与普通压缩列数应一致", normal24.spectrum.columns, high24.spectrum.columns)
        assertTrue("8bit 量化噪声不应改掉整体响度", abs(mono16.measurement.loudnessLufs - mono8.measurement.loudnessLufs) < 0.5)
        assertTrue("8bit 峰值不应异常", mono8.measurement.peak in 0.1..2.0)
        assertTrue(
            "高压缩不应改变无损解码响度",
            abs(normal24.measurement.loudnessLufs - high24.measurement.loudnessLufs) < 0.01,
        )
        assertTrue(
            "高压缩不应改变无损解码峰值",
            abs(normal24.measurement.peak - high24.measurement.peak) < 0.001,
        )
    }

    private data class Result(val measurement: ReplayGainMeasurement, val spectrum: Spectrogram)

    private fun analyze(bench: File, name: String): Result {
        val file = File(bench, name)
        assertTrue("缺少夹具 ${file.absolutePath}", file.isFile)
        val track = MusicTrack(
            id = 1L,
            path = file.path,
            audioUri = "file:${file.path}",
            title = name,
            artist = "APE 变体",
            duration = 255_000L,
            albumId = 0L,
        )
        val measurement = runBlocking { ReplayGainAnalyzer.analyze(track) }
        assertNotNull("$name 算不出响度", measurement)
        val spectrum = runBlocking {
            withContext(Dispatchers.Default) { SpectrogramDecoder.decode(track) }
        }
        assertNotNull("$name 出不了频谱", spectrum)
        assertTrue("$name LUFS 异常：${measurement!!.loudnessLufs}", measurement.loudnessLufs.isFinite())
        assertEquals("$name 频谱行数", 512, spectrum!!.rows)
        assertTrue("$name 频谱为空", spectrum.columns > 0)
        return Result(measurement, spectrum)
    }
}