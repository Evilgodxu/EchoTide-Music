package com.yichao.evilgodxu.ui.component

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.playback.TrackSwitchKind
import com.yichao.evilgodxu.ui.common.rememberVisibleSession

// 主舞台叠化略长于退场，新内容先稳住再完成显影，避免整屏元素同时移动
internal const val TRACK_DISSOLVE_MS = 440
internal const val TRACK_DISSOLVE_EXIT_MS = 300
// 新内容自轻微收拢显影，旧内容缓慢放大散去
internal const val TRACK_DISSOLVE_ENTER_SCALE = 0.97f
internal const val TRACK_DISSOLVE_EXIT_SCALE = 1.02f

// 固定小格子的纯交叠淡入淡出
private const val TRACK_FADE_ENTER_MS = 320
private const val TRACK_FADE_EXIT_MS = 220

// 元素级切歌过渡方式
internal enum class TrackSwitchStyle {
    // 叠化加极轻缩放，封面与曲名共用，消除画面割裂的左右拼接感
    Blend,

    // 纯交叠淡入淡出，用于固定小格子的迷你播放器
    Crossfade,
}

/**
 * 过渡锚点：曲目实例与变更类型；过渡按 id 判定
 */
@Immutable
internal data class TrackSwitchAnchor(
    val track: MusicTrack?,
    val kind: TrackSwitchKind,
) {
    val id: Long? get() = track?.id

    val title: String get() = track?.title.orEmpty()

    val artist: String get() = track?.artist.orEmpty()
}

/** 由曲目与变更类型构造锚点 */
@Composable
internal fun rememberTrackSwitchAnchor(track: MusicTrack?, kind: TrackSwitchKind): TrackSwitchAnchor =
    remember(track, kind) { TrackSwitchAnchor(track = track, kind = kind) }

/**
 * 切歌过渡：新旧内容原地交叠，不再按方向横移。
 * 回前台不补播，以可见会话为键重建。
 */
@Composable
internal fun TrackSwitchTransition(
    anchor: TrackSwitchAnchor,
    modifier: Modifier = Modifier,
    style: TrackSwitchStyle = TrackSwitchStyle.Blend,
    content: @Composable (TrackSwitchAnchor) -> Unit,
) {
    val kind = anchor.kind
    val visibleSession = rememberVisibleSession()
    key(visibleSession) {
        AnimatedContent(
            targetState = anchor,
            modifier = modifier,
            // 以曲目标识为键，元数据更新不误触发
            contentKey = { it.id },
            transitionSpec = {
                when {
                    kind == TrackSwitchKind.SameContent -> noElementTransition
                    style == TrackSwitchStyle.Crossfade ->
                        fadeIn(tween(TRACK_FADE_ENTER_MS)) togetherWith fadeOut(tween(TRACK_FADE_EXIT_MS))

                    else -> trackDissolveTransform()
                }
            },
            label = "trackSwitch",
            content = { state -> content(state) },
        )
    }
}

/** 不做元素级过渡，直接替换 */
internal val noElementTransition: ContentTransform =
    EnterTransition.None togetherWith ExitTransition.None

/**
 * 原地叠化：新内容自轻微收拢状态淡入，旧内容缓慢散去，亮度与位置都保持连续
 */
internal fun trackDissolveTransform(): ContentTransform {
    val enterSpec = tween<Float>(TRACK_DISSOLVE_MS, easing = LinearOutSlowInEasing)
    val exitSpec = tween<Float>(TRACK_DISSOLVE_EXIT_MS, easing = FastOutLinearInEasing)
    val enter = fadeIn(enterSpec) + scaleIn(enterSpec, initialScale = TRACK_DISSOLVE_ENTER_SCALE)
    val exit = fadeOut(exitSpec) + scaleOut(exitSpec, targetScale = TRACK_DISSOLVE_EXIT_SCALE)
    return enter togetherWith exit
}
