package com.yichao.evilgodxu.core.ui.plugin

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.LayoutCoordinates
import kotlin.math.roundToInt

/** 整屏墨粉着色器所在根节点的布局坐标：封面据此换算自己在根节点里的矩形并登记给 [PaperTonerCoverRects]。 */
internal val LocalPaperTonerRoot = compositionLocalOf<LayoutCoordinates?> { null }

/**
 * 复刻参考主题的墨粉颗粒层：纸张底色保持不变，深色墨迹（文字、图标、线条、按钮）叠加
 * 碳粉密度起伏（0.7..1.0 双线性低频噪声）与约 4% 针孔，消除纯平数字黑字的干净感。
 * Android 13+ 使用 RuntimeShader，与参考主题 TrueScreen 的 inkTexture 同一模型。
 *
 * 封面图片必须原样通过：参考主题里图片带 noToner 标记，整屏着色器跳过图片像素；
 * 宿主整屏是一层效果，图片的 254/255 alpha 标记合成到不透明纸底上就变成 1，单靠标记无法跳过，
 * 因此改由宿主登记封面矩形，着色器对矩形内的像素直接返回原色，避免纸色正片叠底之外的二次褪色与颗粒。
 */
@Composable
internal fun Modifier.paperTonerSurface(paperColor: Color): Modifier {
    if (android.os.Build.VERSION.SDK_INT < 33) return this
    return this.graphicsLayer {
        // 读取版本号：封面位置/数量变化时重建效果，其余帧复用缓存
        val version = PaperTonerCoverRects.version
        val key = paperColor.toArgb() * 31 + version
        val cached = sharedTonerEffect
        val effect = if (cached != null && sharedTonerEffectKey == key) {
            cached
        } else {
            createTonerRenderEffect(paperColor, PaperTonerCoverRects.snapshot()).also {
                sharedTonerEffect = it
                sharedTonerEffectKey = key
            }
        }
        renderEffect = effect
        clip = true
    }
}

private var sharedTonerEffect: androidx.compose.ui.graphics.RenderEffect? = null
private var sharedTonerEffectKey: Int = 0

/** 宿主层登记的封面矩形（根节点局部 px），最多 4 个，供整屏墨粉着色器跳过。 */
internal object PaperTonerCoverRects {
    private const val MAX_RECTS = 4
    private val rects = java.util.concurrent.ConcurrentHashMap<Any, androidx.compose.ui.geometry.Rect>()

    var version by mutableIntStateOf(0)
        private set

    fun set(owner: Any, rect: androidx.compose.ui.geometry.Rect) {
        val previous = rects.put(owner, rect)
        if (previous != rect) version++
    }

    fun remove(owner: Any) {
        if (rects.remove(owner) != null) version++
    }

    fun snapshot(): List<androidx.compose.ui.geometry.Rect> = rects.values.take(MAX_RECTS)

    internal fun snapshotOwnersForTest(): Set<Any> = rects.keys.toSet()
}

@androidx.annotation.RequiresApi(33)
private fun createTonerRenderEffect(
    paperColor: Color,
    coverRects: List<androidx.compose.ui.geometry.Rect>,
) =
    android.graphics.RenderEffect.createRuntimeShaderEffect(
        android.graphics.RuntimeShader(TONER_SKSL).apply {
            val tile = sharedTonerTileBitmap()
            setInputShader(
                "toner",
                android.graphics.BitmapShader(
                    tile,
                    android.graphics.Shader.TileMode.REPEAT,
                    android.graphics.Shader.TileMode.REPEAT,
                ),
            )
            setColorUniform("paper", paperColor.copy(alpha = 1f).toArgb())
            val values = FloatArray(16)
            coverRects.forEachIndexed { index, rect ->
                val base = index * 4
                values[base] = rect.left
                values[base + 1] = rect.top
                values[base + 2] = rect.right
                values[base + 3] = rect.bottom
            }
            setFloatUniform("coverRects", values)
            setFloatUniform("coverCount", coverRects.size.toFloat())
        },
        "content",
    ).asComposeRenderEffect()

private var sharedTonerTile: Bitmap? = null

private fun sharedTonerTileBitmap(): Bitmap = sharedTonerTile ?: run {
    val r = java.util.Random(7)
    val n = 24
    val lo = FloatArray(n * n) { 0.7f + r.nextFloat() * 0.3f }
    val size = 96
    val px = IntArray(size * size) { i ->
        val x = i % size
        val y = i / size
        val fx = x * n / size.toFloat()
        val fy = y * n / size.toFloat()
        val x0 = fx.toInt() % n
        val y0 = fy.toInt() % n
        val x1 = (x0 + 1) % n
        val y1 = (y0 + 1) % n
        val tx = fx - fx.toInt()
        val ty = fy - fy.toInt()
        val v = (lo[y0 * n + x0] * (1f - tx) + lo[y0 * n + x1] * tx) * (1f - ty) +
            (lo[y1 * n + x0] * (1f - tx) + lo[y1 * n + x1] * tx) * ty
        val a = (if (r.nextFloat() < 0.04f) v * 0.4f else v).coerceIn(0f, 1f)
        android.graphics.Color.argb((a * 255f).roundToInt(), 0, 0, 0)
    }
    Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888).also { sharedTonerTile = it }
}

private const val TONER_SKSL = """
uniform shader content;
uniform shader toner;
layout(color) uniform half4 paper;
uniform float4 coverRects[4];
uniform float coverCount;
float lumG(float3 c) { return dot(pow(max(c, float3(0.0)), float3(1.0 / 2.2)), float3(0.299, 0.587, 0.114)); }
bool marked(float a) { return a > 0.9863 && a < 0.9984; }
half4 main(float2 p) {
    half4 c = content.eval(p);
    // 封面矩形内原样返回：封面只做参考的调色矩阵 + 纸色/纸纤维正片叠底，不再被墨粉层二次褪色与打点
    for (int i = 0; i < 4; i++) {
        if (float(i) >= coverCount) break;
        float4 r = coverRects[i];
        if (p.x >= r.x && p.x <= r.z && p.y >= r.y && p.y <= r.w) return c;
    }
    if (c.a == 0.0) return half4(paper.rgb, 1.0);
    if (marked(float(c.a))) return c;
    if (c.a == 1.0 && c.rgb == paper.rgb) return half4(paper.rgb, 1.0);
    float3 col = float3(c.rgb) + float3(paper.rgb) * (1.0 - float(c.a));
    float d = clamp(1.0 - lumG(col) / max(lumG(float3(paper.rgb)), 0.001), 0.0, 1.0);
    if (d <= 0.03) return half4(half3(col), 1.0);
    float n = float(toner.eval(p).a);
    float k = mix(1.0, n, smoothstep(0.03, 0.4, d) * (0.75 + 0.25 * smoothstep(0.3, 0.7, d)));
    return half4(half3(mix(float3(paper.rgb), col, k)), 1.0);
}
"""

private val inkGlyphBrushCache = HashMap<Int, ShaderBrush>()

/**
 * 参考 InkText 的字形墨粉笔刷：用 96px 墨粉密度 tile 的 alpha 乘上文字颜色的 alpha，再以 Repeated 平铺填进字形。
 * 字形因此带低频浓淡起伏与针孔，而不是纯平色块。
 */
internal fun paperInkGlyphBrush(color: Color): ShaderBrush {
    val key = color.toArgb()
    synchronized(inkGlyphBrushCache) {
        inkGlyphBrushCache[key]?.let { return it }
    }
    val tile = sharedTonerTileBitmap()
    val w = tile.width
    val h = tile.height
    val src = IntArray(w * h)
    tile.getPixels(src, 0, w, 0, 0, w, h)
    val argb = color.toArgb()
    val colorAlpha = (argb ushr 24) and 0xff
    val rgb = argb and 0x00ffffff
    val px = IntArray(w * h) { i ->
        val a = ((src[i] ushr 24) and 0xff) * colorAlpha / 255
        (a shl 24) or rgb
    }
    val bmp = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888).asImageBitmap()
    return ShaderBrush(ImageShader(bmp, TileMode.Repeated, TileMode.Repeated)).also {
        synchronized(inkGlyphBrushCache) { inkGlyphBrushCache[key] = it }
    }
}

private var sharedFiberBrush: ShaderBrush? = null

/** 128px 纸纤维灰度砖（亮度 241..255），以 Multiply 叠在封面上形成纸纤维积墨感。 */
internal fun paperFiberBrush(): ShaderBrush = sharedFiberBrush ?: run {
    val r = kotlin.random.Random(23)
    val n = 128
    val px = IntArray(n * n) {
        val v = r.nextFloat()
        val g = (255 - (if (v < 0.5f) v * 22f else 11f + (v - 0.5f) * 6f)).toInt()
        (0xff shl 24) or (g shl 16) or (g shl 8) or g
    }
    val bmp = Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888).asImageBitmap()
    ShaderBrush(ImageShader(bmp, TileMode.Repeated, TileMode.Repeated)).also { sharedFiberBrush = it }
}

/**
 * 封面纸感处理：纸色与纸纤维正片叠底，并在独立离屏层打上 254/255 alpha 标记，
 * 让整屏墨粉着色器跳过封面原色（对应参考主题 coverSurface + noToner）。
 */
internal fun Modifier.paperCoverSurface(paper: Color, enabled: Boolean): Modifier =
    this
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            if (enabled) {
                drawRect(color = paper, blendMode = BlendMode.Multiply)
                drawRect(brush = paperFiberBrush(), blendMode = BlendMode.Multiply)
            }
            drawRect(color = Color.Black.copy(alpha = 254f / 255f), blendMode = BlendMode.DstIn)
        }

/** 仅给占位图标记跳过墨粉层，避免纸灰底被二次正片叠底压暗。 */
internal fun Modifier.paperTonerMark(): Modifier =
    this
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            drawRect(color = Color.Black.copy(alpha = 254f / 255f), blendMode = BlendMode.DstIn)
        }
