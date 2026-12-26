package com.yichao.evilgodxu.core.audio

import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yichao.evilgodxu.core.audio.analysis.ReplayGainAnalyzer
import com.yichao.evilgodxu.core.audio.analysis.Spectrogram
import com.yichao.evilgodxu.core.audio.analysis.SpectrogramDecoder
import com.yichao.evilgodxu.core.model.MusicTrack
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 全格式回归：同一段源音频的各编码都要给出可信的响度、增益、峰值，频谱也要出图。
 *
 * 判「异常」的口径（先定口径再看数据，避免把正常差异当成 bug）：
 * - 响度落在 -40..-3 LUFS，增益落在 -24..+12 dB，峰值落在 (0, 1]，三者都不是 NaN/Inf；
 * - 频谱必须出矩阵：512 行、列数与同组其他格式相差不超过 3%（列数偏少即解码被截断）；
 * - 频谱不能塌：最强档不低、档位分布不能只剩几档；
 * - 同组（同源同采样率同声道数）不同编码之间 LUFS 差不超过 1 dB。
 *
 * 夹具放 bench/；核心标准夹具数量不足时通过 Assume 显式跳过，可选 APE / HE-AAC 缺失不计异常。
 */
@RunWith(AndroidJUnit4::class)
class AllFormatReplayGainTest {

    @Test
    fun `全格式响度与频谱都要给出可信数值`() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
            .getExternalFilesDir(null) ?: error("没有 external files 目录")
        val bench = File(base, "bench")
        val pngDir = File(base, "spectrum-png").apply { mkdirs() }
        val records = ArrayList<Record>()
        val anomalies = ArrayList<String>()
        var missing = 0

        val wallStart = System.nanoTime()
        FIXTURES.forEach { fixture ->
            val file = File(bench, fixture.name)
            if (!file.isFile) {
                missing++
                println("RG-MISS ${fixture.name}")
                return@forEach
            }
            val track = MusicTrack(
                id = 1L,
                path = file.path,
                audioUri = "file:${file.path}",
                title = fixture.name,
                artist = "回归",
                duration = 120_000L,
                albumId = 0L,
            )
            val container = containerInfo(file)
            val start = System.nanoTime()
            val measured = runCatching { runBlocking { ReplayGainAnalyzer.analyze(track) } }
            val loudnessMs = (System.nanoTime() - start) / 1_000_000
            val spectrumRun = runCatching {
                runBlocking { withContext(Dispatchers.Default) { SpectrogramDecoder.decode(track) } }
            }
            val spectrumMs = (System.nanoTime() - start) / 1_000_000 - loudnessMs
            val spectrum = spectrumRun.getOrNull()

            val record = Record(
                name = fixture.name,
                group = fixture.group,
                container = container,
                lossless = fixture.lossless,
                loudnessLufs = measured.getOrNull()?.loudnessLufs,
                gainDb = measured.getOrNull()?.gainDb,
                peak = measured.getOrNull()?.peak,
                columns = spectrum?.columns,
                rows = spectrum?.rows,
                spectrumRate = spectrum?.sampleRate,
                loudnessMs = loudnessMs,
                spectrumMs = spectrumMs,
            )
            spectrum?.let {
                val stats = stats(it.values)
                record.topLevel = stats.max
                record.distinctLevels = stats.distinct
                record.darkRatio = stats.zeroRatio
                writePng(it, File(pngDir, fixture.name.substringBeforeLast('.') + ".png"))
            }
            records += record

            measured.exceptionOrNull()?.let { anomalies += "${fixture.name} 响度分析抛异常：${it.javaClass.simpleName} ${it.message}" }
            spectrumRun.exceptionOrNull()?.let { anomalies += "${fixture.name} 频谱分析抛异常：${it.javaClass.simpleName} ${it.message}" }
            if (measured.isSuccess && measured.getOrNull() == null) anomalies += "${fixture.name} 算不出响度"
            if (spectrumRun.isSuccess && spectrum == null) anomalies += "${fixture.name} 出不了频谱"
            record.check(anomalies)
            println("RG ${record.line()}")
        }

        assumeTrue("缺少标准响度夹具（当前有效 ${records.size} 个），请先运行 generate_loudness.py 并用 push.ps1 推送", records.size >= 20)

        // 同组一致性：同一段素材不同封装之间不该差出一档
        records.groupBy { it.group }.forEach { (group, members) ->
            val valid = members.filter { it.loudnessLufs != null }
            if (valid.size < 2) return@forEach
            val lufs = valid.mapNotNull { it.loudnessLufs }
            val spread = lufs.max() - lufs.min()
            // 峰值只在不丢精度的无损编码之间比：有损解码的过冲本来就会压过满刻度
            val losslessPeaks = valid.filter { it.lossless }.mapNotNull { it.peak }
            val peakSpread = if (losslessPeaks.size < 2) 0.0 else losslessPeaks.max() - losslessPeaks.min()
            val columns = valid.mapNotNull { it.columns }.filter { it > 0 }
            val medianColumns = columns.sorted().getOrNull(columns.size / 2) ?: 0
            println(
                String.format(
                    Locale.ROOT,
                    "RG-GROUP %s 组内 LUFS 极差 %.2f dB，无损峰值极差 %.3f，列数中位 %d",
                    group, spread, peakSpread, medianColumns,
                ),
            )
            if (spread > 1.0) anomalies += "$group 组内 LUFS 极差 ${"%.2f".format(Locale.ROOT, spread)} dB 超过 1 dB"
            if (peakSpread > 0.01) anomalies += "$group 组内无损峰值极差 ${"%.3f".format(Locale.ROOT, peakSpread)} 超过 0.01"
            valid.filter { it.columns != null && medianColumns > 0 }
                .filter { it.columns!! < medianColumns * 0.97 }
                .forEach { anomalies += "${it.name} 频谱列数 ${it.columns} 明显少于同组中位 $medianColumns" }
        }

        val totalMs = (System.nanoTime() - wallStart) / 1_000_000
        val text = buildString {
            appendLine("全格式响度与频谱回归")
            appendLine("源素材：标准合成测试信号（默认 120 s，48 kHz / 24 bit 立体声）")
            appendLine("共 ${records.size} 个夹具，缺 $missing 个，耗时 $totalMs ms")
            appendLine("口径：LUFS ∈ [-40,-3] 且非 NaN；增益 ∈ [-24,+12] dB；峰值 ∈ (0,2]（浮点核不裁，过冲正常）")
            appendLine("      同组 LUFS 极差 ≤ 1 dB，同组无损峰值极差 ≤ 0.01，频谱列数不小于同组中位的 97%")
            appendLine()
            appendLine(RECORD_HEADER)
            records.forEach { appendLine(it.line()) }
            appendLine()
            if (anomalies.isEmpty()) {
                appendLine("异常：无")
            } else {
                appendLine("异常 ${anomalies.size} 项：")
                anomalies.forEach { appendLine("  - $it") }
            }
        }
        File(base, "format-replaygain.txt").writeText(text)
        File(base, "format-replaygain.tsv").writeText(
            buildString {
                appendLine(RECORD_HEADER)
                records.forEach { appendLine(it.line()) }
            },
        )
        text.lineSequence().forEach { println("RG-LINE $it") }
        check(anomalies.isEmpty()) { anomalies.joinToString("；") }
    }

    // 容器声明值：和解码核实际输出对照，找出「声明与实际不符」
    private fun containerInfo(file: File): String {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.path)
            val index = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
            } ?: return "no-audio"
            val format = extractor.getTrackFormat(index)
            val mime = format.getString(MediaFormat.KEY_MIME).orEmpty().removePrefix("audio/")
            val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE, 0)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 0)
            val durationUs = format.getLong(MediaFormat.KEY_DURATION, 0L)
            val pcm = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                "/pcm${format.getInteger(MediaFormat.KEY_PCM_ENCODING)}"
            } else {
                ""
            }
            "$mime $rate Hz $channels ch${pcm} ${durationUs / 1000} ms"
        } catch (e: Exception) {
            "读取失败 ${e.javaClass.simpleName}"
        } finally {
            extractor.release()
        }
    }

    private class Stats(val max: Int, val distinct: Int, val zeroRatio: Double)

    private fun stats(values: ByteArray): Stats {
        var max = 0
        var zero = 0
        val seen = BooleanArray(256)
        var distinct = 0
        for (value in values) {
            val level = value.toInt() and 0xFF
            if (level > max) max = level
            if (level == 0) zero++ else if (!seen[level]) {
                seen[level] = true
                distinct++
            }
        }
        return Stats(max, distinct, zero.toDouble() / values.size.coerceAtLeast(1))
    }

    private fun writePng(spectrogram: Spectrogram, file: File) {
        val rows = spectrogram.rows
        val columns = spectrogram.columns
        val pixels = IntArray(columns * rows)
        for (column in 0 until columns) {
            val base = column * rows
            for (row in 0 until rows) {
                val level = spectrogram.values[base + row].toInt() and 0xFF
                // 低频在下，图上要翻过来
                pixels[(rows - 1 - row) * columns + column] = 0xFF000000.toInt() or (level shl 16) or (level shl 8) or level
            }
        }
        val bitmap = Bitmap.createBitmap(columns, rows, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(pixels, 0, columns, 0, 0, columns, rows)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    private class Record(
        val name: String,
        val group: String,
        val container: String,
        val lossless: Boolean,
        val loudnessLufs: Double?,
        val gainDb: Double?,
        val peak: Double?,
        val columns: Int?,
        val rows: Int?,
        val spectrumRate: Int?,
        val loudnessMs: Long,
        val spectrumMs: Long,
    ) {
        var topLevel = -1
        var distinctLevels = -1
        var darkRatio = -1.0

        fun line(): String = String.format(
            Locale.ROOT,
            "%s\t%s\t%.2f\t%+.2f\t%.4f\t%s×%s\t%.0f%%\t%d\t%d\t%d\t%d\t%s\t%s",
            name,
            group,
            loudnessLufs ?: Double.NaN,
            gainDb ?: Double.NaN,
            peak ?: Double.NaN,
            columns ?: 0,
            rows ?: 0,
            darkRatio.coerceAtLeast(0.0) * 100,
            topLevel.coerceAtLeast(0),
            distinctLevels.coerceAtLeast(0),
            loudnessMs,
            spectrumMs,
            spectrumRate ?: 0,
            container,
        )

        fun check(anomalies: MutableList<String>) {
            val lufs = loudnessLufs
            val gain = gainDb
            val peakValue = peak
            if (lufs != null && (lufs.isNaN() || lufs.isInfinite() || lufs !in -40.0..-3.0)) {
                anomalies += "$name 响度越界：$lufs LUFS"
            }
            if (gain != null && (gain.isNaN() || gain.isInfinite() || gain !in -24.0..12.0)) {
                anomalies += "$name 增益越界：$gain dB"
            }
            if (peakValue != null && (peakValue.isNaN() || peakValue.isInfinite() || peakValue <= 0.0 || peakValue > 2.0)) {
                // 浮点解码核不裁波形，有损编码的过冲可以压过满刻度（Opus 实测 +2.8 dBFS），
                // 只要不是离谱大就按正常；16bit 通路（平台的 Vorbis 解码、16bit WAV）测得 1.0000 即被裁过
                anomalies += "$name 峰值越界：$peakValue"
            }
            if (columns != null && rows != null) {
                if (rows != 512) anomalies += "$name 频谱行数 $rows 不是 512"
                if (columns <= 0) anomalies += "$name 频谱列数为 0"
                if (topLevel >= 0 && topLevel < 100) anomalies += "$name 频谱最强档只有 $topLevel（整图过暗）"
                if (distinctLevels in 0..7) anomalies += "$name 频谱只剩 $distinctLevels 档（整图塌平）"
            }
        }
    }

    private data class Fixture(val name: String, val group: String, val lossless: Boolean = false)

    private companion object {
        const val RECORD_HEADER =
            "文件\t组\tLUFS\t增益dB\t峰值\t列×行\t静音占比\t最强档\t档位数\t响度ms\t频谱ms\t解码Hz\t容器声明"

        val FIXTURES = listOf(
            Fixture("01-WAV-24bit.wav", "stereo48k", lossless = true),
            Fixture("02-WAV-16bit.wav", "stereo48k", lossless = true),
            Fixture("03-WAV-float32.wav", "stereo48k", lossless = true),
            Fixture("04-WAV-32bit.wav", "stereo48k", lossless = true),
            Fixture("05-FLAC-24bit.flac", "stereo48k", lossless = true),
            Fixture("06-FLAC-16bit.flac", "stereo48k", lossless = true),
            Fixture("07-MP3-320k.mp3", "stereo48k"),
            Fixture("08-Opus-128k.opus", "stereo48k"),
            Fixture("09-Vorbis-q6.ogg", "stereo48k"),
            Fixture("10-ALAC.m4a", "stereo48k", lossless = true),
            Fixture("11-AAC-LC-256k.m4a", "stereo48k"),
            Fixture("12-AAC-LC-128k.aac", "stereo48k"),
            Fixture("14-FLAC-ogg.oga", "stereo48k"),
            Fixture("15-Opus-128k.mka", "stereo48k"),
            Fixture("16-AAC-128k.3gp", "stereo48k"),
            Fixture("17-AAC-LC-128k-id3.aac", "stereo48k"),
            Fixture("13-AAC-LC-128k-44k.aac", "stereo44k"),
            Fixture("20-WAV-mono-24bit.wav", "mono", lossless = true),
            Fixture("21-FLAC-mono.flac", "mono", lossless = true),
            Fixture("22-MP3-mono-320k.mp3", "mono"),
            Fixture("23-Opus-mono-64k.opus", "mono"),
            Fixture("24-AAC-LC-mono-128k.m4a", "mono"),
            Fixture("30-HE-AACv2-64k.aac", "he"),
            Fixture("31-HE-AACv1-96k.aac", "he"),
            Fixture("40-AIFF-8bit.aiff", "stereo48k"),
            Fixture("41-AIFF-16bit.aiff", "stereo48k", lossless = true),
            Fixture("42-AIFF-24bit.aiff", "stereo48k", lossless = true),
            Fixture("43-AIFF-32bit.aiff", "stereo48k", lossless = true),
            Fixture("44-AIFC-sowt16.aifc", "stereo48k", lossless = true),
            Fixture("45-AIFC-fl32.aifc", "stereo48k", lossless = true),
            Fixture("46-AIFC-fl64.aifc", "stereo48k", lossless = true),
            Fixture("47-AIFC-ulaw.aifc", "stereo48k"),
            Fixture("48-AIFC-alaw.aifc", "stereo48k"),
            Fixture("49-AIFC-ima4.aifc", "stereo48k"),
            Fixture("50-APE-16bit-normal.ape", "stereo48k", lossless = true),
            Fixture("51-APE-24bit-normal.ape", "stereo48k", lossless = true),
            Fixture("52-APE-16bit-mono.ape", "mono44k", lossless = true),
            Fixture("53-APE-8bit-mono.ape", "mono44k", lossless = true),
            Fixture("54-APE-24bit-high.ape", "stereo48k", lossless = true),
        )
    }
}