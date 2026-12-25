package com.yichao.evilgodxu.data.music.playback.state
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.playback.TrackSwitchKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 混音期间的界面展示预览：只驱动封面、标题与背景提前过渡到下一曲，
 * 不改动 currentTrack、引擎当前项与音频链路，避免触发路由重检或换源重开打断混音。
 */
internal class AutoMixTrackPreview {
    private val mutableTrack = MutableStateFlow<MusicTrack?>(null)

    /** 预览曲目变化流，供观察方订阅 */
    val state: StateFlow<MusicTrack?> = mutableTrack.asStateFlow()

    val track: MusicTrack? get() = mutableTrack.value

    fun show(track: MusicTrack?) {
        mutableTrack.value = track
    }

    /** 真实当前曲换身份（交接落地或手动切歌）时撤销预览，displayTrack 自然落到新当前曲 */
    fun onCurrentTrackChanged(previous: MusicTrack?, current: MusicTrack?) {
        if (previous?.id != current?.id) mutableTrack.value = null
    }

    fun displayTrack(current: MusicTrack?): MusicTrack? = track ?: current

    fun switchKind(fallback: TrackSwitchKind): TrackSwitchKind =
        if (track != null) TrackSwitchKind.Next else fallback
}