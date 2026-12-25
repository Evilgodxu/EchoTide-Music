package com.yichao.evilgodxu.screens.home.component.audioinfo

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.R
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.screens.home.component.player.VolumeScale
import com.yichao.evilgodxu.screens.home.component.player.VolumeScaleController
import com.yichao.evilgodxu.screens.home.component.player.volumeStepAt
import com.yichao.evilgodxu.theme.AppAlpha
import com.yichao.evilgodxu.theme.AppShape
import com.yichao.evilgodxu.ui.component.immersiveRaisedColor
import com.yichao.evilgodxu.ui.icons.AppIcons
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// 数值气泡点击后停留时长
internal const val VOLUME_BUBBLE_LINGER_MS = 500L

private val VOLUME_THUMB_SIZE = 16.dp
private val VOLUME_RAIL_HEIGHT = 4.dp
private val VOLUME_THUMB_HIT_RADIUS = 20.dp
private val VOLUME_BUBBLE_GAP = 2.dp

/** 数值气泡显隐：拖动期间常显，点击或松手后延时自动消失 */
internal class VolumeBubbleState(private val scope: CoroutineScope) {
    var visible by mutableStateOf(false)
        private set

    private var hideJob: Job? = null

    fun beginInteraction() {
        hideJob?.cancel()
        hideJob = null
        visible = true
    }

    fun hideAfterLinger() {
        hideJob?.cancel()
        hideJob = scope.launch {
            delay(VOLUME_BUBBLE_LINGER_MS)
            visible = false
        }
    }
}

@Composable
internal fun AudioInfoVolumeCard(
    playbackState: MusicPlaybackState,
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val controller = remember(context, playbackState) { VolumeScaleController(context, playbackState) }
    var scale by remember(controller) { mutableStateOf(controller.read()) }
    // 独占接管或重新打开面板后按当前链路重读刻度
    LaunchedEffect(visible, playbackState.usbExclusiveClaimed) {
        if (visible) scale = controller.read()
    }
    AudioInfoVolumeSlider(
        scale = scale,
        onLevelChange = { step ->
            val clamped = step.coerceIn(scale.min, scale.max)
            if (clamped != scale.level) {
                controller.write(clamped)
                scale = scale.withLevel(clamped)
            }
        },
        modifier = modifier,
    )
}

@Composable
private fun AudioInfoVolumeSlider(
    scale: VolumeScale,
    onLevelChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val bubble = remember(scope) { VolumeBubbleState(scope) }
    val latestScale by rememberUpdatedState(scale)
    val latestOnLevelChange by rememberUpdatedState(onLevelChange)
    val hitRadiusPx = with(LocalDensity.current) { VOLUME_THUMB_HIT_RADIUS.toPx() }
    val volumeDescription = stringResource(R.string.audio_info_volume)
    val colors = MaterialTheme.colorScheme
    val fraction = scale.fraction.coerceIn(0f, 1f)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(immersiveRaisedColor(), AppShape.Option)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = AppIcons.VolumeUp,
            contentDescription = null,
            tint = colors.onSurface,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = scale.label(scale.min),
            color = colors.onSurfaceVariant,
            fontSize = 11.sp,
            lineHeight = 11.sp,
            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
            maxLines = 1,
        )
        Spacer(Modifier.width(10.dp))
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .height(22.dp)
                .semantics {
                    contentDescription = volumeDescription
                    stateDescription = scale.label(scale.level)
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val width = size.width.toFloat()
                        if (width <= 0f) return@awaitEachGesture
                        val start = latestScale
                        val thumbX = start.fraction.coerceIn(0f, 1f) * width
                        val onThumb = abs(down.position.x - thumbX) <= hitRadiusPx
                        if (onThumb) {
                            // 点按方块只显示当前值；移动超过阈值再转为拖动
                            bubble.beginInteraction()
                            down.consume()
                            var dragging = false
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) break
                                if (!dragging) {
                                    val dx = change.position.x - down.position.x
                                    val dy = change.position.y - down.position.y
                                    val slop = viewConfiguration.touchSlop
                                    if (dx * dx + dy * dy > slop * slop) {
                                        dragging = true
                                        bubble.beginInteraction()
                                        applyVolumeAtX(
                                            x = change.position.x,
                                            width = width,
                                            scale = latestScale,
                                            onLevelChange = latestOnLevelChange,
                                        )
                                    }
                                } else {
                                    applyVolumeAtX(
                                        x = change.position.x,
                                        width = width,
                                        scale = latestScale,
                                        onLevelChange = latestOnLevelChange,
                                    )
                                }
                                if (dragging) change.consume()
                            }
                        } else {
                            // 点轨道其他位置立即跳到对应档位，按住可继续拖动
                            bubble.beginInteraction()
                            down.consume()
                            applyVolumeAtX(
                                x = down.position.x,
                                width = width,
                                scale = latestScale,
                                onLevelChange = latestOnLevelChange,
                            )
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) break
                                applyVolumeAtX(
                                    x = change.position.x,
                                    width = width,
                                    scale = latestScale,
                                    onLevelChange = latestOnLevelChange,
                                )
                                change.consume()
                            }
                        }
                        bubble.hideAfterLinger()
                    }
                }
        ) {
            val thumbOffset = maxWidth * fraction - VOLUME_THUMB_SIZE / 2f
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(VOLUME_RAIL_HEIGHT)
                    .align(Alignment.Center)
                    .background(colors.primary.copy(alpha = AppAlpha.VolumeTrackRest), AppShape.Micro),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .height(VOLUME_RAIL_HEIGHT)
                    .align(Alignment.CenterStart)
                    .background(colors.primary, AppShape.Micro),
            )
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .offset(x = thumbOffset)
                    .size(VOLUME_THUMB_SIZE)
                    .background(colors.onSurface, AppShape.Thumb),
            )
            if (bubble.visible) {
                Layout(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(22.dp),
                    content = { VolumeValueBubble(scale.label(scale.level)) },
                ) { measurables, constraints ->
                    val bubbleGapPx = VOLUME_BUBBLE_GAP.roundToPx()
                    val placeable = measurables.first().measure(Constraints())
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        val center = constraints.maxWidth * fraction
                        val x = (center - placeable.width / 2f).roundToInt()
                            .coerceIn(0, (constraints.maxWidth - placeable.width).coerceAtLeast(0))
                        placeable.place(x, -(placeable.height + bubbleGapPx))
                    }
                }
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = scale.label(scale.max),
            color = colors.onSurfaceVariant,
            fontSize = 11.sp,
            lineHeight = 11.sp,
            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
            maxLines = 1,
        )
    }
}

private fun applyVolumeAtX(
    x: Float,
    width: Float,
    scale: VolumeScale,
    onLevelChange: (Int) -> Unit,
) {
    val step = volumeStepAt(x / width, scale.min, scale.max)
    if (step != scale.level) onLevelChange(step)
}

@Composable
private fun VolumeValueBubble(text: String) {
    Text(
        text = text,
        color = MaterialTheme.colorScheme.inverseOnSurface,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Medium,
        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
        maxLines = 1,
        modifier = Modifier
            .background(MaterialTheme.colorScheme.inverseSurface, AppShape.Micro)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}
