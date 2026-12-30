package com.yichao.evilgodxu.core.ui

import androidx.compose.foundation.border
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.yichao.evilgodxu.core.ui.theme.AppAlpha
import kotlin.math.roundToInt

// 浮层复用当前背景帧的出口：由根背景写入，浮层在绘制阶段读取；无背景可用时为空
class ImmersiveBackdropState {
    val frame: MutableState<ImageBitmap?> = mutableStateOf(null)

    // 帧在屏幕上的覆盖范围，跨窗口（Dialog / Popup）也能对齐到浮层正下方的背景
    // 用快照态保存：静止背景不重推帧时，视口几何变化仍需触发浮层重绘
    var screenOrigin: Offset by mutableStateOf(Offset.Zero)
    var screenSize: IntSize by mutableStateOf(IntSize.Zero)
}

val LocalImmersiveBackdrop = compositionLocalOf<ImmersiveBackdropState?> { null }

/**
 * 磨砂浮层底色：把背景帧按屏幕坐标原位铺在浮层下方，再叠一层均匀的基色收拢对比度。
 * 不拉伸整张帧、不做上下异色渐变，滑入时背景相对位置随浮层同步移动，像一块磨砂玻璃掠过原画面。
 */
@Composable
fun Modifier.immersiveBackdrop(
    shape: Shape,
    baseColor: Color = MaterialTheme.colorScheme.surface,
    baseAlpha: Float = AppAlpha.ImmersiveSheet,
    borderWidth: Dp = 0.5.dp,
): Modifier {
    val backdrop = LocalImmersiveBackdrop.current
    val borderColor = MaterialTheme.colorScheme.outlineVariant
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    // 屏幕位置单独按值存成快照：纯位移时 LayoutCoordinates 仍是同一实例，
    // 静止背景也不会靠换帧带动 drawBehind 重绘；值未变时不触发重绘
    val screenPos = remember { mutableStateOf(Offset.Unspecified) }
    LaunchedEffect(Unit) {
        while (true) {
            withFrameNanos {
                val coords = coordinates
                if (coords != null && coords.isAttached) {
                    val pos = coords.localToScreen(Offset.Zero)
                    if (screenPos.value != pos) screenPos.value = pos
                }
            }
        }
    }
    return this
        .onGloballyPositioned {
            coordinates = it
            if (it.isAttached) screenPos.value = it.localToScreen(Offset.Zero)
        }
        .clip(shape)
        .drawBehind {
            // 滑入初期浮层部分越出背景视口时用实色兜底
            drawRect(color = baseColor)
            val frame = backdrop?.frame?.value
            val pos = screenPos.value
            val origin = backdrop?.screenOrigin
            val screenSize = backdrop?.screenSize
            if (frame != null && origin != null && screenSize != null && pos.isSpecified &&
                screenSize.width > 0 && screenSize.height > 0
            ) {
                drawImage(
                    image = frame,
                    dstOffset = IntOffset(
                        x = (origin.x - pos.x).roundToInt(),
                        y = (origin.y - pos.y).roundToInt(),
                    ),
                    dstSize = screenSize,
                    filterQuality = FilterQuality.Medium,
                )
            }
            drawRect(color = baseColor.copy(alpha = baseAlpha))
        }
        .border(width = borderWidth, color = borderColor, shape = shape)
}

/** 浮层内的抬升条目底色：用前景色薄叠，避免半透明白卡盖在彩色背景上发灰发花 */
@Composable
fun immersiveRaisedColor(): Color =
    if (LocalImmersiveBackdrop.current != null) {
        MaterialTheme.colorScheme.onSurface.copy(alpha = AppAlpha.ImmersiveRaised)
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
