package com.yichao.evilgodxu.core.ui.plugin

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

private val BranchScanGrainAlphas = floatArrayOf(0.25f, 0.6f, 1f, 0.6f, 0.25f)

/**
 * 分支切换扫屏：新分支自上而下覆盖旧分支，沿线铺 56dp 纸粒带，节奏与页面扫屏一致。
 * 分支内容始终全尺寸参与测量，扫屏只裁剪画布绘制，切换中途不打断内部列表状态。
 */
@Composable
internal fun PaperScanBranchSwitch(
    showFirst: Boolean,
    modifier: Modifier = Modifier,
    firstContent: @Composable () -> Unit,
    secondContent: @Composable () -> Unit,
) {
    var currentBranch by remember { mutableStateOf(showFirst) }
    var outgoingBranch by remember { mutableStateOf<Boolean?>(null) }
    val progress = remember { Animatable(1f) }
    val grainTile = remember { createScanGrainTile() }

    LaunchedEffect(showFirst) {
        if (currentBranch == showFirst) return@LaunchedEffect
        outgoingBranch = currentBranch
        currentBranch = showFirst
        progress.snapTo(0f)
        try {
            progress.animateTo(1f, tween(520, easing = MonariaScanEase))
        } finally {
            outgoingBranch = null
        }
    }

    Box(modifier = modifier, content = {
        val outgoing = outgoingBranch
        val p = progress.value
        if (outgoing != null) {
            Box(
                Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        clipRect(top = size.height * p, bottom = size.height) {
                            this@drawWithContent.drawContent()
                        }
                    },
            ) {
                if (outgoing) firstContent() else secondContent()
            }
        }
        Box(
            Modifier
                .fillMaxSize()
                .drawWithContent {
                    if (outgoing != null) {
                        clipRect(top = 0f, bottom = size.height * p) {
                            this@drawWithContent.drawContent()
                        }
                    } else {
                        this@drawWithContent.drawContent()
                    }
                },
        ) {
            if (currentBranch) firstContent() else secondContent()
        }

        if (outgoing != null && p > 0f && p < 1f) {
            val bandPx = with(LocalDensity.current) { 56.dp.toPx() }
            Canvas(Modifier.fillMaxSize()) {
                val edge = size.height * p
                val fade = scanEdgeFade(edge, size.height - edge, bandPx / 2f)
                if (fade > 0f) {
                    val idx = (p * 9f).toInt().coerceIn(0, 9)
                    val jitter = kotlin.random.Random(idx)
                    val shader = ImageShader(grainTile, TileMode.Repeated, TileMode.Repeated).also { s ->
                        val m = android.graphics.Matrix()
                        m.setTranslate(jitter.nextInt(48).toFloat(), jitter.nextInt(48).toFloat())
                        s.setLocalMatrix(m)
                    }
                    val brush = ShaderBrush(shader)
                    val stripH = bandPx / BranchScanGrainAlphas.size
                    for (i in BranchScanGrainAlphas.indices) {
                        drawRect(
                            brush = brush,
                            topLeft = Offset(0f, edge - bandPx / 2f + i * stripH),
                            size = Size(size.width, stripH),
                            alpha = BranchScanGrainAlphas[i] * fade,
                        )
                    }
                }
            }
        }
    })
}
