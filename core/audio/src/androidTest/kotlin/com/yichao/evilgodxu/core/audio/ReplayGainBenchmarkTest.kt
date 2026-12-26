package com.yichao.evilgodxu.core.audio

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yichao.evilgodxu.core.audio.analysis.ReplayGainAnalyzer
import com.yichao.evilgodxu.core.audio.analysis.ReplayGainMeasurement
import com.yichao.evilgodxu.core.model.MusicTrack
import java.io.File
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 增益计算的整曲耗时，与频谱共用同一条解码链，所以两边的数才有可比性。
 * 再断言同一首两次分析结果完全一致——解码路径换实现时这一条不能变。
 */
@RunWith(AndroidJUnit4::class)
class ReplayGainBenchmarkTest {

    @Test
    fun `整曲增益分析的耗时`() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val report = StringBuilder()
        report.append("重复 ").append(REPEATS).append(" 组取最好，同一夹具比对解码路径\n\n")
        for (fixture in FIXTURES) {
            val file = File(context.getExternalFilesDir(null), fixture.path)
            if (!file.isFile) {
                report.append("  缺少夹具 ").append(fixture.path).append("，跳过\n")
                continue
            }
            val track = MusicTrack(
                id = 1L,
                path = file.absolutePath,
                audioUri = "file:${file.absolutePath}",
                title = "增益基准",
                artist = "增益基准",
                duration = fixture.audioMs,
                albumId = 0L,
            )
            var best = Long.MAX_VALUE
            var first: ReplayGainMeasurement? = null
            repeat(REPEATS) {
                val start = System.nanoTime()
                val result = runBlocking { ReplayGainAnalyzer.analyze(track) }
                val elapsed = System.nanoTime() - start
                assertNotNull("${fixture.path} 未产出增益", result)
                if (first == null) first = result
                // 解码路径不该影响结果，两次之间必须逐位一致
                check(result == first) { "${fixture.path} 两次分析结果不一致：$first vs $result" }
                if (elapsed < best) best = elapsed
            }
            val measurement = first!!
            val totalMs = best / 1_000_000.0
            report.append(
                String.format(
                    Locale.ROOT,
                    "  %-22s %6.0f ms  %4.0f× 实时  %.2f LUFS  %+.2f dB  峰值 %.4f\n",
                    fixture.path.substringAfterLast('/'),
                    totalMs,
                    (fixture.audioMs / 1000.0) / (totalMs / 1000.0),
                    measurement.loudnessLufs,
                    measurement.gainDb,
                    measurement.peak,
                ),
            )
        }
        val text = report.toString()
        outputFile().writeText(text)
        text.lineSequence().forEach { println("REPLAYGAIN-BENCH $it") }
    }

    private fun outputFile(): File {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return File(context.getExternalFilesDir(null) ?: context.filesDir, REPORT_NAME)
    }

    private data class Fixture(val path: String, val audioMs: Long)

    private companion object {
        const val REPEATS = 3
        const val REPORT_NAME = "replaygain-bench.txt"
        val FIXTURES = listOf(
            Fixture("bench/tone-120s.flac", 120_000L),
            Fixture("bench/tone-120s.m4a", 120_000L),
            Fixture("bench/tone-120s.opus", 120_000L),
            Fixture("bench/18-Opus-256k.opus", 255_238L),
        )
    }
}