package com.yichao.evilgodxu.data.music.analysis

import android.media.MediaExtractor
import android.media.MediaFormat
import android.annotation.SuppressLint
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.log.CrashLogManager
import com.yichao.evilgodxu.utils.ignoreFailure
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

// 全曲时频分析：整首解码为 PCM，逐窗做 FFT
//
// 解码与解码核选择在 PcmDecode 里，与响度分析共用；本类只管切片、变换与归一化
// 计算摊到多核，输出与串行逐位一致
@SuppressLint("UnsafeOptInUsageError")
internal object SpectrogramDecoder {

    // 2048 点 FFT，半窗跳步保 50% 重叠；半谱 1025 桶由原生核在内部还原
    private const val FFT_SIZE = 2048
    private const val HOP_SIZE = FFT_SIZE / 2
    // 输出行数 512：对数频率轴把低频压扁、高频拉伸，再密也画不满一像素
    // 取 512 后单行约一格 43Hz，屏幕与导出图都看不出差别
    private const val FREQ_ROWS = 512
    // 列数上限 2048：触顶即相邻两列等权归并、跨度翻倍，内存封顶且列与时间保持等距
    private const val MAX_COLUMNS = 2048
    // 进度分 50 档回调，避免逐缓冲重组
    private const val PROGRESS_STEPS = 50
    private const val MICROS_PER_SECOND = 1_000_000L
    // 解码可领先变换 32 个整窗，也是窗口缓冲池容量
    private const val WINDOW_POOL_SIZE = 32
    // 变换线程上限 8，更高核数收益递减
    private const val MAX_ANALYSIS_WORKERS = 8
    // 暂存块 128KB：攒粗块把每次调用的定长开销摊薄
    private const val STAGING_BYTES = 128 * 1024

    // 变换线程取核数减一，单核退化为 1
    private val analysisWorkerCount: Int =
        (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, MAX_ANALYSIS_WORKERS)

    // 整首分析，进度按已解码时长；无有效帧返回 null
    suspend fun decode(
        track: MusicTrack,
        onProgress: (Float) -> Unit = {},
    ): Spectrogram? {
        val extractor = MediaExtractor()
        return try {
            // 平台没有 AIFF 提取器：跳过提取器直接走自实现容器解码，探测结果复用给解码侧
            val standalone = PcmDecode.probeStandalone(track.path)
            if (standalone != PcmDecode.StandaloneKind.NONE) {
                return decodeStandalone(track, onProgress, standalone)
            }
            extractor.setDataSource(track.path)
            var trackIndex = -1
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    break
                }
            }
            // 容器认不出音轨：只有 Ogg FLAC 能自己解，采样率与时长由解码侧报上来
            if (trackIndex < 0) return decodeStandalone(track, onProgress)
            val mediaFormat = extractor.getTrackFormat(trackIndex)
            extractor.selectTrack(trackIndex)
            val mime = mediaFormat.getString(MediaFormat.KEY_MIME) ?: return null
            val sampleRate = mediaFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE, 0)
            val channels = mediaFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 0)
            if (sampleRate <= 0 || channels <= 0) return null

            // 时长优先取容器，曲目时长兜底，仅作进度分母
            val containerDurationUs = mediaFormat.getLong(MediaFormat.KEY_DURATION, 0L)
            val durationUs =
                if (containerDurationUs > 0L) containerDurationUs else track.duration * 1000L
            analyse(sampleRate, durationUs, onProgress) { sink ->
                // 无可用解码器时不产出窗口，收集器自然交回 null
                // 频谱只要单声道，让 Opus 解码核直接降混
                PcmDecode.drain(extractor, mediaFormat, mime, track.path, sink, mono = true)
            }
        } catch (e: CancellationException) {
            // 协程取消属正常流程，不记日志直接抛出
            throw e
        } catch (e: Exception) {
            CrashLogManager.logException("SpectrogramDecoder", "频谱图解码失败", e)
            null
        } finally {
            ignoreFailure { extractor.release() }
        }
    }

    // 容器取不到音轨的兜底：采样率由投递口首帧报回，时长退回曲库值
    private suspend fun decodeStandalone(
        track: MusicTrack,
        onProgress: (Float) -> Unit,
        knownKind: PcmDecode.StandaloneKind? = null,
    ): Spectrogram? = try {
        analyse(0, track.duration * 1000L, onProgress) { sink ->
            PcmDecode.drainStandalone(track.path, sink, knownKind)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        CrashLogManager.logException("SpectrogramDecoder", "频谱图解码失败", e)
        null
    }

    // 切片、变换、归一化的整条流水线；feed 只负责往投递口里送 PCM
    private suspend fun analyse(
        initialSampleRate: Int,
        durationUs: Long,
        onProgress: (Float) -> Unit,
        feed: suspend (PcmTarget) -> Unit,
    ): Spectrogram? = coroutineScope {
        // 窗口池空即形成背压，解码不会无限领先堆积内存
        val freeWindows = Channel<FloatArray>(WINDOW_POOL_SIZE)
        repeat(WINDOW_POOL_SIZE) { freeWindows.trySend(FloatArray(FFT_SIZE)) }
        val windows = Channel<IndexedWindow>(WINDOW_POOL_SIZE)
        val collector = FrameCollector()
        // 行缓冲用完归还池子：每窗 2KB 的 copyOf 会在整曲上留下上万次短命分配
        val rowPool = RowPool()
        val orderer = FrameOrderer { frame ->
            collector.store(frame)
            rowPool.release(frame)
        }
        val slicer = WindowSlicer(freeWindows, nativeDownmix = true)
        // 切片、进度与规格收在投递口
        val sink = PcmSink(
            slicer = slicer,
            windows = windows,
            durationUs = durationUs,
            initialSampleRate = initialSampleRate,
            onProgress = onProgress,
        )

        val workers = List(analysisWorkerCount) {
            launch { analyseWindows(windows, orderer, freeWindows, rowPool) }
        }
        launch {
            try {
                feed(sink)
            } finally {
                // 关闭窗口通道即通知变换线程收工
                windows.close()
            }
        }
        // 等变换线程退出即等解码收尾，异常会取消本作用域
        workers.joinAll()
        collector.build(sink.sampleRate, analysisWorkerCount)
    }

    // 投递口：交 PCM、推进度，采样率跟解码器
    private class PcmSink(
        private val slicer: WindowSlicer,
        private val windows: SendChannel<IndexedWindow>,
        private val durationUs: Long,
        initialSampleRate: Int,
        private val onProgress: (Float) -> Unit,
    ) : PcmTarget {

        // 归一化要用最终采样率，中途改采样率时以最后一次为准
        var sampleRate: Int = initialSampleRate
            private set

        private var elapsedUs = 0L
        private var progressStep = -1

        override fun onSampleRate(rate: Int) {
            sampleRate = rate
        }

        // 按时间而非采样数计比例，中途改采样率时比例不跳变
        override suspend fun accept(
            buffer: ByteBuffer,
            offset: Int,
            size: Int,
            channels: Int,
            encoding: Int,
        ) {
            val frames = slicer.feedBuffer(buffer, offset, size, channels, encoding, windows)
            if (frames <= 0L) return
            elapsedUs += frames * MICROS_PER_SECOND / sampleRate
            val total = durationUs.coerceAtLeast(1L)
            val step = (elapsedUs * PROGRESS_STEPS / total).toInt()
            if (step == progressStep) return
            progressStep = step
            onProgress((elapsedUs.toDouble() / total).coerceIn(0.0, 1.0).toFloat())
        }

        // 收尾清仓，否则丢掉暂存块末尾不足一块的采样
        override suspend fun flush() {
            slicer.flush(windows)
        }
    }

    // 逐窗独立变换，按序号交重排器后归还缓冲；缓冲各自持有
    private suspend fun analyseWindows(
        windows: ReceiveChannel<IndexedWindow>,
        orderer: FrameOrderer,
        freeWindows: SendChannel<FloatArray>,
        rowPool: RowPool,
    ) {
        val worker = AnalysisWorker()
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

    // 输出行缓冲池：重排器定稿一窗即归还，避免逐窗分配 512 个 float
    internal class RowPool(private val maxSize: Int = 64) {
        private val lock = Any()
        private val free = ArrayDeque<FloatArray>()

        fun acquire(): FloatArray = synchronized(lock) {
            if (free.isEmpty()) FloatArray(FREQ_ROWS) else free.removeLast()
        }

        fun release(row: FloatArray) {
            synchronized(lock) {
                if (free.size < maxSize) free.addLast(row)
            }
        }
    }

    // 待变换整窗与序号，模块内可见供单测
    internal class IndexedWindow(val index: Long, val samples: FloatArray)

    // 逐窗切片：按字节攒暂存块，再整段解交织成单声道
    // 攒粗块是为抵过调度开销；转换刻意单线程——把暂存块切成 7 份并行，
    // 真机实测反而慢 2.5 倍（各片扫同一块内存撞缓存行，且最慢的一片决定整体）
    // 入窗仍按序，模块内可见供单测
    internal class WindowSlicer(
        private val freeWindows: ReceiveChannel<FloatArray>,
        // 生产链路走原生降混；JVM 单测没有 so，默认保留纯 Kotlin 实现作对照
        private val nativeDownmix: Boolean = false,
    ) {

        private val pending = FloatArray(FFT_SIZE)
        private var filled = 0
        private var index = 0L
        private val staging = ByteArray(STAGING_BYTES)
        private var stagedBytes = 0
        private var stagedChannels = 0
        private var stagedEncoding = PcmFormat.ENCODING_16BIT
        // 解交织的中转，按块最大帧数扩容后复用；逐块分配会把 GC 压力压在解码线程上
        private var mono = FloatArray(0)
        // 浮点块批量取出的中转，长度按块内样本数扩容
        private var interleaved = FloatArray(0)

        // 消费解码缓冲并返回帧数，换格式即清仓
        suspend fun feedBuffer(
            buffer: ByteBuffer,
            offset: Int,
            size: Int,
            channels: Int,
            encoding: Int,
            windows: SendChannel<IndexedWindow>,
        ): Long {
            val bytesPerSample = PcmFormat.bytesPerSample(encoding)
            val frameBytes = (channels * bytesPerSample).coerceAtLeast(1)
            val frameCount = size / frameBytes
            if (frameCount <= 0) return 0L
            if (stagedBytes > 0 && (stagedChannels != channels || stagedEncoding != encoding)) {
                flush(windows)
            }
            stagedChannels = channels
            stagedEncoding = encoding
            val view = buffer.duplicate()
            view.position(offset)
            view.limit(offset + size)
            val capacityFrames = staging.size / frameBytes
            var cursor = offset
            var remaining = frameCount
            while (remaining > 0) {
                val take = minOf(remaining, capacityFrames - stagedBytes / frameBytes)
                val byteCount = take * frameBytes
                view.position(cursor)
                view.get(staging, stagedBytes, byteCount)
                cursor += byteCount
                stagedBytes += byteCount
                remaining -= take
                if (stagedBytes == capacityFrames * frameBytes) flush(windows)
            }
            return frameCount.toLong()
        }

        // 清仓：整段解交织后按跳步切窗
        suspend fun flush(windows: SendChannel<IndexedWindow>) {
            val channels = stagedChannels
            val encoding = stagedEncoding
            val frameBytes = (channels * PcmFormat.bytesPerSample(encoding)).coerceAtLeast(1)
            val frames = stagedBytes / frameBytes
            if (frames <= 0) {
                stagedBytes = 0
                return
            }
            if (mono.size < frames) mono = FloatArray(frames)
            if (nativeDownmix) {
                NativeSpectrum.downmix(staging, stagedBytes, frames, channels, encoding, mono)
            } else {
                downmix(frames, channels, encoding)
            }
            var index = 0
            while (index < frames) {
                pending[filled++] = mono[index++]
                if (filled == FFT_SIZE) emitWindow(windows)
            }
            stagedBytes = 0
        }

        // 解交织成单声道浮点
        // 16bit 与浮点是绝对主流，按字节下标直接读，省掉逐样本走 ByteBuffer 的类型分支；
        // 算式与 PcmFormat.read 逐位一致，其余编码仍走通用读法
        private fun downmix(frames: Int, channels: Int, encoding: Int) {
            when (encoding) {
                PcmFormat.ENCODING_16BIT -> {
                    var offset = 0
                    for (i in 0 until frames) {
                        var acc = 0f
                        for (c in 0 until channels) {
                            val low = staging[offset].toInt() and 0xFF
                            val high = staging[offset + 1].toInt() shl 8
                            acc += (low or high).toShort().toFloat() / 32768f
                            offset += 2
                        }
                        mono[i] = acc / channels
                    }
                }

                PcmFormat.ENCODING_FLOAT -> {
                    // 整块批量取成 float 再降混：逐字节拼 float 的把戏要把 11M 个样本
                    // 摊进解释执行的双层循环，120 秒立体声实测要 390 ms
                    val samples = frames * channels
                    if (interleaved.size < samples) interleaved = FloatArray(samples)
                    ByteBuffer.wrap(staging, 0, stagedBytes)
                        .order(ByteOrder.LITTLE_ENDIAN)
                        .asFloatBuffer()
                        .get(interleaved, 0, samples)
                    var index = 0
                    for (i in 0 until frames) {
                        var acc = 0f
                        for (c in 0 until channels) {
                            acc += interleaved[index++]
                        }
                        mono[i] = acc / channels
                    }
                }

                else -> {
                    val view = ByteBuffer.wrap(staging).order(ByteOrder.LITTLE_ENDIAN)
                    val bytesPerSample = PcmFormat.bytesPerSample(encoding)
                    var cursor = 0
                    for (i in 0 until frames) {
                        var acc = 0f
                        for (c in 0 until channels) {
                            acc += PcmFormat.read(view, cursor, encoding)
                            cursor += bytesPerSample
                        }
                        mono[i] = acc / channels
                    }
                }
            }
        }

        // 整窗就绪：先拷贝后滑动，与逐样本直入同一次序
        private suspend fun emitWindow(windows: SendChannel<IndexedWindow>) {
            val window = freeWindows.receive()
            System.arraycopy(pending, 0, window, 0, FFT_SIZE)
            windows.send(IndexedWindow(index++, window))
            System.arraycopy(pending, HOP_SIZE, pending, 0, FFT_SIZE - HOP_SIZE)
            filled = FFT_SIZE - HOP_SIZE
        }
    }

    // 变换单元：一窗样本变各频带平均功率
    // 每线程一份原生句柄；模块内可见供真机基准直接驱动
    internal class AnalysisWorker : AutoCloseable {

        private val window = Fft.hannWindow(FFT_SIZE)
        private val handle = NativeSpectrum.create(window)
        private val rowPower = FloatArray(FREQ_ROWS)

        init {
            check(handle != 0L) { "频谱变换句柄创建失败" }
        }

        // 加窗、变换与分带都在 native，输出就地写入调用方给的行缓冲
        fun analyse(samples: FloatArray, out: FloatArray) {
            NativeSpectrum.analyse(handle, samples, out)
        }

        // 兼容旧调用：自带一块行缓冲返回
        fun analyse(samples: FloatArray): FloatArray {
            NativeSpectrum.analyse(handle, samples, rowPower)
            return rowPower.copyOf()
        }

        override fun close() = NativeSpectrum.destroy(handle)
    }

    // 逐列累积与归一化，只由重排器单点调用
    // 模块内可见供基准与单测直接驱动
    internal class FrameCollector(
        // 归一化放 native：最多 2048 列 × 512 行的查表插值若在 Kotlin 里跑要充分展开；
        // 单测在 JVM 上没有 so，可注入纯 Kotlin 实现
        private val normalise: (
            power: FloatArray,
            powerOffset: Int,
            columns: Int,
            peak: Float,
            out: ByteArray,
            outOffset: Int,
        ) -> Unit = { power, powerOffset, columns, peak, out, outOffset ->
            NativeSpectrum.normalise(power, powerOffset, columns, peak, out, outOffset)
        },
        // 累积放 native：512 行循环若在重排锁内跑，解释执行要 150 µs/窗；
        // 单测在 JVM 上没有 so，可注入纯 Kotlin 实现
        private val accumulate: (pending: FloatArray, frame: FloatArray, scale: Float) -> Unit =
            { pending, frame, scale -> NativeSpectrum.accumulate(pending, frame, scale) },
    ) {

        // 已定稿的列平铺存放：第 c 列占 [c*FREQ_ROWS, (c+1)*FREQ_ROWS)，每列覆盖 blockFrames 个整窗
        private var columns = FloatArray(0)
        private var columnCount = 0
        // 正在累积的列及其已并入的窗数
        private val pending = FloatArray(FREQ_ROWS)
        private var pendingFrames = 0
        // 每列覆盖的窗数：列数触顶时整体翻倍，保证列与时间始终等距
        private var blockFrames = 1

        // 收帧：增量平均进当前列，攒满一列即定稿；列数触顶时整体归并
        // 累积在 native 里做：512 行循环若在重排锁内跑，解释执行要 150 µs/窗
        fun store(frame: FloatArray) {
            accumulate(pending, frame, 1f / (pendingFrames + 1))
            pendingFrames++
            if (pendingFrames < blockFrames) return
            appendPendingColumn()
            pending.fill(0f)
            pendingFrames = 0
            if (columnCount >= MAX_COLUMNS) compact()
        }

        private fun appendPendingColumn() {
            val needed = (columnCount + 1) * FREQ_ROWS
            if (columns.size < needed) {
                var next = if (columns.isEmpty()) FREQ_ROWS * 64 else columns.size * 2
                if (next < needed) next = needed
                columns = columns.copyOf(next)
            }
            pending.copyInto(columns, columnCount * FREQ_ROWS)
            columnCount++
        }

        // 相邻两列等权归并、跨度翻倍：所有列同步变化，时间轴仍按列等距
        // 进行中的 pending 保留已并入的窗数，继续向新跨度累积
        private fun compact() {
            var write = 0
            var read = 0
            while (read + 1 < columnCount) {
                val dst = write * FREQ_ROWS
                val a = read * FREQ_ROWS
                val b = (read + 1) * FREQ_ROWS
                for (row in 0 until FREQ_ROWS) {
                    columns[dst + row] = (columns[a + row] + columns[b + row]) * 0.5f
                }
                write++
                read += 2
            }
            // 上限是偶数，正常不会留下单列；真留下也原样保留
            if (read < columnCount) {
                if (write != read) {
                    columns.copyInto(
                        columns,
                        write * FREQ_ROWS,
                        read * FREQ_ROWS,
                        (read + 1) * FREQ_ROWS,
                    )
                }
                write++
            }
            columnCount = write
            blockFrames *= 2
        }

        // 全局峰值为 0dB，映射到 0..255，无帧返回 null
        suspend fun build(sampleRate: Int, parts: Int): Spectrogram? {
            // 末尾不足一列也保留：只影响图的最右端，前面各列仍等距
            if (pendingFrames > 0) appendPendingColumn()
            if (columnCount == 0) return null
            var peak = 0f
            for (index in 0 until columnCount * FREQ_ROWS) {
                val power = columns[index]
                if (power > peak) peak = power
            }
            if (peak <= 0f) return null
            val values = ByteArray(columnCount * FREQ_ROWS)
            coroutineScope {
                val split = parts.coerceIn(1, columnCount)
                (0 until split).map { part ->
                    async {
                        val from = columnCount * part / split
                        val to = columnCount * (part + 1) / split
                        normalise(columns, from * FREQ_ROWS, to - from, peak, values, from * FREQ_ROWS)
                    }
                }.awaitAll()
            }
            return Spectrogram(
                values = values,
                columns = columnCount,
                rows = FREQ_ROWS,
                sampleRate = sampleRate,
            )
        }
    }
}
