package com.yichao.evilgodxu.core.ui.plugin

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.pow

/**
 * 参考主题墨迹消散（inkMorph，静态平面分支）在 Android 13+ 的 AGSL 实现。
 *
 * 与旧版原地噪声阈值（[paperGrainMask]）的区别：
 * - 每层外扩一圈 bleed 画布，墨粒可以飞出元素矩形而不被层边界裁掉；
 * - 边缘墨粒朝最近边向外位移，位移量随元素尺寸（spread）与 `pow(v, 1.3)` 曲线变化；
 * - 离场层与进场层共用同一个噪声场并取互补阈值，颗粒此消彼长，不留空隙也不重叠；
 * - 进场层另有 [paperMorphArriveLag] 迟到系数，离场层到 [paperMorphGone] 阈值直接整层隐藏。
 * 旧系统的颗粒遮罩逻辑保留为回退。
 */

/** 文字与图片外扩画布的基准 dp（参考 MORPH_BLEED 与 `16.dp + 12.dp * spread` / `40.dp + 40.dp * spread`）。 */
internal fun paperMorphBleedDp(picture: Boolean, spread: Float): Float {
    val sp = spread.coerceIn(0f, 2f)
    return if (picture) 40f + 40f * sp else 16f + 12f * sp
}

/** 新墨迟到系数：文字 1.25、图片 1.04（tk = min(1, t * lag)）。 */
internal fun paperMorphArriveLag(picture: Boolean): Float = if (picture) 1.04f else 1.25f

/** 时间曲线：离场与进场都按 `t^1.3` 加速/减速。 */
internal fun paperMorphCurveT(v: Float): Float = v.coerceIn(0f, 1f).toDouble().pow(1.3).toFloat()

/** 进/离场层的颗粒保留进度 tk：离场用 t，进场用 min(1, t * lag)。 */
internal fun paperMorphTk(t: Float, leaving: Boolean, picture: Boolean): Float {
    val v = t.coerceIn(0f, 1f)
    return if (leaving) v else minOf(1f, v * paperMorphArriveLag(picture))
}

/**
 * 边缘墨粒的最大扩散半径（px，静态平面、无运动）：文字约 `2dp + 0.25 * 短边`，图片约 `0.08 * 短边`，
 * 乘以扩散范围后不超过外扩画布容量的 45%。
 */
internal fun paperMorphSpreadPx(
    picture: Boolean,
    elementWidth: Float,
    elementHeight: Float,
    spread: Float,
    padPx: Float,
    density: Float,
): Float {
    val shortSide = minOf(elementWidth, elementHeight).coerceAtLeast(1f)
    val base = if (picture) shortSide * 0.08f else 2f * density + shortSide * 0.25f
    return (base * spread.coerceIn(0f, 2f)).coerceAtMost(padPx * 0.45f)
}

/** 该层在 t 时刻是否已完全消失：离场层 t≥1；进场层 t*lag≥1（等不到进场的末帧就直接隐藏）。 */
internal fun paperMorphGone(leaving: Boolean, t: Float, picture: Boolean): Boolean {
    val v = t.coerceIn(0f, 1f)
    return v >= 1f || (!leaving && v * paperMorphArriveLag(picture) >= 1f)
}

/** 模糊半径（px）：文字 4.2v²+1.8v，图片按参考钳到 1.6dp 上限，避免大封面化成模糊色团。 */
internal fun paperMorphBlurPx(t: Float, picture: Boolean, density: Float, blur: Boolean): Float {
    if (!blur) return 0f
    val radius = (4.2f * t * t + 1.8f * t) * density
    return if (picture) minOf(radius, 1.6f * density) else radius
}

private fun smoothstepCpu(edge0: Float, edge1: Float, x: Float): Float {
    val u = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
    return u * u * (3f - 2f * u)
}

/** 与参考等价的进/离场曲线两端约束：t=0 完整，t=1 必定透明（gain 与 endFade 收尾）。 */
internal fun paperMorphGain(tk: Float): Float = 1f + 1.6f * tk.coerceIn(0f, 1f)

internal fun paperMorphEndFade(tk: Float): Float = 1f - smoothstepCpu(0.78f, 1f, tk.coerceIn(0f, 1f))

private object MorphApi33 {
    @Volatile
    var shader: RuntimeShader? = null

    @Volatile
    var failed: Boolean = false
}

/** 当前设备能否走 AGSL 墨迹过渡：需要 Android 13+ 且着色器编译成功。 */
internal fun paperMorphRuntimeAvailable(): Boolean = Build.VERSION.SDK_INT >= 33 && paperMorphShader() != null

private fun paperMorphShader(): RuntimeShader? {
    if (Build.VERSION.SDK_INT < 33) return null
    MorphApi33.shader?.let { return it }
    if (MorphApi33.failed) return null
    val made = runCatching { RuntimeShader(PAPER_MORPH_SKSL) }.getOrNull()
    if (made == null) MorphApi33.failed = true else MorphApi33.shader = made
    return made
}

/**
 * 让元素在布局上保持原尺寸与位置，但把绘制层向四周外扩 [pad]（供墨粒飞出）。
 * 用法：`Modifier.paperMorphBleed(pad).graphicsLayer { ... }.padding(pad)`。
 */
internal fun Modifier.paperMorphBleed(pad: Dp): Modifier = layout { measurable, constraints ->
    val px = pad.roundToPx()
    val inner = measurable.measure(
        Constraints(
            minWidth = constraints.minWidth + 2 * px,
            minHeight = constraints.minHeight + 2 * px,
            maxWidth = if (constraints.hasBoundedWidth) constraints.maxWidth + 2 * px else Constraints.Infinity,
            maxHeight = if (constraints.hasBoundedHeight) constraints.maxHeight + 2 * px else Constraints.Infinity,
        ),
    )
    layout((inner.width - 2 * px).coerceAtLeast(0), (inner.height - 2 * px).coerceAtLeast(0)) {
        inner.place(-px, -px)
    }
}

/**
 * 墨迹过渡层：外扩 bleed 后在绘制层上挂 AGSL RuntimeShader，按 [t]（0 完整，1 消失）逐帧更新参数。
 * Android 13 以下或着色器编译失败时原样返回，由调用方走旧的颗粒遮罩回退。
 */
@Composable
internal fun Modifier.paperInkMorphLayer(
    leaving: Boolean,
    picture: Boolean,
    grainScale: Float,
    blur: Boolean,
    t: () -> Float,
): Modifier {
    val available = remember { paperMorphRuntimeAvailable() }
    if (!available) return this
    val shader = paperMorphShader() ?: return this
    val spread = 1f
    val pad = paperMorphBleedDp(picture, spread).dp
    val cluster = grainScale.coerceIn(0.35f, 2f)
    return this
        .paperMorphBleed(pad)
        .graphicsLayer {
            val v = t()
            if (v <= 0f) {
                renderEffect = null
                alpha = 1f
                return@graphicsLayer
            }
            if (paperMorphGone(leaving, v, picture)) {
                renderEffect = null
                alpha = 0f
                return@graphicsLayer
            }
            alpha = 1f
            val padPx = pad.toPx()
            val width = size.width
            val height = size.height
            val w = (width - 2f * padPx).coerceAtLeast(1f)
            val h = (height - 2f * padPx).coerceAtLeast(1f)
            val elementSpread = paperMorphSpreadPx(picture, w, h, spread, padPx, density)
            val tt = paperMorphCurveT(v)
            val tk = paperMorphTk(v, leaving, picture)
            val gain = paperMorphGain(tk)
            val endFade = paperMorphEndFade(tk)
            val loX = padPx
            val loY = padPx
            val hiX = width - padPx
            val hiY = height - padPx
            val midX = (loX + hiX) * 0.5f
            val midY = (loY + hiY) * 0.5f
            val hsX = maxOf((hiX - loX) * 0.5f, 1f)
            val hsY = maxOf((hiY - loY) * 0.5f, 1f)
            val blurPx = paperMorphBlurPx(v, picture, density, blur)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                shader.setFloatUniform("frame", width, height, padPx, density)
                shader.setFloatUniform("morph", v, if (leaving) 1f else 0f, elementSpread, 0f)
                shader.setFloatUniform("pre0", tt, tk, gain, endFade)
                shader.setFloatUniform("pre1", 2.5f * density * cluster, 0.7f * density * cluster, 3.0f * density, 1f)
                // 图片是整块替换：边缘粒子几乎不抢跑、新图几乎不迟到，避免过渡中途露出大片纸底
                shader.setFloatUniform("pic", if (picture) 1.08f else 1.45f, if (picture) 0.35f else 1f)
                shader.setFloatUniform("layerBox", midX, midY, hsX, hsY)
                shader.setFloatUniform("layerRect", loX, loY, hiX, hiY)
                val fx = RenderEffect.createRuntimeShaderEffect(shader, "content")
                val chained = if (blurPx < 0.3f) {
                    fx
                } else {
                    RenderEffect.createChainEffect(
                        fx,
                        RenderEffect.createBlurEffect(blurPx, blurPx, android.graphics.Shader.TileMode.DECAL),
                    )
                }
                renderEffect = chained.asComposeRenderEffect()
                clip = true
                shape = PaperLayerShape
            }
        }
        .padding(pad)
}

/** 外扩后的整层矩形（默认层形状就是外扩矩形，单独给形状以便裁剪求值范围）。 */
private object PaperLayerShape : Shape {
    override fun createOutline(
        size: androidx.compose.ui.geometry.Size,
        layoutDirection: androidx.compose.ui.unit.LayoutDirection,
        density: androidx.compose.ui.unit.Density,
    ) = androidx.compose.ui.graphics.Outline.Rectangle(androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height))
}

// AGSL 静态单元素变体（无 parts、无运动），与参考主题的 grain/travelStatic 数值模型一致。
private const val PAPER_MORPH_SKSL = """
uniform shader content;
uniform float4 frame;
uniform float4 morph;
uniform float4 pre0;
uniform float4 pre1;
uniform float2 pic;
uniform float4 layerBox;
uniform float4 layerRect;
float hash(float2 g) { float3 p3 = fract(float3(g.xyx) * 0.1031); p3 += dot(p3, p3.yzx + 33.33); return fract((p3.x + p3.y) * p3.z); }
float vn(float2 x) {
    float2 i = floor(x); float2 f = fract(x); f = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + float2(1.0, 0.0)), f.x), mix(hash(i + float2(0.0, 1.0)), hash(i + float2(1.0, 1.0)), f.x), f.y);
}
float depthAt(float2 q, float2 lo, float2 hi, float2 hs) {
    float2 e = min(q - lo, hi - q);
    return clamp(min(e.x / hs.x, e.y / hs.y), 0.0, 1.0);
}
float2 travelStatic(float2 p, float2 lo, float2 hi, float2 mid, float2 hs, float spr, float r24, float hh, float tt) {
    float2 rel = p - mid;
    float2 ed = max(hs - abs(rel), float2(0.0)) + pre1.z;
    float2 ed2 = ed * ed;
    float2 e = sign(rel) / (ed2 * ed2);
    float2 n = e / max(length(e), 1e-30);
    float rim = 1.0 - depthAt(p, lo, hi, hs);
    float rimPow = pow(rim, 1.5);
    float go = spr * (0.12 + 0.88 * rimPow) * 1.9 * r24;
    float2 D = (n + float2(-n.y, n.x) * hh * 0.6) * go * tt;
    return p - D;
}
half4 grain(float2 p, float2 sxy, float2 lo, float2 hi, float2 hs, inout float nn) {
    half4 col = content.eval(sxy);
    float a = float(col.a);
    if (a < 0.004) return half4(0.0);
    if (nn < 0.0) {
        nn = 0.74 * hash(floor(p) + 71.3) + 0.26 * vn(p / pre1.y + float2(3.0, 9.0));
        if (morph.y > 0.5) nn = 1.0 - nn;
    }
    float rate = mix(pic.x, 1.0, smoothstep(0.0, 0.6, depthAt(sxy, lo, hi, hs))) * pre1.w;
    float tk = pre0.y;
    float keep = clamp(a * pre0.z, 0.0, 1.0) * clamp(1.0 - tk * rate, 0.0, 1.0) * pre0.w;
    if (a > 0.9863 && a < 0.9984) {
        if (keep <= nn) return half4(0.0);
        return half4(col.rgb / col.a * 0.996078, 0.996078);
    }
    float k = smoothstep(max(nn - 0.05, 0.0), nn + 0.05, keep);
    if (k <= 0.0) return half4(0.0);
    return half4(col.rgb / col.a, 1.0) * half(k);
}
half4 main(float2 p) {
    float inv = morph.y;
    float2 g = floor(p);
    float r = 0.25 * vn(p / pre1.x + float2(inv * 17.0, 3.0)) + 0.75 * hash(g);
    float r24 = pow(r, 2.4);
    float hh = hash(g + 5.3) - 0.5;
    float tt = pow(morph.x, 1.3);
    float nn = -1.0;
    float2 sxy = travelStatic(p, layerRect.xy, layerRect.zw, layerBox.xy, layerBox.zw, morph.z, r24, hh, tt);
    return grain(p, sxy, layerRect.xy, layerRect.zw, layerBox.zw, nn);
}
"""