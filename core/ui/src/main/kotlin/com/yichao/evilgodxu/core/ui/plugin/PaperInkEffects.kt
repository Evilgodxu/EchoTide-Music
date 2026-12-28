package com.yichao.evilgodxu.core.ui.plugin

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Shader
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Paint as ComposePaint
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.round
import kotlin.random.Random

/**
 * 参考主题的按压反馈：从手指触点向外扩散的墨粒网点波，而非 Material 波纹。
 */
public fun Modifier.paperInkPress(
    enabled: Boolean,
    interactionSource: MutableInteractionSource,
    color: Color,
): Modifier = this.then(PaperInkPressElement(enabled, interactionSource, color))

private data class PaperInkPressElement(
    val enabled: Boolean,
    val interactionSource: MutableInteractionSource,
    val color: Color,
) : ModifierNodeElement<PaperInkPressNode>() {
    override fun create(): PaperInkPressNode = PaperInkPressNode(enabled, interactionSource, color)

    override fun update(node: PaperInkPressNode) {
        node.enabled = enabled
        node.color = color
        if (node.interactionSource !== interactionSource) {
            node.interactionSource = interactionSource
            node.observeInteractions()
        }
    }

    override fun InspectorInfo.inspectableProperties() = Unit
}

private class PaperInkPressNode(
    var enabled: Boolean,
    var interactionSource: MutableInteractionSource,
    var color: Color,
) : Modifier.Node(), DrawModifierNode {
    private val level = Animatable(0f)
    private val grow = Animatable(0f)
    private var origin: Offset = Offset.Unspecified
    private var pressedAtMs: Long = 0L
    private var pressJob: Job? = null
    private var releaseJob: Job? = null
    private var observeJob: Job? = null

    override fun onAttach() {
        observeInteractions()
    }

    fun observeInteractions() {
        if (!isAttached) return
        observeJob?.cancel()
        releaseJob?.cancel()
        pressJob?.cancel()
        observeJob = coroutineScope.launch {
            interactionSource.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> {
                        pressedAtMs = System.currentTimeMillis()
                        releaseJob?.cancel()
                        pressJob?.cancel()
                        origin = interaction.pressPosition
                        pressJob = coroutineScope.launch {
                            level.snapTo(1f)
                            grow.snapTo(0f)
                            grow.animateTo(1f, tween(450, easing = FastOutSlowInEasing))
                        }
                    }
                    is PressInteraction.Release, is PressInteraction.Cancel -> {
                        releaseJob?.cancel()
                        releaseJob = coroutineScope.launch {
                            val elapsed = System.currentTimeMillis() - pressedAtMs
                            val holdLeft = (160L - elapsed).coerceAtLeast(0L)
                            if (holdLeft > 0L) delay(holdLeft)
                            level.animateTo(0f, tween(320))
                        }
                    }
                }
            }
        }
    }

    override fun onDetach() {
        observeJob?.cancel()
        pressJob?.cancel()
        releaseJob?.cancel()
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        val lv = level.value
        if (enabled && lv > 0f) {
            drawInkPressMark(color, lv, grow.value, if (origin.isSpecified) origin else center, size)
        }
    }
}

private val inkPressGrainBrush: ShaderBrush by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
    val n = 64
    val px = IntArray(n * n)
    val rng = Random(7)
    for (i in px.indices) px[i] = if (rng.nextFloat() < 0.52f) 0xFF000000.toInt() else 0
    val bmp = Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888)
    ShaderBrush(ImageShader(bmp.asImageBitmap(), TileMode.Repeated, TileMode.Repeated))
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawInkPressMark(
    fg: Color,
    level: Float,
    grow: Float,
    o: Offset,
    box: Size,
) {
    val w = box.width
    val h = box.height
    clipRect(0f, 0f, w, h) {
        fun d(x: Float, y: Float) = hypot(x - o.x, y - o.y)
        val far = maxOf(maxOf(d(0f, 0f), d(w, 0f)), maxOf(d(0f, h), d(w, h)))
        val r = far * (0.15f + 0.85f * grow)
        if (r < 1f) return@clipRect
        drawCircle(fg.copy(alpha = 0.07f * level), r, o)
        val c = drawContext.canvas
        c.saveLayer(Rect(0f, 0f, w, h), ComposePaint())
        drawCircle(
            Brush.radialGradient(
                0f to fg.copy(alpha = 0.16f * level),
                0.55f to fg.copy(alpha = 0.34f * level),
                0.86f to fg.copy(alpha = 0.62f * level),
                1f to fg.copy(alpha = 0f),
                center = o,
                radius = r,
            ),
            r,
            o,
        )
        drawRect(inkPressGrainBrush, topLeft = Offset.Zero, size = box, blendMode = BlendMode.DstIn)
        c.restore()
    }
}

/**
 * 与参考主题颗粒遮罩一致的 256 可平铺噪声：按阈值把整像素或保留或抹除，做纯颗粒显影/消散而非普通透明度淡化。
 */
private object PaperGrainMask {
    private const val N = 256
    private val shaders = HashMap<Int, BitmapShader>()
    private val paint = Paint().apply {
        isFilterBitmap = false
        xfermode = android.graphics.PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }

    private fun hash(x: Float, y: Float): Float {
        fun fr(v: Float) = v - floor(v)
        var a = fr(x * 0.1031f)
        var b = fr(y * 0.1031f)
        var c = fr(x * 0.1031f)
        val d = a * (b + 33.33f) + b * (c + 33.33f) + c * (a + 33.33f)
        a += d
        b += d
        c += d
        return fr((a + b) * c)
    }

    private fun shader(d07: Float): BitmapShader = shaders.getOrPut((d07 * 20f).toInt()) {
        val cells = maxOf(4, round(N / d07.coerceAtLeast(0.5f)).toInt())
        fun lat(i: Int, j: Int) = hash(Math.floorMod(i, cells).toFloat() + 3f, Math.floorMod(j, cells).toFloat() + 9f)
        val px = IntArray(N * N)
        for (y in 0 until N) for (x in 0 until N) {
            val u = (x + 0.5f) * cells / N
            val v = (y + 0.5f) * cells / N
            val i = floor(u).toInt()
            val j = floor(v).toInt()
            var fx = u - i
            var fy = v - j
            fx = fx * fx * (3f - 2f * fx)
            fy = fy * fy * (3f - 2f * fy)
            val top = lat(i, j) + (lat(i + 1, j) - lat(i, j)) * fx
            val bottom = lat(i, j + 1) + (lat(i + 1, j + 1) - lat(i, j + 1)) * fx
            val n = 0.74f * hash(x + 71.3f, y + 71.3f) + 0.26f * (top + (bottom - top) * fy)
            px[y * N + x] = round(n.coerceIn(0f, 1f) * 255f).toInt() shl 24
        }
        val b = Bitmap.createBitmap(px, N, N, Bitmap.Config.ARGB_8888)
        BitmapShader(b, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }

    fun mask(canvas: android.graphics.Canvas, w: Float, h: Float, keep: Float, inv: Boolean, d07: Float) {
        val cut = ceil((if (inv) 1f - keep else keep) * 255f - 1e-3f)
        val m = if (inv) floatArrayOf(0f, 0f, 0f, 256f, -256f * cut + 256f) else floatArrayOf(0f, 0f, 0f, -256f, 256f * cut)
        paint.shader = shader(d07)
        paint.colorFilter = ColorMatrixColorFilter(
            floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f) + m,
        )
        canvas.drawRect(0f, 0f, w, h, paint)
    }
}

private val grainLayerPaint by lazy(LazyThreadSafetyMode.NONE) { ComposePaint() }

internal fun Modifier.paperGrainMask(
    keep: () -> Float,
    leaving: Boolean,
    grainScale: Float = 1f,
): Modifier = this.drawWithContent {
    val k = keep().coerceIn(0f, 1f)
    if (k >= 0.999f) {
        drawContent()
        return@drawWithContent
    }
    if (k <= 0.001f) return@drawWithContent
    drawIntoCanvas { c ->
        c.saveLayer(Rect(Offset.Zero, size), grainLayerPaint)
        drawContent()
        PaperGrainMask.mask(
            canvas = c.nativeCanvas,
            w = size.width,
            h = size.height,
            keep = k,
            inv = leaving,
            d07 = 0.7f * density * grainScale.coerceIn(0.35f, 2f),
        )
        c.restore()
    }
}

internal fun paperInkMorphBlurDp(defocus: Float): Float {
    val v = defocus.coerceIn(0f, 1f)
    return 4.2f * v * v + 1.8f * v
}

/** 旧内容离场颗粒保留比例：从 1 线性散到 0。 */
internal fun paperMorphKeepOut(progress: Float, picture: Boolean): Float =
    (1f - progress.coerceIn(0f, 1f)).coerceIn(0f, 1f)

/**
 * 新内容进场颗粒保留比例：新墨略滞后于旧墨散去（文字滞后系数 1.25，图片 1.04），
 * 避免一开始两张完整字图或封面叠在一起重影。
 */
internal fun paperMorphKeepIn(progress: Float, picture: Boolean): Float {
    val p = progress.coerceIn(0f, 1f)
    val arriveLag = if (picture) 1.04f else 1.25f
    val tk = ((1f - p) * arriveLag).coerceIn(0f, 1f)
    return (1f - tk).coerceIn(0f, 1f)
}

/** 墨迹过渡失焦半径：文字峰值 6dp；图片按参考上限压到 1.6dp，避免封面化成模糊色团。 */
internal fun paperMorphBlurDp(progress: Float, picture: Boolean): Float {
    val r = paperInkMorphBlurDp(progress)
    return if (picture) minOf(r, 1.6f) else r
}

/**
 * 参考主题 Refresh 的颗粒消散替换动画：旧内容颗粒散去的同时新内容在互补墨粒位置上聚合显影，结束后无额外图层开销。
 */
@Composable
internal fun <T : Any> PaperGrainRefresh(
    target: T,
    modifier: Modifier = Modifier,
    targetKey: Any = target,
    durationMs: Int = 460,
    easing: Easing = CubicBezierEasing(0.42f, 0f, 0.58f, 1f),
    contentAlignment: Alignment = Alignment.Center,
    grainScale: Float = 1f,
    blur: Boolean = false,
    picture: Boolean = false,
    content: @Composable (T) -> Unit,
) {
    var incoming by remember { mutableStateOf(target) }
    var outgoing by remember { mutableStateOf<T?>(null) }
    var hasOutgoing by remember { mutableStateOf(false) }
    val progress = remember { Animatable(1f) }
    val lastKey = remember { mutableStateOf(targetKey) }
    val lastTarget = remember { mutableStateOf(target) }

    LaunchedEffect(target) {
        if (lastTarget.value == target) return@LaunchedEffect
        lastTarget.value = target
        val keyChanged = lastKey.value != targetKey
        lastKey.value = targetKey
        if (!keyChanged) {
            incoming = target
            return@LaunchedEffect
        }
        outgoing = incoming
        incoming = target
        hasOutgoing = true
        try {
            progress.snapTo(0f)
            progress.animateTo(1f, tween(durationMs, easing = easing))
        } finally {
            hasOutgoing = false
            outgoing = null
            // 连续快速切换会打断上一段过渡：进度停在中间时离场层已卸载、进场层只显了一半颗粒，
            // 会出现一两帧接近空白。这里立刻补齐到完全显示当前内容，下一段过渡再从完整状态出发。
            if (progress.value < 1f) {
                withContext(NonCancellable) { progress.snapTo(1f) }
            }
        }
    }

    Box(modifier = modifier, contentAlignment = contentAlignment) {
        // 叠层须按内容收缩：fillMaxSize 会在未指定高度的外层 Box 内撑满父容器剩余高度，挤占同列后续兄弟节点
        val runtime = remember { paperMorphRuntimeAvailable() }
        val prev = outgoing
        val p = progress.value
        if (hasOutgoing && prev != null) {
            if (runtime) {
                // Android 13+：参考主题的 AGSL 粒子散射（外扩 bleed、边缘位移、互补颗粒），旧遮罩仅作低版本回退
                Box(
                    Modifier.paperInkMorphLayer(
                        leaving = true,
                        picture = picture,
                        grainScale = grainScale,
                        blur = blur,
                    ) { progress.value },
                    contentAlignment = contentAlignment,
                ) { content(prev) }
            } else {
                val vOut = p
                val outBlur = if (blur && vOut > 0.01f) {
                    Modifier.blur(paperMorphBlurDp(vOut, picture).coerceAtLeast(0.05f).dp, BlurredEdgeTreatment.Unbounded)
                } else {
                    Modifier
                }
                Box(
                    Modifier
                        .then(outBlur)
                        .paperGrainMask(
                            keep = { paperMorphKeepOut(progress.value, picture) },
                            leaving = true,
                            grainScale = grainScale,
                        ),
                    contentAlignment = contentAlignment,
                ) { content(prev) }
            }
        }
        val vIn = 1f - p
        if (runtime) {
            Box(
                Modifier.paperInkMorphLayer(
                    leaving = false,
                    picture = picture,
                    grainScale = grainScale,
                    blur = blur,
                ) { 1f - progress.value },
                contentAlignment = contentAlignment,
            ) { content(incoming) }
        } else {
            val inBlur = if (blur && vIn > 0.01f) {
                Modifier.blur(paperMorphBlurDp(vIn, picture).coerceAtLeast(0.05f).dp, BlurredEdgeTreatment.Unbounded)
            } else {
                Modifier
            }
            Box(
                Modifier
                    .then(inBlur)
                    .paperGrainMask(
                        keep = { paperMorphKeepIn(progress.value, picture) },
                        leaving = false,
                        grainScale = grainScale,
                    ),
                contentAlignment = contentAlignment,
            ) { content(incoming) }
        }
    }
}
