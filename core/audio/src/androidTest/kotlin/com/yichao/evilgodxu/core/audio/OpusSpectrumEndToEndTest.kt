package com.yichao.evilgodxu.core.audio

import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yichao.evilgodxu.core.audio.analysis.PcmDecode
import com.yichao.evilgodxu.core.audio.analysis.PcmTarget
import com.yichao.evilgodxu.core.audio.analysis.Spectrogram
import com.yichao.evilgodxu.core.audio.analysis.SpectrogramDecoder
import com.yichao.evilgodxu.core.model.MusicTrack
import java.io.File
import java.nio.ByteBuffer
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Opus 频谱端到端验收：自研 Opus 解码核 → 切片 → 原生 FFT → 归一化，整条生产链路。
 *
 * 夹具是五段单频正弦（200 Hz / 1 kHz / 4 kHz / 8 kHz / 16 kHz，48 kHz 立体声），
 * 分 36 秒与 120 秒两份：短的验证频率定位与全带宽，长的验证列数触顶归并后时间轴仍等距；
 * 另有一个 120 秒的耗时标尺。夹具放外部文件目录（bench/），缺失时跳过而不是失败。
 */
@RunWith(AndroidJUnit4::class)
class OpusSpectrumEndToEndTest {

    @Test
    fun `Opus 端到端频谱的频率定位正确`() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.getExternalFilesDir(null), FIXTURE).apply { parentFile?.mkdirs() }
        assumeTrue("缺少夹具 ${file.absolutePath}", file.isFile)

        val track = MusicTrack(
            id = 1L,
            path = file.absolutePath,
            audioUri = "file:${file.absolutePath}",
            title = "Opus 频谱验收",
            artist = "Opus 频谱验收",
            duration = DURATION_MS,
            albumId = 0L,
        )
        val spectrogram = runBlocking {
            // 与生产同一条调度路径：分析线程池挂在 Default 上
            withContext(Dispatchers.Default) { SpectrogramDecoder.decode(track) }
        }
        assertNotNull("Opus 夹具没有产出频谱矩阵", spectrogram)
        val matrix = spectrogram!!

        val report = StringBuilder()
        report.line("夹具 ${file.name}（${file.length() / 1024} KB）")
        report.line("矩阵 ${matrix.columns} 列 × ${matrix.rows} 行，采样率 ${matrix.sampleRate} Hz")
        assertTrue("矩阵为空", matrix.columns > 0)
        assertTrue("行数应为 ${EXPECTED_ROWS}", matrix.rows == EXPECTED_ROWS)
        assertTrue(
            "采样率应为解码核的 48 kHz，实际 ${matrix.sampleRate}",
            matrix.sampleRate == OUTPUT_SAMPLE_RATE,
        )
        // 36 秒 × 48 kHz / 1024 跳步约 1687 个整窗，低于 2048 列上限不会触发归并，
        // 列与时间严格线性；列数明显偏少即中途丢帧
        assertTrue(
            "列数 ${matrix.columns} 偏少，解码疑似中途丢帧",
            matrix.columns in MIN_COLUMNS..MAX_COLUMNS,
        )
        val failures = segmentFailures(matrix, report)
        val text = report.toString()
        outputFile().writeText(text)
        text.lineSequence().forEach { println("SPECTRUM-OPUS $it") }
        assertTrue(
            "频率定位不符：\n${failures.joinToString("\n")}\n$text",
            failures.isEmpty(),
        )
    }

    /**
     * 长曲时间轴：120 秒超过 2048 列上限，跨度翻倍后列与时间必须仍然等距。
     * 若按列比例取段中心还能命中对应频率，就说明横轴没有前压后拉。
     */
    @Test
    fun `长曲时间轴保持等距`() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.getExternalFilesDir(null), LONG_FIXTURE)
        assumeTrue("缺少长曲夹具 ${file.absolutePath}", file.isFile)
        val track = MusicTrack(
            id = 5L,
            path = file.absolutePath,
            audioUri = "file:${file.absolutePath}",
            title = "长曲等距",
            artist = "长曲等距",
            duration = 120_000L,
            albumId = 0L,
        )
        val spectrogram = runBlocking {
            withContext(Dispatchers.Default) { SpectrogramDecoder.decode(track) }
        }
        assertNotNull("长曲夹具没有产出频谱矩阵", spectrogram)
        val matrix = spectrogram!!
        val report = StringBuilder()
        report.line("矩阵 ${matrix.columns} 列 × ${matrix.rows} 行，采样率 ${matrix.sampleRate} Hz")
        assertTrue("行数应为 ${EXPECTED_ROWS}", matrix.rows == EXPECTED_ROWS)
        assertTrue(
            "采样率应为解码核的 48 kHz，实际 ${matrix.sampleRate}",
            matrix.sampleRate == OUTPUT_SAMPLE_RATE,
        )
        // 5625 个整窗压缩到 4 窗/列，约 1406 列
        assertTrue(
            "列数 ${matrix.columns} 与等距压缩后的预期不符",
            matrix.columns in LONG_COLUMNS,
        )
        val failures = segmentFailures(matrix, report)
        val text = report.toString()
        File(context.getExternalFilesDir(null), "spectrum-opus-long.txt").writeText(text)
        text.lineSequence().forEach { println("SPECTRUM-OPUS-LONG $it") }
        assertTrue(
            "长曲时间轴不等距：\n${failures.joinToString("\n")}\n$text",
            failures.isEmpty(),
        )
    }

    /** 按段中心列取主峰，返回未命中预期频率的描述 */
    private fun segmentFailures(matrix: Spectrogram, report: StringBuilder): List<String> {
        val rowHz = matrix.sampleRate.toDouble() / 2 / matrix.rows
        return TONES.toList().mapIndexedNotNull { segment, frequency ->
            val column = matrix.columns * (2 * segment + 1) / (2 * TONES.size)
            val half = (matrix.columns / 200).coerceAtLeast(2)
            val peakRow = peakRow(matrix, column, half)
            val peakHz = (peakRow + 0.5) * rowHz
            report.line(
                String.format(
                    Locale.ROOT,
                    "  第 %d 段：预期 %5d Hz，峰值第 %3d 行 ≈ %5.0f Hz，偏差 %+.0f Hz",
                    segment + 1, frequency, peakRow, peakHz, peakHz - frequency,
                ),
            )
            if (abs(peakHz - frequency) > rowHz * ROW_TOLERANCE) {
                "第 ${segment + 1} 段预期 $frequency Hz，峰值落在 ${"%.0f".format(peakHz)} Hz"
            } else {
                null
            }
        }
    }

    /**
     * 两种编码模式的真实素材：CELT 立体声与 SILK 单声道。
     * 各 3 秒，只验整条链路能出图、规格对、列数与时长吻合（不明显丢帧）。
     */
    @Test
    fun `CELT 与 SILK 素材都能出图`() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val failures = REAL_FIXTURES.mapNotNull { name ->
            val file = File(context.cacheDir, name).apply {
                writeBytes(instrumentation.context.assets.open("audio/$name").use { it.readBytes() })
            }
            try {
                val track = MusicTrack(
                    id = 3L,
                    path = file.absolutePath,
                    audioUri = "file:${file.absolutePath}",
                    title = name,
                    artist = name,
                    duration = 3_000L,
                    albumId = 0L,
                )
                val matrix = runBlocking {
                    withContext(Dispatchers.Default) { SpectrogramDecoder.decode(track) }
                }
                when {
                    matrix == null -> "$name 没有产出频谱矩阵"
                    matrix.rows != EXPECTED_ROWS -> "$name 行数 ${matrix.rows}"
                    matrix.sampleRate != OUTPUT_SAMPLE_RATE -> "$name 采样率 ${matrix.sampleRate}"
                    matrix.columns !in REAL_COLUMNS -> "$name 列数 ${matrix.columns}，与 3 秒时长不符"
                    else -> null
                }
            } finally {
                file.delete()
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /**
     * 立体声 SILK 走单声道解码：左 440 Hz、右 880 Hz，降混后两个音都要在。
     * 只取一个声道或降混错误时，会只剩一条谱线。
     */
    @Test
    fun `立体声 SILK 降混后两个声道的音都保留`() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val name = "opus-silk-stereo-32k.opus"
        val file = File(context.cacheDir, name).apply {
            writeBytes(instrumentation.context.assets.open("audio/$name").use { it.readBytes() })
        }
        try {
            val track = MusicTrack(
                id = 7L,
                path = file.absolutePath,
                audioUri = "file:${file.absolutePath}",
                title = name,
                artist = name,
                duration = 3_000L,
                albumId = 0L,
            )
            val matrix = runBlocking {
                withContext(Dispatchers.Default) { SpectrogramDecoder.decode(track) }
            }
            assertNotNull("$name 没有产出频谱矩阵", matrix)
            val column = matrix!!.columns / 2
            val rowHz = matrix.sampleRate / 2.0 / matrix.rows
            fun peakNear(hz: Int): Float {
                val center = (hz / rowHz).toInt()
                var peak = 0f
                for (row in (center - 3)..(center + 3)) {
                    if (row in 0 until matrix.rows) {
                        peak = maxOf(peak, matrix.intensityAt(column, row))
                    }
                }
                return peak
            }
            val left = peakNear(440)
            val right = peakNear(880)
            assertTrue("440 Hz 峰值 $left 偏低，左声道可能没被混入", left > 0.5f)
            assertTrue("880 Hz 峰值 $right 偏低，右声道可能没被混入", right > 0.5f)
        } finally {
            file.delete()
        }
    }

    /**
     * 耗时标尺：120 秒 Opus 走完整条链路，重复三次取最好。
     * 进度到 0.99 的时刻即解码收尾，后半段是变换清空与归一化。
     */
    @Test
    fun `长曲端到端耗时`() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.getExternalFilesDir(null), LONG_FIXTURE)
        assumeTrue("缺少长曲夹具 ${file.absolutePath}", file.isFile)
        val track = MusicTrack(
            id = 4L,
            path = file.absolutePath,
            audioUri = "file:${file.absolutePath}",
            title = "长曲",
            artist = "长曲",
            duration = 120_000L,
            albumId = 0L,
        )
        val report = StringBuilder()
        var best = Long.MAX_VALUE
        var decodeUs = 0L
        var columns = 0
        repeat(REPEATS) {
            var decodeMark = 0L
            val start = System.nanoTime()
            val matrix = runBlocking {
                // 与生产同一条调度路径：分析线程池挂在 Default 上
                withContext(Dispatchers.Default) {
                    SpectrogramDecoder.decode(track) { progress ->
                        if (progress >= 0.99f && decodeMark == 0L) decodeMark = System.nanoTime()
                    }
                }
            }
            val elapsed = System.nanoTime() - start
            assertNotNull("夹具 ${file.name} 没有产出频谱矩阵", matrix)
            if (elapsed < best) {
                best = elapsed
                decodeUs = if (decodeMark > 0L) (decodeMark - start) / 1000 else 0L
                columns = matrix!!.columns
            }
        }
        val totalMs = best / 1_000_000.0
        val reportLine = String.format(
            Locale.ROOT,
            "夹具 %s：总耗时 %.0f ms（解码 %.0f ms），%.0f× 实时，%d 列",
            file.name, totalMs, decodeUs / 1000.0, AUDIO_SECONDS / (totalMs / 1000.0), columns,
        )
        report.line(reportLine)
        val text = report.toString()
        File(context.getExternalFilesDir(null), "spectrum-opus-time.txt").writeText(text)
        text.lineSequence().forEach { println("SPECTRUM-OPUS-TIME $it") }
    }

    /**
     * 阶段耗时：只解复用+解码+写浮点（不切片），以及在此基础上加切片。
     * 端到端减去这两段，剩下的就是 FFT、归一化与调度。
     */
    @Test
    fun `长曲解码与切片分段耗时`() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.getExternalFilesDir(null), LONG_FIXTURE)
        assumeTrue("缺少长曲夹具 ${file.absolutePath}", file.isFile)
        val decodeNs = measureStage(file, slice = false)
        val sliceNs = measureStage(file, slice = true)
        val report = String.format(
            Locale.ROOT,
            "夹具 %s：解码 %.0f ms，解码+切片 %.0f ms，切片 %.0f ms",
            file.name, decodeNs / 1e6, sliceNs / 1e6, (sliceNs - decodeNs) / 1e6,
        )
        File(context.getExternalFilesDir(null), "spectrum-opus-stage.txt").writeText(report)
        println("SPECTRUM-OPUS-STAGE $report")
    }

    /** 只解复用：逐包读出再前进，不做解码，用来拆开解码阶段的两块成本 */
    @Test
    fun `长曲解复用单独耗时`() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.getExternalFilesDir(null), LONG_FIXTURE)
        assumeTrue("缺少长曲夹具 ${file.absolutePath}", file.isFile)
        var best = Long.MAX_VALUE
        repeat(REPEATS) {
            val extractor = MediaExtractor()
            val start = System.nanoTime()
            try {
                extractor.setDataSource(file.path)
                val trackIndex = (0 until extractor.trackCount).first {
                    extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)
                        .orEmpty().startsWith("audio/")
                }
                extractor.selectTrack(trackIndex)
                val input = ByteBuffer.allocateDirect(MAX_PACKET_BYTES)
                while (true) {
                    input.clear()
                    if (extractor.readSampleData(input, 0) < 0) break
                    if (!extractor.advance()) break
                }
            } finally {
                extractor.release()
            }
            val elapsed = System.nanoTime() - start
            if (elapsed < best) best = elapsed
        }
        val report = String.format(Locale.ROOT, "夹具 %s：只解复用 %.0f ms", file.name, best / 1e6)
        File(context.getExternalFilesDir(null), "spectrum-opus-demux.txt").writeText(report)
        println("SPECTRUM-OPUS-DEMUX $report")
    }

    /** 同一夹具重复多组取最好；slice 为 true 时把解码输出送进生产切片器 */
    private fun measureStage(file: File, slice: Boolean): Long {
        var best = Long.MAX_VALUE
        repeat(REPEATS) {
            val extractor = MediaExtractor()
            val start = System.nanoTime()
            try {
                runBlocking {
                    withContext(Dispatchers.Default) {
                        extractor.setDataSource(file.path)
                        val trackIndex = (0 until extractor.trackCount).first {
                            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)
                                .orEmpty().startsWith("audio/")
                        }
                        extractor.selectTrack(trackIndex)
                        val format = extractor.getTrackFormat(trackIndex)
                        val mime = requireNotNull(format.getString(MediaFormat.KEY_MIME))
                        if (slice) {
                            drainWithSlicing(extractor, format, mime, file.path)
                        } else {
                            PcmDecode.drain(extractor, format, mime, file.path, CountingSink(), mono = true)
                        }
                    }
                }
            } finally {
                extractor.release()
            }
            val elapsed = System.nanoTime() - start
            if (elapsed < best) best = elapsed
        }
        return best
    }

    /** 与生产同一条切片器，窗口只归还、不做变换 */
    private suspend fun drainWithSlicing(
        extractor: MediaExtractor,
        format: MediaFormat,
        mime: String,
        path: String,
    ) = coroutineScope {
        val free = Channel<FloatArray>(WINDOW_POOL)
        repeat(WINDOW_POOL) { free.trySend(FloatArray(WINDOW_SIZE)) }
        val windows = Channel<SpectrogramDecoder.IndexedWindow>(WINDOW_POOL)
        val consumer = launch { for (window in windows) free.send(window.samples) }
        val slicer = SpectrogramDecoder.WindowSlicer(free)
        val sink = object : PcmTarget {
            override fun onSampleRate(rate: Int) = Unit

            override suspend fun accept(
                buffer: ByteBuffer,
                offset: Int,
                size: Int,
                channels: Int,
                encoding: Int,
            ) {
                slicer.feedBuffer(buffer, offset, size, channels, encoding, windows)
            }

            override suspend fun flush() {
                slicer.flush(windows)
            }
        }
        PcmDecode.drain(extractor, format, mime, path, sink, mono = true)
        windows.close()
        consumer.join()
    }

    /** 只统计解码输出，不切片 */
    private class CountingSink : PcmTarget {
        override fun onSampleRate(rate: Int) = Unit

        override suspend fun accept(
            buffer: ByteBuffer,
            offset: Int,
            size: Int,
            channels: Int,
            encoding: Int,
        ) = Unit

        override suspend fun flush() = Unit
    }

    /** 段中心附近若干列逐行取平均，返回最强行的下标 */
    private fun peakRow(matrix: Spectrogram, column: Int, halfWindow: Int): Int {
        val from = (column - halfWindow).coerceAtLeast(0)
        val to = (column + halfWindow + 1).coerceAtMost(matrix.columns)
        var bestRow = 0
        var best = -1.0
        for (row in 0 until matrix.rows) {
            var sum = 0.0
            for (c in from until to) sum += matrix.intensityAt(c, row)
            if (sum > best) {
                best = sum
                bestRow = row
            }
        }
        return bestRow
    }

    private fun outputFile(): File {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return File(context.getExternalFilesDir(null) ?: context.filesDir, REPORT_NAME)
    }

    private fun StringBuilder.line(text: String) {
        append(text).append('\n')
    }

    private companion object {
        const val FIXTURE = "bench/tone-36s.opus"
        const val LONG_FIXTURE = "bench/spectrum-tone-120s.opus"
        const val REPEATS = 3
        const val AUDIO_SECONDS = 120.0
        const val WINDOW_SIZE = 2048
        const val WINDOW_POOL = 32
        const val MAX_PACKET_BYTES = 1275
        const val REPORT_NAME = "spectrum-opus.txt"
        const val DURATION_MS = 36_000L
        const val OUTPUT_SAMPLE_RATE = 48_000
        const val EXPECTED_ROWS = 512
        const val MAX_COLUMNS = 2048
        const val MIN_COLUMNS = 1500
        // 120 秒约 5625 个整窗，按 4 窗/列压缩后约 1406 列
        val LONG_COLUMNS = 1380..1440
        // 3 秒素材约 140 列，预跳过与包边界会差几列
        val REAL_COLUMNS = 120..160
        val REAL_FIXTURES = listOf(
            "opus-celt-stereo-128k.opus",
            "opus-silk-mono-12k.opus",
            "opus-silk-stereo-32k.opus",
        )
        // 峰值允许偏两行半，抵消单频在 Hann 窗下的泄漏与行内平均
        const val ROW_TOLERANCE = 2.5
        val TONES = intArrayOf(200, 1_000, 4_000, 8_000, 16_000)
    }
}