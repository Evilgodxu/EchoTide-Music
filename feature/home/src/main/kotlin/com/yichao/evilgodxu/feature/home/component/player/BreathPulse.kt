package com.yichao.evilgodxu.feature.home.component.player

import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import com.yichao.evilgodxu.core.ui.theme.AppAlpha
import com.yichao.evilgodxu.core.ui.theme.AppMotion
import kotlin.math.PI
import kotlin.math.cos

// 余弦曲线两端速度为零，Reverse 往复衔接无顿挫
private val BreathEasing = Easing { fraction ->
    ((1.0 - cos(PI * fraction)) / 2.0).toFloat()
}

/**
 * 实时处理提示的呼吸：透明度与轻微缩放平滑往复，供“混音”标签与面板“应用重采样”提示共用。
 * [transformOrigin] 默认居中；右对齐文本传行尾，避免缩放时视觉漂移。
 */
@Composable
internal fun Modifier.breathPulse(
    enabled: Boolean,
    label: String,
    transformOrigin: TransformOrigin = TransformOrigin.Center,
): Modifier {
    if (!enabled) return this
    val transition = rememberInfiniteTransition(label = label)
    val breath = infiniteRepeatable<Float>(
        animation = tween(durationMillis = AppMotion.AutoMixBreath, easing = BreathEasing),
        repeatMode = RepeatMode.Reverse,
    )
    val alpha by transition.animateFloat(
        initialValue = AppAlpha.AutoMixPulseMin,
        targetValue = 1f,
        animationSpec = breath,
        label = "${label}Alpha",
    )
    val scale by transition.animateFloat(
        initialValue = 1f,
        targetValue = 1.06f,
        animationSpec = breath,
        label = "${label}Scale",
    )
    return graphicsLayer {
        this.alpha = alpha
        scaleX = scale
        scaleY = scale
        this.transformOrigin = transformOrigin
    }
}