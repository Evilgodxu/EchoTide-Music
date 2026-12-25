package com.yichao.evilgodxu.ui.component

import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.yichao.evilgodxu.data.music.model.ArgbColor
import com.yichao.evilgodxu.data.music.model.MusicTrack

/**
 * 封面视觉的界面层出口：封面写入后的版本号、落盘背景色回放与封面上屏补全触发。
 * 共享封面组件只认这份窄接口，不直接持播放状态；生产实现由应用根部装配。
 */
@Stable
internal class CoverVisuals(
    private val revisionProvider: () -> Int,
    private val restoredColorProvider: (MusicTrack?) -> ArgbColor?,
    private val metadataRequester: (MusicTrack?) -> Unit,
) {
    // 封面写盘后自增，取图与取色据此重算
    val revision: Int
        get() = revisionProvider()

    // 该曲上次落盘的背景代表色，取不到色时兜底
    fun restoredColor(track: MusicTrack?): Color? = restoredColorProvider(track)?.let { Color(it.argb) }

    // 封面上屏时按需补全元数据
    fun requestMetadata(track: MusicTrack?) {
        metadataRequester(track)
    }
}

internal val LocalCoverVisuals = staticCompositionLocalOf<CoverVisuals> {
    error("CoverVisuals is not provided")
}