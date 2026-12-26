package com.yichao.evilgodxu.core.data

import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.media.MediaScannerConnection
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import androidx.core.graphics.scale
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yichao.evilgodxu.core.data.library.MusicScanner
import com.yichao.evilgodxu.core.data.metadata.ContainerCoverReader
import com.yichao.evilgodxu.core.data.metadata.EmbeddedCoverReader
import com.yichao.evilgodxu.core.data.metadata.MusicCoverLoader
import com.yichao.evilgodxu.core.data.metadata.SystemThumbnailCache
import com.yichao.evilgodxu.core.data.metadata.ThumbnailDiskCache
import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.core.model.SYSTEM_THUMBNAIL_MAX_SIZE_PX
import com.yichao.evilgodxu.core.model.listCoverThumbnailSizePx
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 略缩图解码并行度真机标尺，不做断言，只出报告。
 *
 * 两条口径：
 * 1. 冷解码曲线：取真实曲库内嵌封面原图字节，按 EmbeddedCoverReader 的解码参数
 *    （ImageDecoder + ALLOCATOR_SOFTWARE + targetSampleSize）在 p 路并发下重复解码，
 *    看吞吐饱和点、单张延迟分位与 CPU 效率，同时用主线程 8ms 探针记录 UI 迟到。
 * 2. 端到端曲线：走 MusicCoverLoader.load 真实链路（provider 侧已热、app 内存缓存清空），
 *    比较调用方并发对整库取图耗时与主线程迟到的影响。
 *
 * 报告写到 external files 下的 thumbnail-bench.txt，并逐行打印 THUMB-BENCH 前缀。
 */
@RunWith(AndroidJUnit4::class)
class ThumbnailDecodeBenchmarkTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun `略缩图解码并行度标尺`() {
        val report = StringBuilder()
        val cores = Runtime.getRuntime().availableProcessors()
        val tracks = runBlocking { MusicScanner.scan(context) }
        val listSizePx = listCoverThumbnailSizePx(context.resources.displayMetrics.density)
        report.line("设备 ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} / API ${android.os.Build.VERSION.SDK_INT}")
        report.line("在线核数 $cores，堆上限 ${Runtime.getRuntime().maxMemory() / 1024 / 1024}MB")
        report.line("曲库 ${tracks.size} 首，列表档请求边长 ${listSizePx}px")
        report.line("屏幕 ${context.resources.displayMetrics.widthPixels}x${context.resources.displayMetrics.heightPixels} @ ${context.resources.displayMetrics.density}")

        val artworks = loadArtworkBytes(tracks)
        val decodedSizes = artworks.take(8).mapNotNull { bounds(it) }
        report.line("内嵌封面可读 ${artworks.size} 首" +
            if (decodedSizes.isEmpty()) "" else "，原图尺寸样本 $decodedSizes")
        // 真实封面不足以拉开区分度时用同尺寸合成图补齐
        val samples = buildList {
            addAll(artworks)
            var index = 0
            while (size < SAMPLE_COUNT) {
                add(syntheticArtwork(index++))
            }
        }.take(SAMPLE_COUNT)
        report.line("标尺样本 ${samples.size} 份（真实 ${artworks.size}，合成 ${samples.size - artworks.size}）")
        report.line("每档预热 $WARMUP_ROUNDS 轮，计分 $MEASURE_ROUNDS 轮，档间冷却 ${COOLDOWN_MS}ms")
        report.line("")

        for (sizePx in intArrayOf(listSizePx, SYSTEM_THUMBNAIL_MAX_SIZE_PX)) {
            report.line(if (sizePx == listSizePx) "== 列表档 ${sizePx}px ==" else "== 系统上限档 ${sizePx}px ==")
            report.line("并行 | 总耗时ms | 张/秒 | p50ms | p90ms | p99ms | CPU秒 | 折合核 | UI迟到p95 | UI迟到max | 温度℃")
            repeat(WARMUP_ROUNDS) { runTrial(samples, sizePx, cores) }
            for (parallelism in PARALLELISM_LEVELS) {
                val result = runTrial(samples, sizePx, parallelism)
                report.line(result.row())
                Thread.sleep(COOLDOWN_MS)
            }
            report.line("")
        }

        val text = report.toString()
        outputFile(REPORT_NAME).writeText(text)
        text.lineSequence().forEach { println("THUMB-BENCH $it") }
    }

    @Test
    fun `端到端列表封面加载`() {
        val report = StringBuilder()
        val tracks = runBlocking { MusicScanner.scan(context) }
        val sizePx = listCoverThumbnailSizePx(context.resources.displayMetrics.density)
        report.line("曲目 ${tracks.size} 首，请求边长 ${sizePx}px，每档整库跑一遍")
        // 先整库取一遍，让 provider 侧缩略图落好，后续只测 app 侧并发
        runBlocking {
            val warm = Dispatchers.IO.limitedParallelism(4)
            tracks.chunked(4).forEach { chunk ->
                coroutineScope { chunk.map { track -> async(warm) { runCatching { MusicCoverLoader.load(context, track, sizePx) } } }.awaitAll() }
            }
        }
        report.line("并行 | 整库耗时ms | 张/秒 | p50ms | p90ms | UI迟到p95 | UI迟到max | 未取到")
        for (parallelism in END_TO_END_LEVELS) {
            SystemThumbnailCache.clear()
            val dispatcher = Dispatchers.IO.limitedParallelism(parallelism)
            val probe = UiProbe().also { it.start() }
            val latencies = LongArray(tracks.size)
            var missing = 0
            val start = System.nanoTime()
            runBlocking {
                coroutineScope {
                    tracks.mapIndexed { index, track ->
                        async(dispatcher) {
                            val itemStart = System.nanoTime()
                            val bitmap = runCatching { MusicCoverLoader.load(context, track, sizePx) }.getOrNull()
                            if (bitmap == null) missing++
                            latencies[index] = System.nanoTime() - itemStart
                        }
                    }.awaitAll()
                }
            }
            val wallMs = (System.nanoTime() - start) / 1e6
            probe.stop()
            report.line(
                "$parallelism | ${wallMs.fmt()} | ${(tracks.size / (wallMs / 1000)).fmt()} | " +
                    "${(percentile(latencies, 0.5) / 1e6).fmt()} | ${(percentile(latencies, 0.9) / 1e6).fmt()} | " +
                    "${probe.p95().fmt()} | ${probe.max().fmt()} | $missing",
            )
            Thread.sleep(COOLDOWN_MS)
        }
        val text = report.toString()
        outputFile(END_TO_END_REPORT).writeText(text)
        text.lineSequence().forEach { println("THUMB-E2E $it") }
    }

    @Test
    fun `内嵌冷路径整库解码`() {
        val report = StringBuilder()
        val tracks = runBlocking { MusicScanner.scan(context) }
        val sizePx = listCoverThumbnailSizePx(context.resources.displayMetrics.density)
        // 以非索引形态构造，强制走内嵌封面解码，避开 provider 侧缓存，冷路径可反复测
        val local = tracks.mapIndexed { index, track ->
            track.copy(id = 10_000L + index, audioUri = "file:" + track.path)
        }
        report.line("曲目 ${local.size} 首，请求边长 ${sizePx}px，调用方一次全量发起（等同 Compose 同时起一堆效果）")
        report.line("轮次 | 整库耗时ms | 张/秒 | p50ms | p90ms | p99ms | CPU秒 | 折合核 | UI迟到p95 | 未取到")
        repeat(END_TO_END_REPEATS) { round ->
            SystemThumbnailCache.clear()
            val probe = UiProbe().also { it.start() }
            val latencies = LongArray(local.size)
            var missing = 0
            val cpuStart = processCpuSeconds()
            val start = System.nanoTime()
            runBlocking {
                coroutineScope {
                    local.mapIndexed { index, track ->
                        async(Dispatchers.Default) {
                            val itemStart = System.nanoTime()
                            val bitmap = runCatching { MusicCoverLoader.load(context, track, sizePx) }.getOrNull()
                            if (bitmap == null) missing++
                            latencies[index] = System.nanoTime() - itemStart
                        }
                    }.awaitAll()
                }
            }
            val wallMs = (System.nanoTime() - start) / 1e6
            val cpuSeconds = processCpuSeconds() - cpuStart
            probe.stop()
            report.line(
                "${round + 1} | ${wallMs.fmt()} | ${(local.size / (wallMs / 1000)).fmt()} | " +
                    "${(percentile(latencies, 0.5) / 1e6).fmt()} | ${(percentile(latencies, 0.9) / 1e6).fmt()} | " +
                    "${(percentile(latencies, 0.99) / 1e6).fmt()} | ${cpuSeconds.fmt()} | " +
                    "${(cpuSeconds / (wallMs / 1000)).fmt()} | ${probe.p95().fmt()} | $missing",
            )
            Thread.sleep(COOLDOWN_MS)
        }
        val text = report.toString()
        outputFile(COLD_REPORT).writeText(text)
        text.lineSequence().forEach { println("THUMB-COLD $it") }
    }

    @Test
    fun `内嵌读取串行与并发对照`() {
        val report = StringBuilder()
        val tracks = runBlocking { MusicScanner.scan(context) }
        val sample = tracks.take(24)
        report.line("样本 ${sample.size} 首，每档走 EmbeddedCoverReader.read 原样实现")
        report.line("并行 | 总耗时ms | 张/秒 | 单张均值ms | CPU秒 | 折合核")
        for (parallelism in intArrayOf(1, 2, 4, 8, 16)) {
            val dispatcher = Dispatchers.IO.limitedParallelism(parallelism)
            val sizePx = listCoverThumbnailSizePx(context.resources.displayMetrics.density)
            val cpuStart = processCpuSeconds()
            val start = System.nanoTime()
            runBlocking {
                coroutineScope {
                    sample.map { track ->
                        async(dispatcher) {
                            runCatching { EmbeddedCoverReader.read(context, track.audioUri, track.path, sizePx) }
                        }
                    }.awaitAll()
                }
            }
            val wallMs = (System.nanoTime() - start) / 1e6
            val cpuSeconds = processCpuSeconds() - cpuStart
            report.line(
                "$parallelism | ${wallMs.fmt()} | ${(sample.size / (wallMs / 1000)).fmt()} | " +
                    "${(wallMs / sample.size).fmt()} | ${cpuSeconds.fmt()} | ${(cpuSeconds / (wallMs / 1000)).fmt()}",
            )
            Thread.sleep(COOLDOWN_MS)
        }
        val text = report.toString()
        outputFile("thumbnail-bench-serial.txt").writeText(text)
        text.lineSequence().forEach { println("THUMB-SERIAL $it") }
    }

    @Test
    fun `provider冷路径取图`() {
        // 目录由 adb 预置：每档一份相同内容的 mp3，媒体 id 全新，provider 侧缩略图必冷
        val level = InstrumentationRegistry.getArguments().getString("p") ?: return
        val report = StringBuilder()
        val sizePx = listCoverThumbnailSizePx(context.resources.displayMetrics.density)
        val dir = File("/storage/emulated/0/Music/ThumbBench/p$level")
        val paths = dir.listFiles { file -> file.extension == "mp3" }?.map { it.absolutePath }.orEmpty()
        if (paths.isEmpty()) {
            report.line("缺少样本目录 ${dir.absolutePath}")
            outputFile("thumbnail-bench-provider-${level}.txt").writeText(report.toString())
            return
        }
        val scanned = CountDownLatch(paths.size)
        MediaScannerConnection.scanFile(context, paths.toTypedArray(), null) { _, _ -> scanned.countDown() }
        scanned.await(60, TimeUnit.SECONDS)
        val tracks = awaitTracksByPath(paths, 60_000)
        report.line("闸门并行度 $level，样本 ${paths.size} 首，入库 ${tracks.size} 首")
        report.line("轮次 | 整库耗时ms | 张/秒 | p50ms | p90ms | p99ms | CPU秒 | 折合核 | UI迟到p95 | 未取到")
        repeat(END_TO_END_REPEATS) { round ->
            SystemThumbnailCache.clear()
            val probe = UiProbe().also { it.start() }
            val latencies = LongArray(tracks.size)
            var missing = 0
            val cpuStart = processCpuSeconds()
            val start = System.nanoTime()
            runBlocking {
                coroutineScope {
                    tracks.mapIndexed { index, track ->
                        async(Dispatchers.Default) {
                            val itemStart = System.nanoTime()
                            val bitmap = runCatching { MusicCoverLoader.load(context, track, sizePx) }.getOrNull()
                            if (bitmap == null) missing++
                            latencies[index] = System.nanoTime() - itemStart
                        }
                    }.awaitAll()
                }
            }
            val wallMs = (System.nanoTime() - start) / 1e6
            val cpuSeconds = processCpuSeconds() - cpuStart
            probe.stop()
            report.line(
                "${round + 1} | ${wallMs.fmt()} | ${(tracks.size / (wallMs / 1000)).fmt()} | " +
                    "${(percentile(latencies, 0.5) / 1e6).fmt()} | ${(percentile(latencies, 0.9) / 1e6).fmt()} | " +
                    "${(percentile(latencies, 0.99) / 1e6).fmt()} | ${cpuSeconds.fmt()} | " +
                    "${(cpuSeconds / (wallMs / 1000)).fmt()} | ${probe.p95().fmt()} | $missing",
            )
            Thread.sleep(COOLDOWN_MS)
        }
        val text = report.toString()
        outputFile("thumbnail-bench-provider-$level.txt").writeText(text)
        text.lineSequence().forEach { println("THUMB-PROVIDER $it") }
    }

    // 按路径回查 MediaStore，等扫描结果落库
    @Test
    fun `自解析封面一致性`() {
        val report = StringBuilder()
        val tracks = runBlocking { MusicScanner.scan(context) }
        var same = 0
        var diff = 0
        var onlyMmr = 0
        var onlySelf = 0
        var bothAbsent = 0
        val selfMs = mutableListOf<Long>()
        val mmrMs = mutableListOf<Long>()
        val details = StringBuilder()
        report.line("曲目 ${tracks.size} 首，比对 MediaMetadataRetriever.embeddedPicture 与 ContainerCoverReader.read 的字节数与 CRC32")
        for (track in tracks) {
            val mmrStart = System.nanoTime()
            val platform = runCatching { readByRetriever(track.path) }.getOrNull()
            mmrMs += (System.nanoTime() - mmrStart) / 1_000_000
            val selfStart = System.nanoTime()
            val parsed = runCatching { ContainerCoverReader.read(context, track.path, track.audioUri) }.getOrNull()
            selfMs += (System.nanoTime() - selfStart) / 1_000_000
            when {
                platform == null && parsed == null -> bothAbsent++
                platform == null -> onlySelf++.also { details.line("仅自解析: ${track.path} ${parsed?.size}") }
                parsed == null -> onlyMmr++.also { details.line("仅系统: ${track.path} ${platform.size}") }
                platform.size == parsed.size && crc32(platform) == crc32(parsed) -> same++
                else -> diff++.also {
                    details.line("字节不同: ${track.path} 系统=${platform.size}/${crc32(platform)} 自解析=${parsed.size}/${crc32(parsed)}")
                }
            }
        }
        report.line("一致 $same | 字节不同 $diff | 仅系统有 $onlyMmr | 仅自解析有 $onlySelf | 都无 $bothAbsent")
        report.line("单首均值：自解析 ${selfMs.average().fmt()}ms，系统 ${mmrMs.average().fmt()}ms")
        if (details.isNotEmpty()) {
            report.line()
            report.append(details)
        }
        val text = report.toString()
        outputFile(CONSISTENCY_REPORT).writeText(text)
        text.lineSequence().forEach { println("THUMB-SAME $it") }
    }

    @Test
    fun `自解析冷路径整库`() {
        val report = StringBuilder()
        val tracks = runBlocking { MusicScanner.scan(context) }
        val sizePx = listCoverThumbnailSizePx(context.resources.displayMetrics.density)
        report.line("曲目 ${tracks.size} 首，请求边长 ${sizePx}px，一次全量发起、内部解码闸门限流")
        report.line("轮次 | 落盘缓存 | 整库耗时ms | 张/秒 | p50ms | p90ms | p99ms | CPU秒 | 折合核 | 未取到")
        repeat(3) { round ->
            if (round == 0) {
                ThumbnailDiskCache.clear(context)
            }
            val phase = if (round == 0) "冷" else "热"
            SystemThumbnailCache.clear()
            val latencies = LongArray(tracks.size)
            var missing = 0
            val cpuStart = processCpuSeconds()
            val start = System.nanoTime()
            runBlocking {
                coroutineScope {
                    tracks.mapIndexed { index, track ->
                        async(Dispatchers.Default) {
                            val itemStart = System.nanoTime()
                            val bitmap = runCatching { MusicCoverLoader.load(context, track, sizePx) }.getOrNull()
                            if (bitmap == null) missing++
                            latencies[index] = System.nanoTime() - itemStart
                        }
                    }.awaitAll()
                }
            }
            val wallMs = (System.nanoTime() - start) / 1e6
            val cpuSeconds = processCpuSeconds() - cpuStart
            report.line(
                "${round + 1} | $phase | ${wallMs.fmt()} | ${(tracks.size / (wallMs / 1000)).fmt()} | " +
                    "${(percentile(latencies, 0.5) / 1e6).fmt()} | ${(percentile(latencies, 0.9) / 1e6).fmt()} | " +
                    "${(percentile(latencies, 0.99) / 1e6).fmt()} | ${cpuSeconds.fmt()} | " +
                    "${(cpuSeconds / (wallMs / 1000)).fmt()} | $missing",
            )
            report.line("落盘目录 ${ThumbnailDiskCache.location(context).listFiles()?.size ?: 0} 个文件，" +
                "${(ThumbnailDiskCache.location(context).listFiles()?.sumOf { it.length() } ?: 0L) / 1024} KB")
            Thread.sleep(COOLDOWN_MS)
        }
        val text = report.toString()
        outputFile(SELF_COLD_REPORT).writeText(text)
        text.lineSequence().forEach { println("THUMB-SELF $it") }
    }

    private fun readByRetriever(path: String): ByteArray? {
        val retriever = android.media.MediaMetadataRetriever()
        return try {
            retriever.setDataSource(path)
            retriever.embeddedPicture
        } finally {
            retriever.release()
        }
    }

    private fun crc32(bytes: ByteArray): Long = java.util.zip.CRC32().apply { update(bytes) }.value

    private fun awaitTracksByPath(paths: List<String>, timeoutMs: Long): List<MusicTrack> {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            val found = mutableMapOf<String, MusicTrack>()
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DATA),
                null,
                null,
                null,
            )?.use { cursor ->
                val idIndex = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val dataIndex = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
                while (cursor.moveToNext()) {
                    val data = cursor.getString(dataIndex) ?: continue
                    if (data !in paths) continue
                    val id = cursor.getLong(idIndex)
                    found[data] = MusicTrack(
                        id = id,
                        path = data,
                        audioUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id).toString(),
                        title = File(data).nameWithoutExtension,
                        artist = "",
                        duration = 0L,
                        albumId = 0L,
                    )
                }
            }
            if (found.size >= paths.size) return paths.mapNotNull { found[it] }
            Thread.sleep(300)
        }
        return emptyList()
    }

    @Test
    fun `解码接口对照`() {
        val report = StringBuilder()
        val tracks = runBlocking { MusicScanner.scan(context) }
        val artworks = loadArtworkBytes(tracks).take(24)
        val sizePx = listCoverThumbnailSizePx(context.resources.displayMetrics.density)
        val shapes = artworks.mapNotNull { bounds(it) }.take(6)
        report.line("样本 ${artworks.size} 份，目标 ${sizePx}px，串行执行，每档 3 轮")
        report.line("原图尺寸样本 $shapes")
        report.line("接口 | 单张均值ms | p50ms | p90ms | 单张CPUms | 峰值位图边")
        val variants = listOf<Pair<String, (ByteArray, Int) -> Bitmap?>>(
            "ImageDecoder+targetSampleSize" to ::decodeByImageDecoderSample,
            "ImageDecoder+targetSize" to ::decodeByImageDecoderSize,
            "BitmapFactory+inSampleSize" to ::decodeByBitmapFactorySample,
            "BitmapFactory+1/8再缩放" to ::decodeByBitmapFactoryThenScale,
        )
        for ((name, decode) in variants) {
            // 预热一轮，排除首次类加载与 JIT
            artworks.take(4).forEach { bytes ->
                val warm = runCatching { decode(bytes, sizePx) }.getOrNull()
                if (warm != null) warm.recycle()
            }
            val latencies = LongArray(artworks.size * MEASURE_ROUNDS)
            var peakEdge = 0
            val cpuStart = processCpuSeconds()
            val start = System.nanoTime()
            repeat(MEASURE_ROUNDS) { round ->
                artworks.forEachIndexed { index, bytes ->
                    val itemStart = System.nanoTime()
                    val bitmap = runCatching { decode(bytes, sizePx) }.getOrNull()
                    latencies[round * artworks.size + index] = System.nanoTime() - itemStart
                    if (bitmap != null) {
                        peakEdge = maxOf(peakEdge, max(bitmap.width, bitmap.height))
                        bitmap.recycle()
                    }
                }
            }
            val wallMs = (System.nanoTime() - start) / 1e6
            val cpuMs = (processCpuSeconds() - cpuStart) * 1000 / latencies.size
            report.line(
                "$name | ${(wallMs / latencies.size).fmt()} | ${(percentile(latencies, 0.5) / 1e6).fmt()} | " +
                    "${(percentile(latencies, 0.9) / 1e6).fmt()} | ${cpuMs.fmt()} | $peakEdge",
            )
            Thread.sleep(COOLDOWN_MS)
        }
        val text = report.toString()
        outputFile("thumbnail-bench-api.txt").writeText(text)
        text.lineSequence().forEach { println("THUMB-API $it") }
    }

    private fun decodeByImageDecoderSample(bytes: ByteArray, sizePx: Int): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val sample = max(info.size.width / sizePx, info.size.height / sizePx)
            if (sample > 1) decoder.setTargetSampleSize(sample)
        }

    private fun decodeByImageDecoderSize(bytes: ByteArray, sizePx: Int): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val longest = max(info.size.width, info.size.height)
            if (longest > sizePx) {
                val scale = sizePx.toFloat() / longest
                decoder.setTargetSize(
                    (info.size.width * scale).roundToInt().coerceAtLeast(1),
                    (info.size.height * scale).roundToInt().coerceAtLeast(1),
                )
            }
        }

    private fun decodeByBitmapFactorySample(bytes: ByteArray, sizePx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= sizePx) sample *= 2
        return BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 },
        )
    }

    private fun decodeByBitmapFactoryThenScale(bytes: ByteArray, sizePx: Int): Bitmap? {
        val coarse = BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            BitmapFactory.Options().apply {
                inSampleSize = 8
                inPreferredConfig = Bitmap.Config.ARGB_8888
            },
        ) ?: return null
        val longest = max(coarse.width, coarse.height)
        if (longest <= sizePx) return coarse
        val scale = sizePx.toFloat() / longest
        val scaled = coarse.scale(
            (coarse.width * scale).roundToInt().coerceAtLeast(1),
            (coarse.height * scale).roundToInt().coerceAtLeast(1),
            filter = true,
        )
        if (scaled !== coarse) coarse.recycle()
        return scaled
    }

    @Test
    fun `解码耗时随目标尺寸的变化`() {
        val report = StringBuilder()
        val tracks = runBlocking { MusicScanner.scan(context) }
        val artworks = loadArtworkBytes(tracks).take(24)
        report.line("样本 ${artworks.size} 份，串行，3 轮，ImageDecoder+targetSampleSize")
        report.line("目标px | 单张均值ms | p50ms | p90ms | 峰值位图边")
        for (target in intArrayOf(32, 64, 96, 192, 384, 768)) {
            val latencies = LongArray(artworks.size * MEASURE_ROUNDS)
            var peakEdge = 0
            val start = System.nanoTime()
            repeat(MEASURE_ROUNDS) { round ->
                artworks.forEachIndexed { index, bytes ->
                    val itemStart = System.nanoTime()
                    val bitmap = runCatching { decodeByImageDecoderSample(bytes, target) }.getOrNull()
                    latencies[round * artworks.size + index] = System.nanoTime() - itemStart
                    if (bitmap != null) {
                        peakEdge = maxOf(peakEdge, max(bitmap.width, bitmap.height))
                        bitmap.recycle()
                    }
                }
            }
            val wallMs = (System.nanoTime() - start) / 1e6
            report.line(
                "$target | ${(wallMs / latencies.size).fmt()} | ${(percentile(latencies, 0.5) / 1e6).fmt()} | " +
                    "${(percentile(latencies, 0.9) / 1e6).fmt()} | $peakEdge",
            )
            Thread.sleep(COOLDOWN_MS)
        }
        val text = report.toString()
        outputFile("thumbnail-bench-scale.txt").writeText(text)
        text.lineSequence().forEach { println("THUMB-SCALE $it") }
    }

    // ---- 标尺实现 ----

    private inner class TrialResult(
        val parallelism: Int,
        val wallMs: Double,
        val perSecond: Double,
        val p50: Double,
        val p90: Double,
        val p99: Double,
        val cpuSeconds: Double,
        val uiP95: Long,
        val uiMax: Long,
        val temperature: Int?,
    ) {
        fun row(): String {
            val cores = cpuSeconds / (wallMs / 1000)
            return "$parallelism | ${wallMs.fmt()} | ${perSecond.fmt()} | ${p50.fmt()} | ${p90.fmt()} | ${p99.fmt()} | " +
                "${cpuSeconds.fmt()} | ${cores.fmt()} | $uiP95 | $uiMax | ${temperature ?: "-"}"
        }
    }

    private fun runTrial(samples: List<ByteArray>, sizePx: Int, parallelism: Int): TrialResult {
        val dispatcher = Dispatchers.IO.limitedParallelism(parallelism)
        val probe = UiProbe().also { it.start() }
        val latencies = LongArray(samples.size * MEASURE_ROUNDS)
        val cpuStart = processCpuSeconds()
        val wallStart = System.nanoTime()
        runBlocking {
            repeat(MEASURE_ROUNDS) { round ->
                // 每轮换顺序，抵消样本顺序带来的缓存与调度偏好
                val order = samples.indices.shuffled(Random(round * 31 + parallelism))
                coroutineScope {
                    order.mapIndexed { slot, index ->
                        async(dispatcher) {
                            val itemStart = System.nanoTime()
                            decodeOne(samples[index], sizePx)
                            latencies[round * samples.size + slot] = System.nanoTime() - itemStart
                        }
                    }.awaitAll()
                }
            }
        }
        val wallMs = (System.nanoTime() - wallStart) / 1e6
        val cpuSeconds = processCpuSeconds() - cpuStart
        probe.stop()
        return TrialResult(
            parallelism = parallelism,
            wallMs = wallMs,
            perSecond = latencies.size / (wallMs / 1000),
            p50 = percentile(latencies, 0.5) / 1e6,
            p90 = percentile(latencies, 0.9) / 1e6,
            p99 = percentile(latencies, 0.99) / 1e6,
            cpuSeconds = cpuSeconds,
            uiP95 = probe.p95(),
            uiMax = probe.max(),
            temperature = temperatureCelsius(),
        )
    }

    // 与 EmbeddedCoverReader.decode 同参数，保证测的是产品口径
    private fun decodeOne(bytes: ByteArray, sizePx: Int) {
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val sample = max(info.size.width / sizePx, info.size.height / sizePx)
            if (sample > 1) decoder.setTargetSampleSize(sample)
        }
        bitmap.recycle()
    }

    private fun loadArtworkBytes(tracks: List<MusicTrack>): List<ByteArray> = runBlocking {
        val dispatcher = Dispatchers.IO.limitedParallelism(4)
        coroutineScope {
            tracks.map { track ->
                async(dispatcher) {
                    runCatching {
                        EmbeddedCoverReader.readRawBytes(context, track.audioUri, track.path)
                    }.getOrNull()
                }
            }.awaitAll()
        }.filterNotNull()
    }

    private fun bounds(bytes: ByteArray): String? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outWidth <= 0) return null
        return "${options.outWidth}x${options.outHeight}/${bytes.size / 1024}KB"
    }

    // 合成封面：与真实内嵌图同档尺寸，用于真实样本不足时补齐
    private fun syntheticArtwork(seed: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(ARTWORK_EDGE, ARTWORK_EDGE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val hue = (seed * 47) % 360
        val colors = intArrayOf(
            Color.HSVToColor(floatArrayOf(hue.toFloat(), 0.75f, 0.9f)),
            Color.HSVToColor(floatArrayOf(((hue + 140) % 360).toFloat(), 0.65f, 0.55f)),
            Color.HSVToColor(floatArrayOf(((hue + 260) % 360).toFloat(), 0.5f, 0.75f)),
        )
        canvas.drawPaint(Paint().apply {
            shader = LinearGradient(
                0f, 0f, ARTWORK_EDGE.toFloat(), ARTWORK_EDGE.toFloat(),
                colors, null, Shader.TileMode.CLAMP,
            )
        })
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        repeat(24) { step ->
            val radius = 30f + (step * 13) % 180
            canvas.drawCircle(
                ((step * 97 + seed * 53) % ARTWORK_EDGE).toFloat(),
                ((step * 61 + seed * 89) % ARTWORK_EDGE).toFloat(),
                radius,
                paint.apply { alpha = 40 + (step * 9) % 90 },
            )
        }
        return ByteArrayOutputStream().use { stream ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 92, stream)
            bitmap.recycle()
            stream.toByteArray()
        }
    }

    // ---- 主线程探针 ----

    /** 主线程按 8ms 定时回调，记录迟到量，作为 UI 是否被解码抢 CPU 的代理指标 */
    private inner class UiProbe {
        private val handler = Handler(Looper.getMainLooper())
        private val lateness = ArrayList<Long>(4096)
        private val lock = Any()
        @Volatile private var running = true

        fun start() {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                var next = SystemClock.uptimeMillis()
                val runnable = object : Runnable {
                    override fun run() {
                        if (!running) return
                        val now = SystemClock.uptimeMillis()
                        synchronized(lock) { lateness.add(now - next) }
                        next += PROBE_INTERVAL_MS
                        handler.postDelayed(this, max(0L, next - now))
                    }
                }
                handler.post(runnable)
            }
        }

        fun stop() {
            running = false
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        }

        fun p95(): Long = snapshotPercentile(0.95)
        fun max(): Long = snapshotPercentile(1.0)

        private fun snapshotPercentile(ratio: Double): Long {
            val values = synchronized(lock) { lateness.toLongArray() }
            return if (values.isEmpty()) -1 else percentile(values, ratio)
        }
    }

    // ---- 通用工具 ----

    private fun percentile(values: LongArray, ratio: Double): Long {
        if (values.isEmpty()) return -1
        val sorted = values.clone()
        sorted.sort()
        val index = ((sorted.size - 1) * ratio).toInt().coerceIn(0, sorted.size - 1)
        return sorted[index]
    }

    private fun Double.fmt(): String = String.format(Locale.US, "%.1f", this)

    private fun Long.fmt(): String = toString()

    private fun processCpuSeconds(): Double {
        val stat = File("/proc/self/stat").readText()
        // 进程名可能含空格，跳过最后一个右括号再切字段
        val fields = stat.substring(stat.lastIndexOf(')') + 2).split(' ')
        val userTicks = fields[11].toLong()
        val systemTicks = fields[12].toLong()
        return (userTicks + systemTicks) / 100.0
    }

    private fun temperatureCelsius(): Int? = runCatching {
        File("/sys/class/thermal/thermal_zone0/temp").readText().trim().toInt() / 1000
    }.getOrNull()

    private fun outputFile(name: String): File =
        File(context.getExternalFilesDir(null), name).also { it.parentFile?.mkdirs() }

    private fun StringBuilder.line(text: String = "") {
        append(text).append('\n')
    }

    private companion object {
        const val SAMPLE_COUNT = 48
        const val WARMUP_ROUNDS = 1
        const val MEASURE_ROUNDS = 3
        const val COOLDOWN_MS = 1200L
        const val PROBE_INTERVAL_MS = 8L
        const val ARTWORK_EDGE = 800
        const val REPORT_NAME = "thumbnail-bench.txt"
        const val END_TO_END_REPORT = "thumbnail-bench-e2e.txt"
        const val COLD_REPORT = "thumbnail-bench-cold.txt"
        const val CONSISTENCY_REPORT = "thumbnail-bench-same.txt"
        const val SELF_COLD_REPORT = "thumbnail-bench-self.txt"
        // 端点含 12，确认超过核数后是否反倒变差
        val PARALLELISM_LEVELS = intArrayOf(1, 2, 3, 4, 5, 6, 8, 12)
        val END_TO_END_LEVELS = intArrayOf(1, 2, 4, 6, 8, 16, 64)
        const val END_TO_END_REPEATS = 4
    }
}