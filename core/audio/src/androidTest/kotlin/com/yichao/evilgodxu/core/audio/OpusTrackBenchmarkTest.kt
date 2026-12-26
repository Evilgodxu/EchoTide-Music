package com.yichao.evilgodxu.core.audio

import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yichao.evilgodxu.core.audio.analysis.DecibelTable
import com.yichao.evilgodxu.core.audio.analysis.Fft
import com.yichao.evilgodxu.core.audio.analysis.FrameOrderer
import com.yichao.evilgodxu.core.audio.analysis.LoudnessChannels
import com.yichao.evilgodxu.core.audio.analysis.LoudnessMeter
import com.yichao.evilgodxu.core.audio.analysis.PcmDecode
import com.yichao.evilgodxu.core.audio.analysis.PcmFormat
import com.yichao.evilgodxu.core.audio.analysis.PcmTarget
import com.yichao.evilgodxu.core.audio.analysis.ReplayGainMeasurement
import com.yichao.evilgodxu.core.audio.analysis.Spectrogram
import com.yichao.evilgodxu.core.audio.analysis.SpectrogramDecoder
import com.yichao.evilgodxu.core.audio.codec.PcmEncoding
import com.yichao.evilgodxu.core.audio.opus.OpusNativeDecoder
import com.yichao.evilgodxu.core.model.MusicTrack
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.zip.CRC32
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 真实曲目（Tmp/DEMON'S_SHOT.wav 转出的 256 kbps 高品质 Opus）的整曲对照。
 *
 * 解码、频谱、响度都按「改动前 / 改动后 / 参考对象」同一套口径采集：
 * 解码对照官方 libopus 1.6.1（tools/opus-bench）；频谱对照纯 Kotlin 参考实现；
 * 响度对照纯 Kotlin 计量与外部 FFmpeg ebur128。报告写在 external files 根目录。
 */
@RunWith(AndroidJUnit4::class)
class OpusTrackBenchmarkTest {

    @Test
    fun `整曲高品质 Opus 解码耗时`() {
        val file = fixtureFile()
        val report = StringBuilder()
        if (!file.isFile) {
            report.line("缺少夹具 ${file.absolutePath}，跳过")
            writeReport(DECODE_REPORT, report)
            return
        }
        val extracted = extract(file)
        report.line(
            String.format(
                Locale.ROOT,
                "夹具 %s（%d KB），%d ch，%d 包，%.3f 秒音频",
                file.name,
                file.length() / 1024,
                extracted.channels,
                extracted.packets.size,
                extracted.totalSamples.toDouble() / OUTPUT_SAMPLE_RATE,
            ),
        )
        report.line("warmup $WARMUP_ROUNDS 轮，每组 $MEASURE_ROUNDS 轮，重复 $REPEATS 组取最好")
        report.line("")
        report.row("只解包", measure(extracted, null), extracted)
        report.row("解包+FLOAT", measure(extracted, PcmEncoding.FLOAT), extracted)
        report.row("解包+INT16", measure(extracted, PcmEncoding.INT16), extracted)
        writeReport(DECODE_REPORT, report)
    }

    /**
     * 导出 App 解码核的 16bit PCM，供与官方 libopus 1.6.1 的 opus_demo 输出逐样本对照。
     * 只有 instrumentation 参数 `-e opusDump true` 时才执行，避免每次基准都写 49 MB。
     */
    @Test
    fun `导出官方对照 PCM`() {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue("仅在 -e opusDump true 时导出", arguments.getString("opusDump") == "true")
        val file = fixtureFile()
        if (!file.isFile) return
        val extracted = extract(file)
        val out = File(requireNotNull(outputDir()), "opus-out/18-Opus-256k-app-int16.pcm")
        out.parentFile?.mkdirs()
        val pcm = ByteBuffer.allocateDirect(MAX_PCM_BYTES)
        val decoder = OpusNativeDecoder(extracted.channels, csd = extracted.csd)
        var bytesWritten = 0L
        try {
            FileOutputStream(out).use { sink ->
                for (packet in extracted.packets) {
                    decoder.decode(packet, packet.size)
                    if (decoder.sampleCount <= 0) continue
                    pcm.clear()
                    val written = decoder.writePcm(pcm, PcmEncoding.INT16)
                    val bytes = ByteArray(written)
                    pcm.position(0)
                    pcm.get(bytes)
                    sink.write(bytes)
                    bytesWritten += written
                }
            }
        } finally {
            decoder.close()
        }
        val message = "OPUS-DUMP ${out.absolutePath} $bytesWritten"
        println(message)
        writeReport(DUMP_REPORT, StringBuilder().append(message).append('\n'))
    }

    @Test
    fun `整曲频谱与纯 Kotlin 参考实现对照`() {
        val file = fixtureFile()
        val report = StringBuilder()
        if (!file.isFile) {
            report.line("缺少夹具 ${file.absolutePath}，跳过")
            writeReport(SPECTRUM_REPORT, report)
            return
        }
        val track = trackOf(file, AUDIO_MS)
        report.line(
            String.format(
                Locale.ROOT,
                "夹具 %s（%d KB，%.2f 秒），改动后重复 $REPEATS 组、参考实现重复 $REFERENCE_REPEATS 组，取最好",
                file.name,
                file.length() / 1024,
                AUDIO_MS / 1000.0,
            ),
        )
        var bestNative = Long.MAX_VALUE
        var native: Spectrogram? = null
        repeat(REPEATS) {
            val start = System.nanoTime()
            val result = runBlocking {
                withContext(Dispatchers.Default) { SpectrogramDecoder.decode(track) }
            }
            val elapsed = System.nanoTime() - start
            check(result != null) { "${file.name} 原生路径未出图" }
            if (elapsed < bestNative) {
                bestNative = elapsed
                native = result
            }
        }
        val nativeResult = requireNotNull(native)

        var bestReference = Long.MAX_VALUE
        var reference: Spectrogram? = null
        repeat(REFERENCE_REPEATS) {
            val start = System.nanoTime()
            val result = runBlocking { referenceSpectrum(track) }
            val elapsed = System.nanoTime() - start
            check(result != null) { "${file.name} 参考路径未出图" }
            if (elapsed < bestReference) {
                bestReference = elapsed
                reference = result
            }
        }
        val referenceResult = requireNotNull(reference)

        report.rowSpectrum("改动后（生产链路 / 原生核）", bestNative, nativeResult)
        report.rowSpectrum("参考对象（纯 Kotlin 实现）", bestReference, referenceResult)
        report.line("")
        report.line(compareMatrices(nativeResult, referenceResult))
        writeReport(SPECTRUM_REPORT, report)
    }

    @Test
    fun `整曲响度纯 Kotlin 参考实现`() {
        val file = fixtureFile()
        val report = StringBuilder()
        if (!file.isFile) {
            report.line("缺少夹具 ${file.absolutePath}，跳过")
            writeReport(LOUDNESS_REPORT, report)
            return
        }
        val start = System.nanoTime()
        val result = runBlocking {
            withContext(Dispatchers.Default) {
                val sink = ReferenceLoudnessSink(initialSampleRate = 0, channelMask = 0)
                check(decodeToTarget(file.path, sink, mono = false)) { "${file.name} 解码失败" }
                sink.result()
            }
        }
        val elapsed = System.nanoTime() - start
        report.line(
            String.format(
                Locale.ROOT,
                "夹具 %s（%d KB，%.2f 秒），参考对象为纯 Kotlin LoudnessMeter",
                file.name,
                file.length() / 1024,
                AUDIO_MS / 1000.0,
            ),
        )
        if (result == null) {
            report.line("参考实现未产出结果")
        } else {
            val totalMs = elapsed / 1_000_000.0
            report.line(
                String.format(
                    Locale.ROOT,
                    "  参考实现  %6.0f ms  %4.0f× 实时  %.2f LUFS  %+.2f dB  峰值 %.4f",
                    totalMs,
                    (AUDIO_MS / 1000.0) / (totalMs / 1000.0),
                    result.loudnessLufs,
                    result.gainDb,
                    result.peak,
                ),
            )
        }
        writeReport(LOUDNESS_REPORT, report)
    }

    private fun measure(extracted: Extracted, encoding: PcmEncoding?): Timing {
        val decoder = OpusNativeDecoder(extracted.channels, csd = extracted.csd)
        val pcm = ByteBuffer.allocateDirect(MAX_PCM_BYTES)
        try {
            repeat(WARMUP_ROUNDS) { decodeRound(decoder, extracted.packets, pcm, encoding) }
            return (1..REPEATS).map {
                val start = System.nanoTime()
                repeat(MEASURE_ROUNDS) { decodeRound(decoder, extracted.packets, pcm, encoding) }
                val elapsed = System.nanoTime() - start
                val packets = MEASURE_ROUNDS.toLong() * extracted.packets.size
                Timing(packetUs = elapsed / 1000.0 / packets)
            }.minBy { it.packetUs }
        } finally {
            decoder.close()
        }
    }

    private fun decodeRound(
        decoder: OpusNativeDecoder,
        packets: List<ByteArray>,
        pcm: ByteBuffer,
        encoding: PcmEncoding?,
    ) {
        packets.forEach { packet ->
            decoder.decode(packet, packet.size)
            if (encoding != null) {
                pcm.clear()
                decoder.writePcm(pcm, encoding)
            }
        }
    }

    /** 直接从 external files 的 bench 夹具拆包，避免把 8 MB 夹具复制进测试 APK。 */
    private fun extract(file: File): Extracted {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            val trackIndex = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) ==
                    MediaFormat.MIMETYPE_AUDIO_OPUS
            } ?: error("${file.name} 没有 Opus 轨道")
            extractor.selectTrack(trackIndex)
            val format = extractor.getTrackFormat(trackIndex)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val csd = requireNotNull(format.getByteBuffer("csd-0")) {
                "${file.name} 缺少 OpusHead"
            }.let { buffer -> ByteArray(buffer.remaining()).also { buffer.duplicate().get(it) } }

            val packets = mutableListOf<ByteArray>()
            val input = ByteBuffer.allocateDirect(MAX_PACKET_BYTES)
            while (true) {
                input.clear()
                val size = extractor.readSampleData(input, 0)
                if (size < 0) break
                input.position(0)
                input.limit(size)
                val bytes = ByteArray(size)
                input.get(bytes)
                packets += bytes
                if (!extractor.advance()) break
            }

            var totalSamples = 0L
            OpusNativeDecoder(channels, csd = csd).use { decoder ->
                packets.forEach { packet ->
                    decoder.decode(packet, packet.size)
                    totalSamples += decoder.sampleCount
                }
            }
            return Extracted(channels, csd, packets, totalSamples)
        } finally {
            extractor.release()
        }
    }

    /** 纯 Kotlin 同口径流水线：切片、Hann 窗、基 2 FFT、频带平均、增量归并、归一化。 */
    private suspend fun referenceSpectrum(track: MusicTrack): Spectrogram? =
        withContext(Dispatchers.Default) {
            coroutineScope {
                val freeWindows = Channel<FloatArray>(WINDOW_POOL_SIZE)
                repeat(WINDOW_POOL_SIZE) { freeWindows.trySend(FloatArray(FFT_SIZE)) }
                val windows = Channel<SpectrogramDecoder.IndexedWindow>(WINDOW_POOL_SIZE)
                val collector = SpectrogramDecoder.FrameCollector(
                    normalise = { power, powerOffset, columns, peak, out, outOffset ->
                        var src = powerOffset
                        var dst = outOffset
                        repeat(columns * FREQ_ROWS) {
                            val ratio = (power[src++] / peak).coerceAtLeast(MIN_RATIO)
                            out[dst++] = DecibelTable.level(ratio).toByte()
                        }
                    },
                    accumulate = { pending, frame, scale ->
                        for (row in pending.indices) {
                            pending[row] += (frame[row] - pending[row]) * scale
                        }
                    },
                )
                val rowPool = SpectrogramDecoder.RowPool()
                val orderer = FrameOrderer { frame ->
                    collector.store(frame)
                    rowPool.release(frame)
                }
                val slicer = SpectrogramDecoder.WindowSlicer(freeWindows, nativeDownmix = false)
                val sink = ReferenceSpectrumSink(slicer, windows, initialSampleRate = 0)
                val workers = List(WORKER_COUNT) {
                    launch {
                        val worker = ReferenceWorker()
                        try {
                            for (window in windows) {
                                val row = rowPool.acquire()
                                try {
                                    worker.analyse(window.samples, row)
                                    orderer.submit(window.index, row)
                                } catch (failure: Throwable) {
                                    rowPool.release(row)
                                    throw failure
                                }
                                freeWindows.send(window.samples)
                            }
                        } finally {
                            worker.close()
                        }
                    }
                }
                launch {
                    try {
                        check(decodeToTarget(track.path, sink, mono = true)) {
                            "${track.path} 参考频谱解码失败"
                        }
                    } finally {
                        windows.close()
                    }
                }
                workers.joinAll()
                collector.build(sink.sampleRate.coerceAtLeast(1), WORKER_COUNT)
            }
        }

    private suspend fun decodeToTarget(path: String, target: PcmTarget, mono: Boolean): Boolean {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(path)
            val trackIndex = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)
                    .orEmpty().startsWith("audio/")
            } ?: return false
            val format = extractor.getTrackFormat(trackIndex)
            extractor.selectTrack(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return false
            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE, 0)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 0)
            if (sampleRate <= 0 || channels <= 0) return false
            return PcmDecode.drain(extractor, format, mime, path, target, mono)
        } finally {
            extractor.release()
        }
    }

    private class ReferenceSpectrumSink(
        private val slicer: SpectrogramDecoder.WindowSlicer,
        private val windows: kotlinx.coroutines.channels.SendChannel<SpectrogramDecoder.IndexedWindow>,
        initialSampleRate: Int,
    ) : PcmTarget {

        var sampleRate: Int = initialSampleRate
            private set

        override fun onSampleRate(rate: Int) {
            sampleRate = rate
        }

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

    private class ReferenceWorker : AutoCloseable {
        private val window = Fft.hannWindow(FFT_SIZE)
        private val re = FloatArray(FFT_SIZE)
        private val im = FloatArray(FFT_SIZE)

        fun analyse(samples: FloatArray, out: FloatArray) {
            for (i in 0 until FFT_SIZE) {
                re[i] = samples[i] * window[i]
                im[i] = 0f
            }
            Fft.transform(re, im)
            var bin = 0
            for (row in 0 until FREQ_ROWS) {
                val end = ((row + 1) * HALF_SPECTRUM + FREQ_ROWS - 1) / FREQ_ROWS
                var acc = 0f
                var count = 0
                while (bin < end && bin < HALF_SPECTRUM) {
                    acc += re[bin] * re[bin] + im[bin] * im[bin]
                    bin++
                    count++
                }
                out[row] = if (count > 0) acc / count else 0f
            }
        }

        override fun close() = Unit
    }

    private class ReferenceLoudnessSink(
        initialSampleRate: Int,
        private val channelMask: Int,
    ) : PcmTarget {
        private var sampleRate = initialSampleRate
        private var meter: LoudnessMeter? = null
        private var samples = FloatArray(0)

        override fun onSampleRate(rate: Int) {
            if (meter == null) sampleRate = rate
        }

        override suspend fun accept(
            buffer: ByteBuffer,
            offset: Int,
            size: Int,
            channels: Int,
            encoding: Int,
        ) {
            buffer.order(ByteOrder.LITTLE_ENDIAN)
            val bytesPerSample = PcmFormat.bytesPerSample(encoding)
            val frameBytes = bytesPerSample * channels
            if (frameBytes <= 0) return
            val frames = size / frameBytes
            if (frames <= 0) return
            val active = meter ?: LoudnessMeter(
                sampleRate = sampleRate.coerceAtLeast(1),
                channels = channels,
                channelWeights = LoudnessChannels.weights(channels, channelMask),
            ).also { meter = it }
            if (samples.size < frames * channels) samples = FloatArray(frames * channels)
            var cursor = offset
            var index = 0
            for (frame in 0 until frames) {
                for (channel in 0 until channels) {
                    samples[index++] = PcmFormat.read(buffer, cursor, encoding)
                    cursor += bytesPerSample
                }
            }
            active.accept(samples, frames)
        }

        fun result(): ReplayGainMeasurement? = meter?.result()
    }

    private fun trackOf(file: File, audioMs: Long): MusicTrack = MusicTrack(
        id = 18L,
        path = file.absolutePath,
        audioUri = "file:${file.absolutePath}",
        title = "DEMON'S_SHOT 高品质 Opus",
        artist = "基准",
        duration = audioMs,
        albumId = 0L,
    )

    private fun compareMatrices(native: Spectrogram, reference: Spectrogram): String {
        if (native.values.size != reference.values.size ||
            native.columns != reference.columns ||
            native.rows != reference.rows
        ) {
            return "矩阵规格不一致：原生 ${native.columns}×${native.rows}，" +
                "参考 ${reference.columns}×${reference.rows}"
        }
        var mismatch = 0L
        var maxDiff = 0
        val count = native.values.size
        for (i in 0 until count) {
            val a = native.values[i].toInt() and 0xFF
            val b = reference.values[i].toInt() and 0xFF
            val diff = kotlin.math.abs(a - b)
            if (diff != 0) mismatch++
            if (diff > maxDiff) maxDiff = diff
        }
        val ratio = mismatch.toDouble() / count * 100.0
        return String.format(
            Locale.ROOT,
            "与参考对象逐字节对比：不一致 %d / %d（%.4f%%），最大档差 %d",
            mismatch,
            count,
            ratio,
            maxDiff,
        )
    }

    private fun crc32(bytes: ByteArray): Long = CRC32().let { crc ->
        crc.update(bytes)
        crc.value
    }

    private fun StringBuilder.row(label: String, timing: Timing, extracted: Extracted) {
        val realtime = extracted.totalSamples.toDouble() /
            (timing.packetUs * extracted.packets.size * 1e-6) / OUTPUT_SAMPLE_RATE
        append(
            String.format(
                Locale.ROOT,
                "  %-11s %7.2f µs/包  %7.1f× 实时",
                label,
                timing.packetUs,
                realtime,
            ),
        ).append('\n')
    }

    private fun StringBuilder.rowSpectrum(label: String, elapsedNs: Long, spectrogram: Spectrogram) {
        val totalMs = elapsedNs / 1_000_000.0
        append(
            String.format(
                Locale.ROOT,
                "  %-26s %6.0f ms  %4.0f× 实时  矩阵 %d × %d  CRC32 0x%08X",
                label,
                totalMs,
                (AUDIO_MS / 1000.0) / (totalMs / 1000.0),
                spectrogram.columns,
                spectrogram.rows,
                crc32(spectrogram.values),
            ),
        ).append('\n')
    }

    private fun fixtureFile(): File = File(requireNotNull(outputDir()), FIXTURE)

    private fun outputDir(): File? {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return context.getExternalFilesDir(null) ?: context.filesDir
    }

    private fun writeReport(name: String, report: StringBuilder) {
        val text = report.toString()
        File(requireNotNull(outputDir()), name).writeText(text)
        text.lineSequence().forEach { println("OPUS-TRACK $it") }
    }

    private fun StringBuilder.line(text: String) {
        append(text).append('\n')
    }

    private data class Timing(val packetUs: Double)

    private data class Extracted(
        val channels: Int,
        val csd: ByteArray,
        val packets: List<ByteArray>,
        val totalSamples: Long,
    )

    private companion object {
        const val FIXTURE = "bench/18-Opus-256k.opus"
        const val AUDIO_MS = 255_238L
        const val OUTPUT_SAMPLE_RATE = 48_000
        const val MAX_PACKET_BYTES = 8 * 1024
        const val MAX_PCM_BYTES = 5760 * 2 * 4
        const val WARMUP_ROUNDS = 2
        const val MEASURE_ROUNDS = 2
        const val REPEATS = 3
        const val REFERENCE_REPEATS = 2

        const val FFT_SIZE = 2048
        const val HALF_SPECTRUM = FFT_SIZE / 2 + 1
        const val FREQ_ROWS = 512
        const val MIN_RATIO = 1e-9f
        const val WINDOW_POOL_SIZE = 32
        val WORKER_COUNT =
            (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 8)

        const val DECODE_REPORT = "opus-track-decode.txt"
        const val DUMP_REPORT = "opus-track-dump.txt"
        const val SPECTRUM_REPORT = "opus-track-spectrum.txt"
        const val LOUDNESS_REPORT = "opus-track-loudness.txt"
    }
}