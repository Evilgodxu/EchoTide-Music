package com.yichao.evilgodxu.data.music.playback

import com.yichao.evilgodxu.data.music.highlight.HighlightStore
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.model.PlayMode
import com.yichao.evilgodxu.data.music.playback.engine.NativePlaybackEngine

/** 写出增益里片段斜坡的唯一写入方。
 * 曲目增益由过渡计划按条目落定；这里只承担心动片段首尾淡入淡出的动态倍率。 */
internal class HighlightFadeController(
    private val playMode: () -> PlayMode,
    private val currentTrack: () -> MusicTrack?,
    private val engine: () -> NativePlaybackEngine?,
) {

    private companion object {
        // 片段首尾斜坡时长，掩掉硬切
        const val HIGHLIGHT_FADE_MS = 800L
    }

    // 是否为心动片段，只有它需要淡入淡出
    fun isClipActive(): Boolean =
        playMode() == PlayMode.Highlight &&
            currentTrack()?.let { HighlightStore.segmentOf(it.id) } != null

    /** 把片段首尾的淡入淡出写成写出增益倍率，位置以片段为原点 */
    fun syncFadeVolume() {
        val engine = engine() ?: return
        val fade = if (isClipActive()) {
            val durationMs = engine.currentDurationMs() ?: 0L
            val positionMs = engine.currentPositionMs()
            if (durationMs <= 0L || positionMs < 0L) {
                1f
            } else {
                val fadeIn = positionMs.toFloat() / HIGHLIGHT_FADE_MS
                val fadeOut = (durationMs - positionMs).toFloat() / HIGHLIGHT_FADE_MS
                minOf(fadeIn, fadeOut).coerceIn(0f, 1f)
            }
        } else {
            1f
        }
        engine.setFadeScale(fade)
    }
}