package com.yichao.evilgodxu.ui.component

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal val LIST_EDGE_FADE_TOP_DP = 20.dp
internal val LIST_EDGE_FADE_BOTTOM_DP = 28.dp

/**
 * 列表上下边缘平滑渐隐：五次方缓动 DstIn 蒙层只调内容透明度，深浅主题均不叠色带。
 * 调用方给列表配置对应上下的 contentPadding，静止时首末条目停在渐隐带外，滚动进出时才渐隐。
 */
internal fun Modifier.verticalListEdgeFade(
    top: Dp = LIST_EDGE_FADE_TOP_DP,
    bottom: Dp = LIST_EDGE_FADE_BOTTOM_DP,
): Modifier = drawWithCache {
    val topPx = top.toPx()
    val bottomPx = bottom.toPx()
    onDrawWithContent {
        drawIntoCanvas { canvas -> canvas.saveLayer(Rect(Offset.Zero, size), Paint()) }
        drawContent()
        if (size.height > 0f) {
            val topEnd = (topPx / size.height).coerceIn(0f, 0.5f)
            val bottomStart = (1f - bottomPx / size.height).coerceIn(0.5f, 1f)
            if (topEnd > 0f) {
                drawRect(
                    brush = edgeFadeInBrush(Color.Black, topEnd),
                    size = size,
                    blendMode = BlendMode.DstIn,
                )
            }
            if (bottomStart < 1f) {
                drawRect(
                    brush = coverFadeBrush(Color.Black, bottomStart, 1f),
                    size = size,
                    blendMode = BlendMode.DstIn,
                )
            }
        }
        drawIntoCanvas { canvas -> canvas.restore() }
    }
}
