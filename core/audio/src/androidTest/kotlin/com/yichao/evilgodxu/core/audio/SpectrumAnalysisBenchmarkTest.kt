package com.yichao.evilgodxu.core.audio

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yichao.evilgodxu.core.audio.analysis.Fft
import com.yichao.evilgodxu.core.audio.analysis.PcmFormat
import com.yichao.evilgodxu.core.audio.analysis.SpectrogramDecoder
import com.yichao.evilgodxu.core.model.MusicTrack
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.zip.CRC32
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 原生核与纯 Kotlin 参考实现的真机耗时标尺，不做断言，只出报告。
 *
 * 两条口径对应同一个入口的两版实现：参考实现是改造前的算式（复数 FFT 当实数用），
 * 原生核走实数打包 + NEON。每个口径重复多组取最好一组，抵消调度与降频抖动。
 * 报告写到 external files 下的 spectrum-bench.txt。
 */
@RunWith(AndroidJUnit4::class)
class SpectrumAnalysisBenchmarkTest {

    @Test
    fun `单窗变换的耗时与加速比`() {
        val window = Fft.hannWindow(FFT_SIZE)
        val samples = List(WINDOW_COUNT) { windowIndex -> samplesAt(windowIndex) }
        val report = StringBuilder()
        report.line("输入 $WINDOW_COUNT 个窗（对应 ${WINDOW_COUNT * HOP_SIZE / SAMPLE_RATE} 秒音频）")
        report.line("warmup $WARMUP_ROUNDS 轮，每组 $MEASURE_ROUNDS 轮，重复 $REPEATS 组")
        report.line("")

        val nativeSerial = serialNative(samples)
        val referenceSerial = serialReference(window, samples)
        report.row("原生(单线程)", nativeSerial, referenceSerial)
        report.row("参考(单线程)", referenceSerial, nativeSerial)

        val parts = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, MAX_PARTS)
        val nativeParallel = parallelNative(samples, parts)
        val referenceParallel = parallelReference(window, samples, parts)
        report.line("")
        report.row("原生(${parts}线程)", nativeParallel, referenceParallel)
        report.row("参考(${parts}线程)", referenceParallel, nativeParallel)

        val text = report.toString()
        outputFile().writeText(text)
        text.lineSequence().forEach { println("SPECTRUM-BENCH $it") }
    }

    /**
     * 各编码走自建核的端到端对照：同一段素材分别转成 AAC 与 Opus，
     * 解码、切片、变换、归一化全跑一遍，用来确认各核的速率在同一量级。
     */
    @Test
    fun `自建核各编码端到端的耗时`() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val report = StringBuilder()
        for (fixture in CODEC_FIXTURES) {
            val file = File(context.getExternalFilesDir(null), fixture.path)
            if (!file.isFile) {
                report.line("缺少夹具 ${file.absolutePath}，跳过")
                continue
            }
            val track = MusicTrack(
                id = 2L,
                path = file.absolutePath,
                audioUri = "file:${file.absolutePath}",
                title = fixture.path,
                artist = "对照",
                duration = (fixture.seconds * 1000).toLong(),
                albumId = 0L,
            )
            report.line("夹具 ${file.name}（${file.length() / 1024} KB），重复 $REPEATS 组取最好")
            var best = Long.MAX_VALUE
            var columns = 0
            var rows = 0
            var checksum = 0L
            repeat(REPEATS) {
                val start = System.nanoTime()
                val spectrogram = runBlocking {
                    withContext(Dispatchers.Default) { SpectrogramDecoder.decode(track) }
                }
                val elapsed = System.nanoTime() - start
                // 必须出图，出不了就是解码器创建或 PCM 解释出了问题
                check(spectrogram != null) { "${file.name} 未出图" }
                if (elapsed < best) {
                    best = elapsed
                    columns = spectrogram.columns
                    rows = spectrogram.rows
                    checksum = crc32(spectrogram.values)
                }
            }
            val totalMs = best / 1_000_000.0
            report.line(String.format(Locale.ROOT, "  总耗时 %.0f ms", totalMs))
            report.line(String.format(Locale.ROOT, "  矩阵 %d 列 × %d 行", columns, rows))
            report.line(String.format(Locale.ROOT, "  校验 CRC32 0x%08X", checksum))
            report.line(String.format(Locale.ROOT, "  %.0f× 实时", fixture.seconds / (totalMs / 1000.0)))
            report.line("")
        }
        val text = report.toString()
        outputFile(CODEC_REPORT).writeText(text)
        text.lineSequence().forEach { println("SPECTRUM-CODEC $it") }
    }

    /**
     * 整曲端到端：解码、切片、变换、归一化全跑一遍。
     * onProgress 达到 1 的时刻即解码收尾，后半段是变换线程清空与归一化的尾巴。
     */
    @Test
    fun `整曲端到端的耗时`() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.getExternalFilesDir(null), BENCH_AUDIO)
        val report = StringBuilder()
        if (!file.isFile) {
            report.line("缺少夹具 ${file.absolutePath}，跳过")
            outputFile(E2E_REPORT).writeText(report.toString())
            return
        }
        val track = MusicTrack(
            id = 1L,
            path = file.absolutePath,
            audioUri = "file:${file.absolutePath}",
            title = "基准",
            artist = "基准",
            duration = 120_000L,
            albumId = 0L,
        )
        report.line("夹具 ${file.name}（${file.length() / 1024} KB），重复 $REPEATS 组取最好")
        var best = Long.MAX_VALUE
        var sampleRate = 0
        var columns = 0
        var decodeUs = 0L
        var decodeSpeed = 0.0
        repeat(REPEATS) {
            var decodeMark = 0L
            // 进度与解码时长成正比，用首末两点斜率反推解码速率，再据此估解码耗时
            var firstProgress = 0f
            var firstMark = 0L
            val start = System.nanoTime()
            val spectrogram = runBlocking {
                // 与生产同一条调度路径：分析线程池挂在 Default 上，不能用 runBlocking 的单线程上下文
                withContext(Dispatchers.Default) {
                    SpectrogramDecoder.decode(track) { progress ->
                        // 容器时长略长于实际样本，进度停在 1 之前即算解码收尾
                        if (progress >= 0.99f && decodeMark == 0L) decodeMark = System.nanoTime()
                        if (progress > 0f && progress < 0.99f) {
                            if (firstProgress == 0f) {
                                firstProgress = progress
                                firstMark = System.nanoTime()
                            }
                            val elapsedAudio = (progress - firstProgress) * AUDIO_SECONDS
                            val elapsedWall = (System.nanoTime() - firstMark) / 1e9
                            if (elapsedWall > 0.2) decodeSpeed = elapsedAudio / elapsedWall
                        }
                    }
                }
            }
            val elapsed = System.nanoTime() - start
            if (spectrogram == null) {
                report.line("分析未产出矩阵")
                outputFile(E2E_REPORT).writeText(report.toString())
                return
            }
            if (elapsed < best) {
                best = elapsed
                sampleRate = spectrogram.sampleRate
                columns = spectrogram.columns
                decodeUs = if (decodeMark > 0L) (decodeMark - start) / 1000 else 0L
            }
        }
        val totalMs = best / 1_000_000.0
        report.line("")
        report.line(String.format(Locale.ROOT, "  总耗时 %.0f ms（其中解码 %.0f ms）", totalMs, decodeUs / 1000.0))
        report.line(
            String.format(
                Locale.ROOT,
                "  解码速率 %.0f× 实时，整曲估算 %.0f ms",
                decodeSpeed,
                AUDIO_SECONDS / decodeSpeed * 1000,
            ),
        )
        report.line(String.format(Locale.ROOT, "  矩阵 %d 列 × %d 行，采样率 %d Hz", columns, OUT_ROWS, sampleRate))
        report.line(String.format(Locale.ROOT, "  %.0f× 实时", AUDIO_SECONDS / (totalMs / 1000.0)))
        val text = report.toString()
        outputFile(E2E_REPORT).writeText(text)
        text.lineSequence().forEach { println("SPECTRUM-BENCH $it") }
    }

    /**
     * 切片与解交织：解码线程上的串行段，不受核数影响。
     * 用与生产同一条 WindowSlicer，喂 120 秒立体声 16bit。
     */
    @Test
    fun `切片解交织的耗时`() {
        val frames = 120 * SAMPLE_RATE
        val pcm = ByteArray(frames * 4)
        val report = StringBuilder()
        report.line("输入 ${frames / SAMPLE_RATE} 秒 / 立体声 16bit")
        report.line("")

        val timing = measure { runBlocking { sliceAll(pcm) } }
        report.line(
            String.format(
                Locale.ROOT,
                "  合计 %6.0f ms（%.2f µs/千帧）  %.0f× 实时",
                timing.totalUs / 1000.0,
                timing.totalUs * 1000 / frames,
                frames.toDouble() / SAMPLE_RATE / (timing.totalUs / 1e6),
            ),
        )
        val text = report.toString()
        outputFile(SLICE_REPORT).writeText(text)
        text.lineSequence().forEach { println("SPECTRUM-BENCH $it") }
    }

    /** 喂满整段后收尾，消费者只归还缓冲 */
    private suspend fun sliceAll(pcm: ByteArray) = withContext(Dispatchers.Default) {
        coroutineScope {
            val free = Channel<FloatArray>(POOL)
            repeat(POOL) { free.trySend(FloatArray(FFT_SIZE)) }
            val windows = Channel<SpectrogramDecoder.IndexedWindow>(POOL)
            val drain = launch {
                for (window in windows) free.send(window.samples)
            }
            val slicer = SpectrogramDecoder.WindowSlicer(free)
            val buffer = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
            var offset = 0
            while (offset < pcm.size) {
                val size = minOf(CHUNK_BYTES, pcm.size - offset)
                slicer.feedBuffer(buffer, offset, size, 2, PcmFormat.ENCODING_16BIT, windows)
                offset += size
            }
            slicer.flush(windows)
            windows.close()
            drain.join()
        }
    }

    /** 原生核串行跑完全部窗 */
    private fun serialNative(samples: List<FloatArray>): Timing = measure {
        val worker = SpectrogramDecoder.AnalysisWorker()
        try {
            for (window in samples) worker.analyse(window)
        } finally {
            worker.close()
        }
    }

    /** 参考实现串行跑完全部窗 */
    private fun serialReference(window: FloatArray, samples: List<FloatArray>): Timing =
        measure {
            val worker = ReferenceWorker(window)
            for (frame in samples) worker.analyse(frame)
        }

    /** 每线程一份句柄，按区间切分 */
    private fun parallelNative(samples: List<FloatArray>, parts: Int): Timing = measure {
        val latch = CountDownLatch(parts)
        repeat(parts) { part ->
            val from = samples.size * part / parts
            val to = samples.size * (part + 1) / parts
            Thread {
                val worker = SpectrogramDecoder.AnalysisWorker()
                try {
                    for (i in from until to) worker.analyse(samples[i])
                } finally {
                    worker.close()
                    latch.countDown()
                }
            }.start()
        }
        latch.await()
    }

    private fun parallelReference(window: FloatArray, samples: List<FloatArray>, parts: Int): Timing =
        measure {
            val latch = CountDownLatch(parts)
            repeat(parts) { part ->
                val from = samples.size * part / parts
                val to = samples.size * (part + 1) / parts
                Thread {
                    val worker = ReferenceWorker(window)
                    for (i in from until to) worker.analyse(samples[i])
                    latch.countDown()
                }.start()
            }
            latch.await()
        }

    private fun measure(block: () -> Unit): Timing {
        repeat(WARMUP_ROUNDS) { block() }
        return (1..REPEATS).map {
            val start = System.nanoTime()
            repeat(MEASURE_ROUNDS) { block() }
            val elapsed = System.nanoTime() - start
            Timing(
                totalUs = elapsed / 1000.0 / MEASURE_ROUNDS,
                windowUs = elapsed / 1000.0 / MEASURE_ROUNDS / WINDOW_COUNT,
            )
        }.minBy { it.windowUs }
    }

    /** 与改造前同一套算式：复用两块缓冲，输出每窗新分配 */
    private class ReferenceWorker(private val window: FloatArray) {

        private val re = FloatArray(FFT_SIZE)
        private val im = FloatArray(FFT_SIZE)

        fun analyse(samples: FloatArray): FloatArray {
            for (i in 0 until FFT_SIZE) {
                re[i] = samples[i] * window[i]
                im[i] = 0f
            }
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
    }

    /** 连续窗，跨窗相位连续，贴合真实音频 */
    private fun samplesAt(index: Int): FloatArray = FloatArray(FFT_SIZE) { offset ->
        val t = (index * HOP_SIZE + offset).toFloat() / SAMPLE_RATE
        val sweep = 0.35f * sin(2.0 * PI * (180 + 90 * sin(2.0 * PI * 0.05 * t)) * t).toFloat()
        val tone = 0.2f * sin(2.0 * PI * 1760 * t).toFloat()
        val noise = 0.08f * ((((index * FFT_SIZE + offset).toLong() * 2654435761L) ushr 24 and 0xFF) / 255f)
        sweep + tone + noise
    }

    private fun outputFile(name: String = REPORT_NAME): File {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return File(context.getExternalFilesDir(null) ?: context.filesDir, name)
    }

    private fun crc32(bytes: ByteArray): Long = CRC32().let { crc ->
        crc.update(bytes)
        crc.value
    }

    private fun StringBuilder.line(text: String) {
        append(text).append('\n')
    }

    /** 同一行里给出本口径耗时与对另一口径的加速比 */
    private fun StringBuilder.row(label: String, own: Timing, other: Timing) {
        append(
            String.format(
                Locale.ROOT,
                "  %-12s %7.1f ms  %6.1f µs/窗  %.2f×",
                label,
                own.totalUs / 1000.0,
                own.windowUs,
                other.windowUs / own.windowUs,
            ),
        ).append('\n')
    }

    private data class Timing(val totalUs: Double, val windowUs: Double)

    private data class CodecFixture(val path: String, val seconds: Double)

    private companion object {
        const val SAMPLE_RATE = 44_100
        const val FFT_SIZE = 2048
        const val HOP_SIZE = FFT_SIZE / 2
        const val HALF_SPECTRUM = FFT_SIZE / 2 + 1
        const val OUT_ROWS = 512
        const val WINDOW_COUNT = 2048
        const val WARMUP_ROUNDS = 3
        const val MEASURE_ROUNDS = 2
        const val REPEATS = 3
        const val MAX_PARTS = 8
        const val AUDIO_SECONDS = 120.0
        const val REPORT_NAME = "spectrum-bench.txt"
        const val E2E_REPORT = "spectrum-e2e.txt"
        const val SLICE_REPORT = "spectrum-slice.txt"
        const val CODEC_REPORT = "spectrum-codec.txt"
        const val POOL = 32
        const val CHUNK_BYTES = 64 * 1024
        const val BENCH_AUDIO = "bench/tone-120s.flac"
        /** 同一段素材的两种有损编码 + 整曲高品质 Opus，核对自建核速率与真实曲目表现 */
        val CODEC_FIXTURES = listOf(
            CodecFixture("bench/tone-120s.m4a", 120.0),
            CodecFixture("bench/tone-120s.opus", 120.0),
            CodecFixture("bench/18-Opus-256k.opus", 255.238),
        )
    }
}