package com.yichao.evilgodxu.data.music.playback

import com.yichao.evilgodxu.data.music.highlight.HighlightStore
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.model.PlayMode

/** 片段首尾斜坡由素材内进度计算，曲目增益由过渡计划落定，波形周期轮询不再写输出增益。 */
internal class HighlightFadeController(
    private val playMode: () -> PlayMode,
    private val currentTrack: () -> MusicTrack?,
) {

    // 是否为心动片段，只有它需要淡入淡出
    fun isClipActive(): Boolean =
        playMode() == PlayMode.Highlight &&
            currentTrack()?.let { HighlightStore.segmentOf(it.id) } != null

    /** 把片段首尾的淡入淡出写成写出增益倍率，位置以片段为原点 */
    fun syncFadeVolume() = Unit

    companion object {
        private const val HIGHLIGHT_FADE_US = 800_000.0

        fun fadeAtSamples(positionUs: Long?, durationUs: Long?): Float {
            if (positionUs == null || durationUs == null || durationUs <= 0L) return 1f
            return minOf(
                positionUs.coerceAtLeast(0L) / HIGHLIGHT_FADE_US,
                (durationUs - positionUs).coerceAtLeast(0L) / HIGHLIGHT_FADE_US,
            ).toFloat().coerceIn(0f, 1f)
        }
    }
}