package com.yichao.evilgodxu.data.music.playback.audio
import android.content.Context
import com.yichao.evilgodxu.data.music.metadata.TrackMetadataEditor
import com.yichao.evilgodxu.data.music.metadata.TrackTagFields
import com.yichao.evilgodxu.data.music.metadata.replayGainTrackLinear
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.playback.core.OutputParameters
import com.yichao.evilgodxu.data.music.playback.core.OutputParametersLoader
import com.yichao.evilgodxu.data.music.playback.core.TimelineEntry

/**
 * 过渡计划的参数加载适配：按时间线条目读曲目标签，折算输出增益系数。
 *
 * 缓存与并发去重由 TransitionPlanner 负责，这里保持无状态；
 * 生产装配用 [replayGainParameterLoader]，标签读取经 TrackMetadataEditor 切到 IO 线程。
 */
internal class ReplayGainParameterLoader(
    private val trackOf: (String) -> MusicTrack?,
    private val gainEnabled: () -> Boolean,
    private val readFields: suspend (MusicTrack) -> TrackTagFields?,
) : OutputParametersLoader {

    override suspend fun load(entry: TimelineEntry): OutputParameters {
        if (!gainEnabled()) return OutputParameters.UNITY
        val track = trackOf(entry.mediaId) ?: return OutputParameters.UNITY
        if (!track.isLocalAudioSource) return OutputParameters.UNITY
        return OutputParameters(replayGainTrackLinear(readFields(track)))
    }
}

/** 生产装配：标签从本地文件内嵌标签读取 */
internal fun replayGainParameterLoader(
    context: Context,
    trackOf: (String) -> MusicTrack?,
    gainEnabled: () -> Boolean,
): ReplayGainParameterLoader = ReplayGainParameterLoader(trackOf, gainEnabled) { track ->
    TrackMetadataEditor.read(context, track)?.fields
}