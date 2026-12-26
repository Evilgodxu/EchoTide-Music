package com.yichao.evilgodxu.feature.home.component.player

import android.content.Context
import android.media.AudioManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.core.audio.stream.EXCLUSIVE_VOLUME_STEPS
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.ui.AppIcons
import com.yichao.evilgodxu.core.ui.theme.AppAlpha
import com.yichao.evilgodxu.core.ui.theme.AppShape
import com.yichao.evilgodxu.feature.home.LocalHomeDependencies
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// 横拖 160dp 覆盖整个量程
private val VOLUME_SWIPE_RANGE = 160.dp
// 左侧竖向浮层：与播放面板同口径的卡片、槽位、轨道与退场距离
private val VOLUME_OVERLAY_WIDTH = 48.dp
private val VOLUME_OVERLAY_HEIGHT = 176.dp
private val VOLUME_SLOT_WIDTH = 44.dp
private val VOLUME_SLOT_HEIGHT = 18.dp
private val VOLUME_TRACK_WIDTH = 4.dp
private val VOLUME_THUMB_SIZE = 14.dp
private val VOLUME_EXIT_OFFSET = 48.dp
// 数字回到图标、整卡退出两段动画时长，状态持有者与界面共用
internal const val VOLUME_HUD_MORPH_MS = 180L
internal const val VOLUME_HUD_EXIT_MS = 200L
// 下限 1%：部分 ROM 音量为 0 会杀进程
private const val MIN_VOLUME_FRACTION = 0.01f

/** 档位、上下限与展示文本；达到上下限时当前值不再单独显示 */
internal data class VolumeOverlay(
    val level: Int,
    val min: Int,
    val max: Int,
    val label: String,
    val minLabel: String,
    val maxLabel: String,
) {
    val fraction: Float
        get() = if (max <= min) 0f else ((level - min).toFloat() / (max - min)).coerceIn(0f, 1f)

    val atEdge: Boolean
        get() = level >= max || level <= maxOf(min, minVolumeLevel(max))
}

/** 浮层生命周期：调节中显示数字，停止后先回到图标再整卡退场 */
internal sealed interface VolumeHudState {
    data object Hidden : VolumeHudState

    data class Adjusting(val overlay: VolumeOverlay) : VolumeHudState

    data class Returning(val overlay: VolumeOverlay) : VolumeHudState

    data class Exiting(val overlay: VolumeOverlay) : VolumeHudState
}

/** 音量滑动状态：起手记档位，拖动换算写回，松手按两段时长收起 */
@Stable
internal class VolumeSwipeState(
    private val controller: VolumeScaleIo,
    private val scope: CoroutineScope,
    private val rangePx: Float,
) {
    var hud by mutableStateOf<VolumeHudState>(VolumeHudState.Hidden)
        private set

    private var startFraction = 0f
    private var scale: VolumeScale? = null
    private var finishJob: Job? = null

    fun begin() {
        finishJob?.cancel()
        val current = controller.read()
        scale = current
        startFraction = current.fraction
        hud = VolumeHudState.Adjusting(current.toOverlay())
    }

    fun drag(dragPx: Float) {
        val current = scale ?: return
        if (current.max <= current.min) return
        val level = volumeLevelForDrag(
            startedFraction = startFraction,
            dragPx = dragPx,
            rangePx = rangePx,
            maxLevel = current.max,
            minLevel = current.min,
        )
        controller.write(level)
        val updated = controller.read()
        scale = updated
        hud = VolumeHudState.Adjusting(updated.toOverlay())
    }

    fun end() {
        val adjusting = hud as? VolumeHudState.Adjusting ?: return
        val overlay = adjusting.overlay
        finishJob?.cancel()
        hud = VolumeHudState.Returning(overlay)
        finishJob = scope.launch {
            delay(VOLUME_HUD_MORPH_MS)
            hud = VolumeHudState.Exiting(overlay)
            delay(VOLUME_HUD_EXIT_MS)
            hud = VolumeHudState.Hidden
        }
    }
}

private fun VolumeScale.toOverlay(): VolumeOverlay = VolumeOverlay(
    level = level,
    min = min,
    max = max,
    label = label(level),
    minLabel = label(min),
    maxLabel = label(max),
)

// 音量手势状态是界面态而非业务状态：播放状态在这里取自 CompositionLocal，调用方不必经手
@Composable
internal fun rememberVolumeSwipeState(): VolumeSwipeState {
    val playbackState = LocalHomeDependencies.current.playbackState
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val rangePx = with(LocalDensity.current) { VOLUME_SWIPE_RANGE.toPx() }
    return remember(context, playbackState, scope, rangePx) {
        VolumeSwipeState(
            controller = VolumeScaleController(context, playbackState),
            scope = scope,
            rangePx = rangePx,
        )
    }
}

/** 左侧竖向音量浮层：贴宿主左侧居中摆放，配色与播放面板同源 */
@Composable
internal fun VolumeSwipeHud(state: VolumeSwipeState, modifier: Modifier = Modifier) {
    val current = state.hud
    val overlay = when (current) {
        VolumeHudState.Hidden -> return
        is VolumeHudState.Adjusting -> current.overlay
        is VolumeHudState.Returning -> current.overlay
        is VolumeHudState.Exiting -> current.overlay
    }
    val adjusting = current is VolumeHudState.Adjusting
    val exiting = current is VolumeHudState.Exiting
    // 1 为数字态，0 为图标态；调节期间直接保持 1，停止后才向 0 过渡
    val morph = remember { Animatable(1f) }
    val exitProgress = remember { Animatable(0f) }
    LaunchedEffect(adjusting) {
        if (adjusting) {
            morph.snapTo(1f)
        } else {
            morph.animateTo(
                targetValue = 0f,
                animationSpec = tween(
                    durationMillis = VOLUME_HUD_MORPH_MS.toInt(),
                    easing = FastOutSlowInEasing,
                ),
            )
        }
    }
    LaunchedEffect(exiting) {
        if (exiting) {
            exitProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = VOLUME_HUD_EXIT_MS.toInt(),
                    easing = FastOutSlowInEasing,
                ),
            )
        } else {
            exitProgress.snapTo(0f)
        }
    }
    VolumeOverlayCard(
        overlay = overlay,
        morph = morph.value,
        exitProgress = exitProgress.value,
        modifier = modifier,
    )
}

@Composable
private fun VolumeOverlayCard(
    overlay: VolumeOverlay,
    morph: Float,
    exitProgress: Float,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val exitOffsetPx = with(density) { VOLUME_EXIT_OFFSET.toPx() }
    val knobPx = with(density) { VOLUME_THUMB_SIZE.toPx() }
    val fade = exitProgress.coerceIn(0f, 1f)
    Column(
        modifier = modifier
            .graphicsLayer {
                translationX = -exitOffsetPx * fade
                alpha = 1f - fade
            }
            .width(VOLUME_OVERLAY_WIDTH)
            .height(VOLUME_OVERLAY_HEIGHT)
            .background(colors.surfaceContainerHigh, AppShape.Option)
            .border(0.5.dp, colors.outlineVariant, AppShape.Option)
            .padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        VolumeSlot(
            value = overlay.maxLabel,
            icon = AppIcons.VolumeUp,
            morph = morph,
        )
        Spacer(Modifier.height(6.dp))
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            val fraction = overlay.fraction
            val centerYPx = with(density) { (maxHeight * (1f - fraction)).toPx() }
            val numberMorph = morph.coerceIn(0f, 1f)
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .width(VOLUME_TRACK_WIDTH)
                    .fillMaxHeight()
                    .background(colors.primary.copy(alpha = AppAlpha.VolumeTrackRest), AppShape.Micro),
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .width(VOLUME_TRACK_WIDTH)
                    .fillMaxHeight(fraction)
                    .background(colors.primary, AppShape.Micro),
            )
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .graphicsLayer {
                        translationY = centerYPx - knobPx / 2f
                        val visible = 1f - numberMorph
                        alpha = visible
                        rotationZ = 90f * numberMorph
                        val scale = 0.6f + 0.4f * visible
                        scaleX = scale
                        scaleY = scale
                    }
                    .size(VOLUME_THUMB_SIZE)
                    .background(colors.onSurface, AppShape.Thumb),
            )
            // 当前值直接盖在轨道上，卡片底遮断经过的轨道；到上下限时由端点数字代表，不再重复显示
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .graphicsLayer {
                        translationY = centerYPx - size.height / 2f
                        val visible = if (overlay.atEdge) 0f else numberMorph
                        alpha = visible
                        rotationZ = -90f * (1f - numberMorph)
                        val scale = 0.8f + 0.2f * numberMorph
                        scaleX = scale
                        scaleY = scale
                    }
                    .background(colors.surfaceContainerHigh, AppShape.Mask)
                    .padding(horizontal = 2.dp, vertical = 2.dp),
            ) {
                Text(
                    text = overlay.label,
                    color = colors.onSurface,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false,
                    style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        VolumeSlot(
            value = overlay.minLabel,
            icon = AppIcons.VolumeDown,
            morph = morph,
        )
    }
}

@Composable
private fun VolumeSlot(
    value: String,
    icon: ImageVector,
    morph: Float,
) {
    val colors = MaterialTheme.colorScheme
    val numberMorph = morph.coerceIn(0f, 1f)
    Box(
        modifier = Modifier
            .width(VOLUME_SLOT_WIDTH)
            .height(VOLUME_SLOT_HEIGHT),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = numberMorph },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = value,
                color = colors.onSurfaceVariant,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                maxLines = 1,
                softWrap = false,
                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = 1f - numberMorph },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.onSurface,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

/** 目标档位：起点加位移比例，钳在可用区间内、不低于 1% 量程 */
internal fun volumeLevelForDrag(
    startedFraction: Float,
    dragPx: Float,
    rangePx: Float,
    maxLevel: Int,
    minLevel: Int = 0,
): Int {
    if (maxLevel <= minLevel || rangePx <= 0f) return minLevel.coerceAtLeast(0)
    val fraction = (startedFraction + dragPx / rangePx).coerceIn(MIN_VOLUME_FRACTION, 1f)
    val level = minLevel + (fraction * (maxLevel - minLevel)).roundToInt()
    // 系统音量不能落到 0；独占下限本身已高于 1% 量程时不受影响
    return level.coerceIn(maxOf(minLevel, minVolumeLevel(maxLevel)), maxLevel)
}

/** 1% 量程的最低档位，向上取整且至少 1 档 */
internal fun minVolumeLevel(maxLevel: Int): Int =
    if (maxLevel <= 0) 0 else ceil(maxLevel * MIN_VOLUME_FRACTION).toInt().coerceIn(1, maxLevel)

/**
 * 独占时读写会话音量，判据是设备已接管。
 */
internal class OutputVolumeController(
    context: Context,
    private val playbackState: MusicPlaybackState,
) {
    private val audioManager = context.getSystemService(AudioManager::class.java)

    fun current(): OutputVolume {
        if (playbackState.usbExclusiveClaimed) {
            val min = playbackState.exclusiveVolumeMinStep?.invoke() ?: 0
            val max = playbackState.exclusiveVolumeMaxStep?.invoke() ?: EXCLUSIVE_VOLUME_STEPS
            val step = playbackState.exclusiveVolumeStep?.invoke() ?: return OutputVolume(max, min, max)
            return OutputVolume(step.coerceIn(min, max), min, max)
        }
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        return OutputVolume(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, max), 0, max)
    }

    fun set(level: Int) {
        if (playbackState.usbExclusiveClaimed) {
            // 独占期间写应用自持档位，不落系统音量
            playbackState.setExclusiveVolumeStep?.invoke(level)
            return
        }
        // 上限随路由变化，写入前按当前上限收口
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, level.coerceIn(0, max), 0)
    }
}

internal data class OutputVolume(val level: Int, val min: Int, val max: Int) {
    val fraction: Float get() = if (max <= min) 0f else (level - min).toFloat() / (max - min)
}
