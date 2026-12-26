package com.yichao.evilgodxu.feature.home.component.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp

// 扫掠带缓慢推进，羽化区只落在窄带内，避免两行文字整片重影造成的晃眼感
private const val SWEEP_DURATION_MS = 720
private val SweepFeatherWidth: Dp = 56.dp

/** 返回扫掠带在当前进度下的 [起点, 终点] 像素位置，始终单调推进并夹在 0..width 内 */
internal fun sweepBandEdges(progress: Float, featherPx: Float, widthPx: Float): Pair<Float, Float> {
    if (widthPx <= 0f) return 0f to 0f
    val head = progress.coerceIn(0f, 1f) * (widthPx + featherPx)
    val end = head.coerceIn(0f, widthPx)
    val start = (head - featherPx).coerceIn(0f, end)
    return start to end
}

/** 首次出现是否起播揭示：需显式启用且有文本可显影，空文本直接落在终态 */
internal fun shouldRevealOnFirstAppear(revealOnFirstAppear: Boolean, text: String): Boolean =
    revealOnFirstAppear && text.isNotEmpty()

private fun Modifier.sweepMask(
    progress: Animatable<Float, AnimationVector1D>,
    revealNew: Boolean,
): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val p = progress.value
        if (p < 1f) {
            val width = size.width
            if (width <= 0f) return@drawWithContent
            val (startPx, endPx) = sweepBandEdges(p, SweepFeatherWidth.toPx(), width)
            val solidStop = startPx / width
            val fadeStop = (endPx / width).coerceAtLeast(solidStop)
            // 新字从左向右显现、旧字同步退到右侧，羽化带内两侧透明度互补，不叠出整行重影
            val stops = if (revealNew) {
                arrayOf(0f to Color.Black, solidStop to Color.Black, fadeStop to Color.Transparent, 1f to Color.Transparent)
            } else {
                arrayOf(0f to Color.Transparent, solidStop to Color.Transparent, fadeStop to Color.Black, 1f to Color.Black)
            }
            drawRect(
                brush = Brush.horizontalGradient(colorStops = stops),
                blendMode = BlendMode.DstIn,
            )
        }
    }

/**
 * 扫光式文字切换：文字位置与字号不动，新内容沿一条从左向右移动的柔和过渡带替换旧内容。
 * 包装一层 MarqueeInfoLine，超长文本的跑马灯与两端渐隐保持不变。
 */
@Composable
internal fun SweepInfoLine(
    text: String,
    fontSize: TextUnit,
    fontWeight: FontWeight,
    color: Color,
    modifier: Modifier = Modifier,
    textAlign: TextAlign = TextAlign.Center,
    // 首次出现也从空白扫掠揭示，供整页切入的头图标题复用
    revealOnFirstAppear: Boolean = false,
) {
    // 无旧文本可退场，首次直接以空文本起播揭示
    val initialReveal = shouldRevealOnFirstAppear(revealOnFirstAppear, text)
    var previousText by remember { mutableStateOf("") }
    var currentText by remember { mutableStateOf(text) }
    var revealPending by remember { mutableStateOf(initialReveal) }
    val progress = remember { Animatable(if (initialReveal) 0f else 1f) }

    LaunchedEffect(text) {
        val firstReveal = revealPending
        if (!firstReveal && text == currentText) return@LaunchedEffect
        revealPending = false
        previousText = if (firstReveal) "" else currentText
        currentText = text
        progress.snapTo(0f)
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = SWEEP_DURATION_MS, easing = LinearOutSlowInEasing),
        )
    }

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        // 读透明度放在 graphicsLayer 块内，只重绘不逐帧重组
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer { alpha = if (progress.value < 1f) 1f else 0f },
        ) {
            if (previousText.isNotEmpty()) {
                MarqueeInfoLine(
                    text = previousText,
                    fontSize = fontSize,
                    fontWeight = fontWeight,
                    color = color,
                    modifier = Modifier.fillMaxWidth().sweepMask(progress, revealNew = false),
                    textAlign = textAlign,
                )
            }
        }
        Box(modifier = Modifier.fillMaxWidth()) {
            MarqueeInfoLine(
                text = currentText,
                fontSize = fontSize,
                fontWeight = fontWeight,
                color = color,
                modifier = Modifier.fillMaxWidth().sweepMask(progress, revealNew = true),
                textAlign = textAlign,
            )
        }
    }
}
