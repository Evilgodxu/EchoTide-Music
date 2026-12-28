package com.yichao.evilgodxu.core.ui.plugin

import android.graphics.Bitmap
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.OverscrollFactory
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.core.model.uiplugin.UiNode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 插件列表手势：页面在边缘带阻尼跟随手指、松手临界阻尼回弹、甩动触边回弹（edgeBounce），
 * 边缘同步绘制双色墨粒波浪带（InkWaves）；顶部下拉超过阈值时触发下拉刷新并显示原版文案。
 */
internal class PaperInkOverscrollEffect(
    private val scope: CoroutineScope,
    private val refreshable: Boolean,
    private val onRefresh: () -> Unit,
) : OverscrollEffect {

    var offset by mutableFloatStateOf(0f)
        private set
    /** 最近一次拖动到过的上下界，供自动化测试确认两端都真正接入了越界手势。 */
    internal var minObservedOffset = 0f
        private set
    internal var maxObservedOffset = 0f
        private set
    internal var scrollDispatchCount = 0
        private set
    private var maxPx = 480f
    private var travelNow by mutableFloatStateOf(0f)
    private var peak = 0f
    private var top = true
    private var phase = 0f
    private var animJob: Job? = null
    private var refreshJob: Job? = null
    private var refreshing by mutableStateOf(false)
    private val impact = ImpactMeter()

    private val waveTile: Bitmap by lazy { createWaveTile() }
    private val waveShader = ImageShader(waveTile.asImageBitmap(), TileMode.Repeated, TileMode.Repeated)
    private val waveMatrix = android.graphics.Matrix()
    private val waveBrush = ShaderBrush(waveShader)

    override val isInProgress: Boolean
        get() = offset != 0f || animJob?.isActive == true || refreshing || travelNow in 0.0001f..0.9999f

    override val node: DelegatableNode = WaveDrawNode(this)

    private class WaveDrawNode(private val effect: PaperInkOverscrollEffect) : Modifier.Node(), DrawModifierNode {
        override fun ContentDrawScope.draw() {
            with(effect) {
                val density = this@draw.density
                maxPx = (size.height * 0.2f).coerceAtLeast(132f * density)
                val o = round(offset)
                if (o != 0f) {
                    drawContext.canvas.save()
                    drawContext.canvas.translate(0f, o)
                    drawContent()
                    drawContext.canvas.restore()
                } else {
                    drawContent()
                }
                val out = maxPx * 0.45f
                if (abs(o) > abs(peak)) peak = o
                if (o != 0f) top = o > 0f
                val t = travelNow
                val strength = maxOf(abs(o) / out, abs(peak) / out * (1f - t)).coerceIn(0f, 1f)
                if (strength <= 0.01f) return
                val band = 44f * density * (0.5f + strength)
                val shift = band * (0.15f + t * 1.6f)
                waveMatrix.setTranslate(phase, if (top) shift else -shift)
                waveShader.setLocalMatrix(waveMatrix)
                val rows = 6
                for (i in 0 until rows) {
                    val f = i / rows.toFloat()
                    val y0 = if (top) shift * 0.3f + f * band else size.height - shift * 0.3f - (f + 1f / rows) * band
                    val a = strength * (1f - f) * (0.55f + 0.45f * sin(phase * 0.02f + f * 6f))
                    clipRect(top = y0, bottom = y0 + band / rows) {
                        drawRect(waveBrush, alpha = a.coerceIn(0f, 0.85f))
                    }
                }
            }
        }
    }

    override fun applyToScroll(delta: Offset, source: NestedScrollSource, performScroll: (Offset) -> Offset): Offset {
        scrollDispatchCount++
        val user = source == NestedScrollSource.UserInput
        if (user && !refreshing && animJob?.isActive == true) {
            animJob?.cancel()
            animJob = null
        }
        var d = delta.y
        if (user && offset != 0f && sign(d) != sign(offset)) {
            val relax = if (abs(d) > abs(offset)) -offset else d
            offset += relax
            d -= relax
        }
        val consumed = performScroll(Offset(delta.x, d))
        if (user && offset != 0f && consumed.y != 0f && !refreshing && animJob?.isActive != true) offset = 0f
        val left = d - consumed.y
        if (user && left != 0f && !refreshing) {
            val k = (1f - abs(offset) / maxPx).coerceIn(0f, 1f) * 0.45f
            offset = (offset + left * k).coerceIn(-maxPx, maxPx)
            minObservedOffset = minOf(minObservedOffset, offset)
            maxObservedOffset = maxOf(maxObservedOffset, offset)
            animJob?.cancel()
            travelNow = 0f
            peak = offset
            phase += left * 0.6f
        }
        if (!user) impact.frame(d, left)
        return Offset(delta.x, if (user) delta.y else delta.y - left)
    }

    override suspend fun applyToFling(velocity: Velocity, performFling: suspend (Velocity) -> Velocity) {
        impact.reset()
        val pullThreshold = pullThresholdPx
        if (refreshable && !refreshing && offset >= pullThreshold) {
            startRefresh()
            return
        }
        if (abs(offset) < 1f) offset = 0f
        if (offset != 0f || refreshing) {
            val from = offset
            val target = if (refreshing) pullHoldPx else 0f
            animJob?.cancel()
            animJob = scope.launch {
                startWaveRun()
                try {
                    val v = velocity.y * 0.35f
                    animate(from, target, initialVelocity = if (refreshing) 0f else v, animationSpec = spring(dampingRatio = 1f, stiffness = Spring.StiffnessMediumLow)) { x, _ ->
                        offset = if (sign(from - target) == 0f || sign(x - target) == sign(from - target)) x else target
                    }
                    offset = target
                } finally {
                    endWaveRun()
                }
            }
            if (!refreshing && sign(velocity.y) != sign(from)) performFling(velocity).let { }
            return
        }
        performFling(velocity).let { }
        val hit = impact.hit
        if (hit != 0f && abs(hit) >= 250f) {
            animJob?.cancel()
            animJob = scope.launch {
                startWaveRun()
                try {
                    edgeBounce(hit, maxPx * 0.45f) { offset = it }
                } finally {
                    endWaveRun()
                }
            }
        }
    }

    var pullThresholdPx = 160f
    var pullHoldPx = 124f
    val isRefreshing: Boolean get() = refreshing

    private fun startRefresh() {
        if (refreshJob?.isActive == true || refreshing) return
        refreshJob = scope.launch {
            refreshing = true
            animJob?.cancel()
            animJob = null
            onRefresh()
            // 先停住一小段展示「正在刷新…」，再弹簧收回
            try {
                animate(offset, pullHoldPx, animationSpec = tween(180)) { v, _ -> offset = v }
                offset = pullHoldPx
                delay(850)
            } finally {
                refreshing = false
                startWaveRun()
                try {
                    val from = offset
                    animate(from, 0f, animationSpec = spring(dampingRatio = 1f, stiffness = Spring.StiffnessMediumLow)) { x, _ ->
                        offset = if (sign(x) == sign(from)) x else 0f
                    }
                    offset = 0f
                } finally {
                    endWaveRun()
                }
            }
        }
    }

    private suspend fun startWaveRun() {
        travelNow = 0f
        peak = offset
        animate(0f, 1f, animationSpec = tween(520)) { v, _ ->
            travelNow = v
            phase += 2.5f
        }
    }

    private fun endWaveRun() {
        travelNow = 0f
        peak = 0f
    }

    private suspend fun edgeBounce(velocity: Float, maxOutPx: Float, onValue: (Float) -> Unit) {
        if (abs(velocity) < 250f || maxOutPx <= 1f) return
        val stiffness = 180f
        val w = sqrt(stiffness)
        val v0 = (velocity * 0.5f).coerceIn(-maxOutPx * w, maxOutPx * w)
        animate(0f, 0f, initialVelocity = v0, animationSpec = spring(dampingRatio = 1f, stiffness = stiffness)) { x, _ ->
            onValue(if (sign(x) == sign(v0)) x else 0f)
        }
        onValue(0f)
    }

    private class ImpactMeter {
        private var lastT = 0L
        private var lastV = 0f
        var hit = 0f
            private set

        fun reset() {
            lastT = 0L
            lastV = 0f
            hit = 0f
        }

        fun frame(delta: Float, left: Float) {
            val now = System.nanoTime()
            val dt = if (lastT == 0L) 1f / 60f else ((now - lastT) / 1e9f).coerceIn(1f / 240f, 0.1f)
            lastT = now
            val v = delta / dt
            if (left != 0f && hit == 0f) {
                hit = if (abs(lastV) > abs(v) && sign(lastV) == sign(left)) lastV else v
            }
            lastV = v
        }
    }
}

@Composable
internal fun PaperOverscrollBox(
    node: UiNode,
    env: UiRenderEnv,
    ctx: UiRenderContext,
    fontFamily: FontFamily,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val mu = env.colorToken("colors.mu", Color(0xFF6E6D68))
    val refreshActions = node.events["onRefresh"]
    val refreshable = !refreshActions.isNullOrEmpty()
    val overscrollEnabled = evalBindingValue(node.prop("overscroll"), env, ctx)?.let { boolValue(it, true) } ?: true

    var latestOnRefresh by remember { mutableStateOf<() -> Unit>({}) }
    latestOnRefresh = {
        val actions = refreshActions
        if (!actions.isNullOrEmpty()) env.dispatch(actions, ctx.extras)
    }
    PaperOverscrollContainer(
        refreshable = refreshable,
        overscrollEnabled = overscrollEnabled,
        fontFamily = fontFamily,
        mu = mu,
        onRefresh = { latestOnRefresh() },
        modifier = modifier,
        content = content,
    )
}

/**
 * 列表外层的纸墨越界容器。必须同时把效果登记为 LocalOverscrollFactory：
 * 滚动容器只从该 CompositionLocal 取效果并挂载绘制节点，单独 Modifier.overscroll(effect) 不会被手势调用。
 */
@Composable
internal fun PaperOverscrollContainer(
    refreshable: Boolean,
    overscrollEnabled: Boolean,
    fontFamily: FontFamily,
    mu: Color,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    onEffectCreated: (PaperInkOverscrollEffect) -> Unit = {},
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    var latestOnRefresh by remember { mutableStateOf(onRefresh) }
    latestOnRefresh = onRefresh
    val effect = remember(scope, refreshable) {
        PaperInkOverscrollEffect(scope, refreshable) { latestOnRefresh() }.also(onEffectCreated)
    }
    effect.pullThresholdPx = with(density) { 56.dp.toPx() }
    effect.pullHoldPx = with(density) { 42.dp.toPx() }
    val factory = remember(effect) {
        object : OverscrollFactory {
            override fun createOverscrollEffect(): OverscrollEffect = effect
            override fun equals(other: Any?): Boolean = other === this
            override fun hashCode(): Int = System.identityHashCode(this)
        }
    }

    val body: @Composable () -> Unit = {
        Box(modifier = modifier.fillMaxWidth().clipToBounds()) {
            val pullPx = effect.offset.coerceAtLeast(0f)
            if (effect.isRefreshing || pullPx > 4f) {
                Box(
                    modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().height(46.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    val label = when {
                        effect.isRefreshing -> "正在刷新…"
                        pullPx >= effect.pullThresholdPx -> "松开刷新"
                        else -> "下拉刷新"
                    }
                    BasicText(text = label, style = TextStyle(color = mu, fontSize = 11.sp, fontFamily = fontFamily))
                }
            }
            Box(modifier = Modifier.fillMaxSize()) {
                content()
            }
        }
    }
    if (overscrollEnabled) {
        CompositionLocalProvider(LocalOverscrollFactory provides factory) { body() }
    } else {
        body()
    }
}

private fun createWaveTile(): Bitmap {
    val r = kotlin.random.Random(31)
    val n = 64
    val ink = android.graphics.Color.argb(255, 25, 25, 25)
    val px = IntArray(n * n) { if (r.nextFloat() < 0.42f) ink else 0 }
    return Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888)
}
