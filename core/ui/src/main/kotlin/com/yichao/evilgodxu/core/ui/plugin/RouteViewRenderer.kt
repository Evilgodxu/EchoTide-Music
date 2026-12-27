package com.yichao.evilgodxu.core.ui.plugin

import android.graphics.Bitmap
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private val MonariaScanEase = CubicBezierEasing(0.65f, 0f, 0.35f, 1f)
private val ScanGrainAlphas = floatArrayOf(0.25f, 0.6f, 1f, 0.6f, 0.25f)

/**
 * 页面切换扫屏：旧页与新页同时存活，旧页绘制在独立离屏层并叠加在新页之上。
 * 扫描进度从 0（整屏旧页）连续推进到 1（旧页完全移出），不使用异步位图快照，
 * 从第一帧到最后一帧都不会露出新页或未合成空白，消除开头闪一下的问题。
 */
@Composable
internal fun RouteViewNode(modifier: Modifier, env: UiRenderEnv, ctx: UiRenderContext) {
    val state by env.session.state.collectAsStateWithLifecycle()
    val targetRoute = state.stack.last().route
    var currentRoute by remember { mutableStateOf(targetRoute) }
    var outgoingRoute by remember { mutableStateOf<String?>(null) }
    var scanProgress by remember { mutableFloatStateOf(1f) }
    val outgoingLayer = rememberGraphicsLayer()
    val grainTile = remember { createScanGrainTile() }

    LaunchedEffect(targetRoute) {
        if (targetRoute == currentRoute) return@LaunchedEffect
        // 连续快速切页时保留最底下那层用户正在看的旧页，不把只渲染了一帧的中间页当旧页
        outgoingRoute = outgoingRoute ?: currentRoute
        currentRoute = targetRoute
        scanProgress = 0f
        // 给新页两帧时间完成组合与离屏绘制，此期间 p=0 由旧页完整覆盖
        withFrameNanos { }
        withFrameNanos { }
        animate(0f, 1f, animationSpec = tween(520, easing = MonariaScanEase)) { v, _ ->
            scanProgress = v
        }
        outgoingRoute = null
        scanProgress = 1f
    }

    @Composable
    fun PageContent(route: String) {
        val pageNode = env.document.routes[route] ?: env.document.routes[env.document.startRoute]
        if (pageNode != null) UiRenderNode(pageNode, env, UiRenderContext(depth = 0))
    }

    Box(modifier = modifier.fillMaxSize().clipToBounds()) {
        Box(Modifier.fillMaxSize()) {
            key(currentRoute) { PageContent(currentRoute) }
        }

        val outgoing = outgoingRoute
        val p = scanProgress
        if (outgoing != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        outgoingLayer.record { this@drawWithContent.drawContent() }
                        val edgePx = (size.height * p).coerceIn(0f, size.height)
                        if (edgePx < size.height) {
                            clipRect(top = edgePx, bottom = size.height) {
                                drawLayer(outgoingLayer)
                            }
                        }
                    },
            ) {
                key(outgoing) { PageContent(outgoing) }
            }

            if (p < 1f) {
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
                        val brush = androidx.compose.ui.graphics.ShaderBrush(shader)
                        val stripH = bandPx / ScanGrainAlphas.size
                        for (i in ScanGrainAlphas.indices) {
                            drawRect(
                                brush = brush,
                                topLeft = Offset(0f, edge - bandPx / 2f + i * stripH),
                                size = Size(size.width, stripH),
                                alpha = ScanGrainAlphas[i] * fade,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun scanEdgeFade(fromTop: Float, toBottom: Float, half: Float): Float {
    if (half <= 0f) return 1f
    fun smooth(x: Float): Float {
        val t = (x / half).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
    return smooth(fromTop) * smooth(toBottom)
}

private fun createScanGrainTile(): androidx.compose.ui.graphics.ImageBitmap {
    val r = kotlin.random.Random(11)
    val n = 96
    val inkArgb = android.graphics.Color.argb(0xE1, 0x19, 0x19, 0x19)
    val paperArgb = android.graphics.Color.argb(0xEB, 0xEC, 0xEB, 0xE6)
    val px = IntArray(n * n) {
        val v = r.nextFloat()
        if (v < 0.24f) inkArgb else if (v < 0.42f) paperArgb else 0
    }
    return Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888).asImageBitmap()
}
