package com.yichao.evilgodxu.core.data.analysis

import android.content.Context
import com.yichao.evilgodxu.core.audio.analysis.REPLAY_GAIN_REFERENCE_LUFS
import com.yichao.evilgodxu.core.audio.analysis.ReplayGainAnalyzer
import com.yichao.evilgodxu.core.data.metadata.CoverUpdate
import com.yichao.evilgodxu.core.data.metadata.TagField
import com.yichao.evilgodxu.core.data.metadata.TrackMetadataEditor
import com.yichao.evilgodxu.core.data.metadata.TrackTagFields
import com.yichao.evilgodxu.core.data.metadata.formatReplayGainDb
import com.yichao.evilgodxu.core.data.metadata.formatReplayGainPeak
import com.yichao.evilgodxu.core.data.metadata.formatReplayGainReferenceLoudness
import com.yichao.evilgodxu.core.data.metadata.parseReplayGainDb
import com.yichao.evilgodxu.core.model.MusicTrack
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

/** 一首开始处理前上报：done 为已结束曲数，title 为即将处理的曲名 */
data class GainBatchProgress(val done: Int, val total: Int, val title: String)

/** 批量结果：失败含解码失败与写回失败 */
data class GainBatchSummary(val total: Int, val failed: Int) {
    val succeeded: Int get() = total - failed
}

/**
 * 批量重算已有增益标签。
 * 口径与元数据编辑页单曲计算一致：整曲解码算积分响度与峰值，
 * 增益取 ReplayGain 2.0 参考值，写回增益、峰值与参考响度三项。
 */
object ReplayGainBatch {

    /** 可重算的曲目：没有本地路径就没法整曲解码，同一首只算一遍 */
    fun targets(tracks: List<MusicTrack>): List<MusicTrack> =
        tracks.filter { it.path.isNotBlank() }.distinctBy { it.id }

    // 每首独立解码与写回，多核并行缩短整批耗时；上限留给系统与界面响应
    private const val MAX_BATCH_WORKERS = 4

    private fun workerCount(trackCount: Int): Int =
        (Runtime.getRuntime().availableProcessors() / 2)
            .coerceIn(1, MAX_BATCH_WORKERS)
            .coerceAtMost(trackCount)

    /** 跳过已有增益标签的曲目，只读文本字段，不整曲解码 */
    suspend fun uncomputed(context: Context, tracks: List<MusicTrack>): List<MusicTrack> {
        if (tracks.isEmpty()) return emptyList()
        val workers = workerCount(tracks.size)
        val next = AtomicInteger(0)
        val computed = ConcurrentHashMap.newKeySet<Long>()
        coroutineScope {
            List(workers) {
                launch(Dispatchers.IO) {
                    while (true) {
                        val index = next.getAndIncrement()
                        if (index >= tracks.size) return@launch
                        val track = tracks[index]
                        val fields = TrackMetadataEditor.readFields(context, track)
                        if (fields != null &&
                            parseReplayGainDb(fields.get(TagField.REPLAY_GAIN_TRACK_GAIN)) != null
                        ) {
                            computed += track.id
                        }
                    }
                }
            }.joinAll()
        }
        return tracks.filterNot { it.id in computed }
    }

    /** 有限并发逐首解码并写回；单首失败只计数，不中断整批 */
    suspend fun run(
        context: Context,
        tracks: List<MusicTrack>,
        onProgress: (GainBatchProgress) -> Unit,
    ): GainBatchSummary {
        if (tracks.isEmpty()) return GainBatchSummary(0, 0)
        val workers = workerCount(tracks.size)
        val next = AtomicInteger(0)
        val completed = AtomicInteger(0)
        val failed = AtomicInteger(0)
        coroutineScope {
            // 各工作协程按序号领取曲目，进度回调可能来自不同线程；
            // 状态本身由控制器原子更新，这里只保证计数准确
            List(workers) {
                launch(Dispatchers.IO) {
                    while (true) {
                        val index = next.getAndIncrement()
                        if (index >= tracks.size) return@launch
                        val track = tracks[index]
                        onProgress(GainBatchProgress(completed.get(), tracks.size, track.title))
                        if (!computeAndWriteReplayGainTags(context, track)) failed.incrementAndGet()
                        completed.incrementAndGet()
                    }
                }
            }.joinAll()
        }
        return GainBatchSummary(tracks.size, failed.get())
    }
}

/**
 * 整曲解码算增益并按 ReplayGain 2.0 口径写回增益、峰值与参考响度。
 * 只给这三项，其余标签与封面由写入端按原文件保留；解码或写回失败返回 false。
 */
suspend fun computeAndWriteReplayGainTags(context: Context, track: MusicTrack): Boolean {
    val measurement = ReplayGainAnalyzer.analyze(track) ?: return false
    val fields = TrackTagFields.build {
        put(TagField.REPLAY_GAIN_TRACK_GAIN, formatReplayGainDb(measurement.gainDb))
        put(TagField.REPLAY_GAIN_TRACK_PEAK, formatReplayGainPeak(measurement.peak))
        put(
            TagField.REPLAY_GAIN_REFERENCE_LOUDNESS,
            formatReplayGainReferenceLoudness(REPLAY_GAIN_REFERENCE_LUFS),
        )
    }
    return TrackMetadataEditor.save(context, track, fields, CoverUpdate.Keep)
}