package com.yichao.evilgodxu.data.music.analysis

import android.content.Context
import com.yichao.evilgodxu.data.music.metadata.CoverUpdate
import com.yichao.evilgodxu.data.music.metadata.TagField
import com.yichao.evilgodxu.data.music.metadata.TrackMetadataEditor
import com.yichao.evilgodxu.data.music.metadata.TrackTagFields
import com.yichao.evilgodxu.data.music.metadata.formatReplayGainDb
import com.yichao.evilgodxu.data.music.metadata.formatReplayGainPeak
import com.yichao.evilgodxu.data.music.metadata.formatReplayGainReferenceLoudness
import com.yichao.evilgodxu.data.music.model.MusicTrack

/** 一首开始处理前上报：done 为已结束曲数，title 为即将处理的曲名 */
internal data class GainBatchProgress(val done: Int, val total: Int, val title: String)

/** 批量结果：失败含解码失败与写回失败 */
internal data class GainBatchSummary(val total: Int, val failed: Int) {
    val succeeded: Int get() = total - failed
}

/**
 * 批量重算已有增益标签。
 * 口径与元数据编辑页单曲计算一致：整曲解码算积分响度与峰值，
 * 增益取 ReplayGain 2.0 参考值，写回增益、峰值与参考响度三项。
 */
internal object ReplayGainBatch {

    /** 可重算的曲目：没有本地路径就没法整曲解码，同一首只算一遍 */
    fun targets(tracks: List<MusicTrack>): List<MusicTrack> =
        tracks.filter { it.path.isNotBlank() }.distinctBy { it.id }

    /** 逐首解码并写回；单首失败只计数，不中断整批 */
    suspend fun run(
        context: Context,
        tracks: List<MusicTrack>,
        onProgress: (GainBatchProgress) -> Unit,
    ): GainBatchSummary {
        var failed = 0
        tracks.forEachIndexed { index, track ->
            onProgress(GainBatchProgress(index, tracks.size, track.title))
            if (!computeAndWriteReplayGainTags(context, track)) failed++
        }
        return GainBatchSummary(tracks.size, failed)
    }
}

/**
 * 整曲解码算增益并按 ReplayGain 2.0 口径写回增益、峰值与参考响度。
 * 只给这三项，其余标签与封面由写入端按原文件保留；解码或写回失败返回 false。
 */
internal suspend fun computeAndWriteReplayGainTags(context: Context, track: MusicTrack): Boolean {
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