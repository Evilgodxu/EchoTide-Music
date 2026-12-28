package com.yichao.evilgodxu.core.ui.plugin

import android.graphics.Bitmap
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yichao.evilgodxu.core.model.uiplugin.UiNode

internal val MonariaScanEase = CubicBezierEasing(0.65f, 0f, 0.35f, 1f)
private val ScanGrainAlphas = floatArrayOf(0.25f, 0.6f, 1f, 0.6f, 0.25f)

/**
 * 页面切换扫屏：旧页与新页各自以固定全尺寸铺满宿主，位置与测量约束永不改变，仅对绘制内容按扫描线做画布裁剪。
 * 新页绘制在旧页上层并裁取扫描线以上部分（clipRect bottom = p*h），旧页裁取扫描线以下部分（clipRect top = p*h），
 * 扫描线自上而下推进至屏幕底部，配合沿线 56dp 纸粒带完成换页，不出现子树重排、位移或离屏快照坐标偏移。
 *
 * 底部附属栏（RouteView children，如小播放器与底栏）遵循归属规则：
 * - 进出不显示底栏的页面（noBarsRoutes）时，底栏归属各页面内部并随扫屏一起出现或收起；
 * - 两个都显示底栏的页面互切时，底栏作为固定覆盖层保持原位，页面内以等高 Spacer 占位，页面高度不跳动。
 */
@Composable
internal fun RouteViewNode(node: UiNode, modifier: Modifier, env: UiRenderEnv, ctx: UiRenderContext) {
    val state by env.session.state.collectAsStateWithLifecycle()
    val targetRoute = state.stack.last().route
    var currentRoute by remember { mutableStateOf(targetRoute) }
    var settledRoute by remember { mutableStateOf(targetRoute) }
    var outgoingRoute by remember { mutableStateOf<String?>(null) }
    var scanProgress by remember { mutableFloatStateOf(1f) }
    var barsHeightPx by remember { mutableIntStateOf(0) }
    val grainTile = remember { createScanGrainTile() }

    val noBarsList = (evalBindingValue(node.prop("noBarsRoutes"), env, ctx) as? List<*>)?.mapNotNull { it as? String }.orEmpty()
    val barsNodes = node.children
    fun wantsBars(route: String) = barsNodes.isNotEmpty() && route !in noBarsList
    val steadyBars = wantsBars(targetRoute) && wantsBars(settledRoute)
    val pageBg = env.colorToken("colors.bg", Color(0xFFECEBE6))
    val barsDp = with(LocalDensity.current) { barsHeightPx.toDp() }

    LaunchedEffect(targetRoute) {
        if (targetRoute == currentRoute) {
            settledRoute = targetRoute
            return@LaunchedEffect
        }
        outgoingRoute = outgoingRoute ?: currentRoute
        currentRoute = targetRoute
        scanProgress = 0f
        // 先让新页完成一帧组合与测量，再从 0 推进扫描，避免第一帧露出未布局内容
        withFrameNanos { }
        animate(0f, 1f, animationSpec = tween(520, easing = MonariaScanEase)) { v, _ ->
            scanProgress = v
        }
        outgoingRoute = null
        scanProgress = 1f
        settledRoute = targetRoute
    }

    @Composable
    fun ColumnScope.BarsContent() {
        barsNodes.forEachIndexed { i, barNode ->
            key(i, barNode.type) {
                UiRenderNode(barNode, env, ctx.copy(depth = 0), columnScope = this@BarsContent)
            }
        }
    }

    @Composable
    fun PageSurface(route: String, surfaceModifier: Modifier = Modifier) {
        val pageNode = env.document.routes[route] ?: env.document.routes[env.document.startRoute]
        Box(modifier = surfaceModifier.fillMaxSize().background(pageBg)) {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxWidth().background(pageBg)) {
                    if (pageNode != null) UiRenderNode(pageNode, env, UiRenderContext(depth = 0))
                }
                if (wantsBars(route)) {
                    if (steadyBars) {
                        Spacer(Modifier.height(barsDp))
                    } else {
                        Column(
                            Modifier.fillMaxWidth().background(pageBg).onSizeChanged { barsHeightPx = it.height },
                            content = { BarsContent() },
                        )
                    }
                }
            }
        }
    }

    Box(modifier = modifier.fillMaxSize().clipToBounds()) {
        val outgoing = outgoingRoute
        val p = scanProgress
        if (outgoing != null) {
            // 旧页在下层保持静止，仅显示扫描线以下部分；新页在上层显示扫描线以上部分
            key(outgoing) {
                PageSurface(
                    route = outgoing,
                    surfaceModifier = Modifier.drawWithContent {
                        clipRect(top = size.height * p, bottom = size.height) {
                            this@drawWithContent.drawContent()
                        }
                    },
                )
            }
        }
        key(currentRoute) {
            PageSurface(
                route = currentRoute,
                surfaceModifier = if (outgoing != null) {
                    Modifier.drawWithContent {
                        clipRect(top = 0f, bottom = size.height * p) {
                            this@drawWithContent.drawContent()
                        }
                    }
                } else Modifier,
            )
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

        if (steadyBars) {
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(pageBg)
                    .onSizeChanged { barsHeightPx = it.height },
                content = { BarsContent() },
            )
        }
    }
}

internal fun scanEdgeFade(fromTop: Float, toBottom: Float, half: Float): Float {
    if (half <= 0f) return 1f
    fun smooth(x: Float): Float {
        val t = (x / half).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
    return smooth(fromTop) * smooth(toBottom)
}

internal fun createScanGrainTile(): androidx.compose.ui.graphics.ImageBitmap {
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
