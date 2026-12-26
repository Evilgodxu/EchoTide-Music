package com.yichao.evilgodxu.core.audio.analysis

import com.yichao.evilgodxu.core.audio.automix.AutoMixSegmentAnalyzer
import com.yichao.evilgodxu.core.audio.automix.MixProfileStore
import com.yichao.evilgodxu.core.audio.automix.MixSegmentDecoder
import com.yichao.evilgodxu.core.audio.engine.TimelineEntry
import com.yichao.evilgodxu.core.audio.engine.TrackOpener
import com.yichao.evilgodxu.core.common.CrashLogManager
import com.yichao.evilgodxu.core.model.BatchTaskStage
import com.yichao.evilgodxu.core.model.BatchTaskState
import com.yichao.evilgodxu.core.model.MusicTrack
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

/** 批量混音画像分析进度：done 为已结束曲数，title 为即将处理的曲名 */
data class MixProfileBatchProgress(val done: Int, val total: Int, val title: String)

/** 批量结果：失败含解码失败与写入失败 */
data class MixProfileBatchSummary(val total: Int, val failed: Int) {
    val succeeded: Int get() = total - failed
}

/**
 * 曲库混音画像批量预分析：逐首解码头 48s 与尾 45s 片段，持久化节拍、调性、响度与人声锚点，
 * 播放侧自动混音与「按自动混音优化顺序」直接复用，不再现算。
 */
object MixProfileBatch {

    /** 可分析的曲目：没有本地路径就解不了码，同一首只算一遍 */
    fun targets(tracks: List<MusicTrack>): List<MusicTrack> =
        tracks.filter { it.path.isNotBlank() }.distinctBy { it.id }

    /** 跳过已有完整画像（头尾两段齐全）的曲目 */
    fun uncomputed(store: MixProfileStore, tracks: List<MusicTrack>): List<MusicTrack> =
        tracks.filterNot { store.isComplete(it) }

    // 分析属于 CPU 密集任务，并发低于增益重算，留给前台播放与界面响应
    private const val MAX_BATCH_WORKERS = 3

    private fun workerCount(trackCount: Int): Int =
        (Runtime.getRuntime().availableProcessors() / 2)
            .coerceIn(1, MAX_BATCH_WORKERS)
            .coerceAtMost(trackCount)

    /** 有限并发逐首分析；单首失败只计数，不中断整批 */
    suspend fun run(
        opener: TrackOpener,
        store: MixProfileStore,
        tracks: List<MusicTrack>,
        onProgress: (MixProfileBatchProgress) -> Unit,
    ): MixProfileBatchSummary {
        if (tracks.isEmpty()) return MixProfileBatchSummary(0, 0)
        val workers = workerCount(tracks.size)
        val next = AtomicInteger(0)
        val completed = AtomicInteger(0)
        val failed = AtomicInteger(0)
        coroutineScope {
            List(workers) {
                launch(Dispatchers.IO) {
                    while (true) {
                        val index = next.getAndIncrement()
                        if (index >= tracks.size) return@launch
                        val track = tracks[index]
                        onProgress(MixProfileBatchProgress(completed.get(), tracks.size, track.title))
                        if (!analyzeTrack(opener, store, track)) failed.incrementAndGet()
                        completed.incrementAndGet()
                    }
                }
            }.joinAll()
        }
        return MixProfileBatchSummary(tracks.size, failed.get())
    }

    private suspend fun analyzeTrack(opener: TrackOpener, store: MixProfileStore, track: MusicTrack): Boolean {
        val entry = TimelineEntry(mediaId = track.id.toString(), sourceKey = track.audioUri)
        val head = MixSegmentDecoder.decode(opener, entry, 0L, MixSegmentDecoder.HEAD_WINDOW_US) ?: return false
        val durationUs = head.trackDurationUs.takeIf { it > 0L } ?: return false
        val headFeatures = AutoMixSegmentAnalyzer.analyze(head.mono, head.sampleRate, head.startUs, head.side)
        val tailStartUs = (durationUs - MixSegmentDecoder.TAIL_WINDOW_US).coerceAtLeast(0L)
        val tail = MixSegmentDecoder.decode(opener, entry, tailStartUs, MixSegmentDecoder.TAIL_WINDOW_US)
        val tailFeatures = tail?.let {
            AutoMixSegmentAnalyzer.analyze(it.mono, it.sampleRate, it.startUs, it.side)
        }
        store.saveFragment(
            track,
            durationUs,
            sampleRate = head.sampleRate,
            channelCount = head.channelCount,
            head = headFeatures,
            tail = tailFeatures,
        )
        return tailFeatures != null
    }
}

/**
 * 混音画像批量预分析的进程级持有者：任务跑在应用作用域，
 * 收起对话框或离开设置页都不中断，回来还能接着看进度。
 */
class MixProfileBatchController constructor(
    private val scope: CoroutineScope,
    private val opener: TrackOpener,
    private val store: MixProfileStore,
    private val libraryTracks: () -> List<MusicTrack>,
) {

    private val _state = MutableStateFlow(BatchTaskState())
    val state: StateFlow<BatchTaskState> = _state.asStateFlow()

    private var job: Job? = null

    /** 打开对话框先停在确认：给出可分析曲目数，避免误触 */
    fun open() {
        if (job?.isActive == true) {
            _state.update { it.copy(visible = true) }
            return
        }
        _state.value = BatchTaskState(
            visible = true,
            stage = BatchTaskStage.CONFIRM,
            total = MixProfileBatch.targets(libraryTracks()).size,
        )
    }

    /** 确认阶段切换是否跳过已有画像的曲目 */
    fun toggleSkipComputed() {
        if (_state.value.stage != BatchTaskStage.CONFIRM) return
        _state.update { it.copy(skipComputed = !it.skipComputed) }
    }

    fun start() {
        if (job?.isActive == true) return
        val candidates = MixProfileBatch.targets(libraryTracks())
        if (candidates.isEmpty()) {
            _state.update { it.copy(total = 0) }
            return
        }
        val skipComputed = _state.value.skipComputed
        _state.value = BatchTaskState(
            visible = true,
            stage = BatchTaskStage.RUNNING,
            total = candidates.size,
            skipComputed = skipComputed,
            filtering = skipComputed,
        )
        job = scope.launch {
            try {
                val tracks = if (skipComputed) {
                    val remaining = MixProfileBatch.uncomputed(store, candidates)
                    _state.update { it.copy(total = remaining.size, filtering = false) }
                    remaining
                } else {
                    candidates
                }
                if (tracks.isEmpty()) {
                    _state.update {
                        it.copy(
                            stage = BatchTaskStage.FINISHED,
                            total = 0,
                            done = 0,
                            failed = 0,
                            currentTitle = "",
                            filtering = false,
                        )
                    }
                    return@launch
                }
                val summary = MixProfileBatch.run(opener, store, tracks) { progress ->
                    _state.update {
                        it.copy(
                            stage = BatchTaskStage.RUNNING,
                            total = progress.total,
                            done = progress.done,
                            currentTitle = progress.title,
                        )
                    }
                }
                _state.update {
                    it.copy(
                        stage = BatchTaskStage.FINISHED,
                        done = summary.total,
                        failed = summary.failed,
                        currentTitle = "",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogManager.logException("MixProfileBatchController", "混音画像批量分析失败", e)
                // 中断时剩余的曲目都没处理，一并计入失败，避免报成全部成功
                _state.update {
                    it.copy(
                        stage = BatchTaskStage.FINISHED,
                        failed = it.failed + (it.total - it.done).coerceAtLeast(0),
                        done = it.total,
                        currentTitle = "",
                        filtering = false,
                    )
                }
            }
        }
    }

    /** 收起对话框：处理中只隐藏，否则等于放弃这次结果 */
    fun dismiss() {
        if (job?.isActive == true) {
            _state.update { it.copy(visible = false) }
        } else {
            _state.value = BatchTaskState()
        }
    }
}