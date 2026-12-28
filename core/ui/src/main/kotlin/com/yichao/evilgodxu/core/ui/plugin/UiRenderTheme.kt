package com.yichao.evilgodxu.core.ui.plugin

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.yichao.evilgodxu.core.model.uiplugin.UiBinding
import com.yichao.evilgodxu.core.model.uiplugin.UiNode
import com.yichao.evilgodxu.core.model.uiplugin.resolvePathValue
import com.yichao.evilgodxu.core.ui.AppIcons
import kotlin.math.roundToInt

@Stable
internal class UiRenderEnv(
    val document: com.yichao.evilgodxu.core.model.uiplugin.UiPluginDocument,
    val bridge: UiHostBridge,
    val session: UiSessionController,
    val stateMaps: Map<String, SnapshotStateMap<String, Any?>>,
    val fonts: Map<String, FontFamily>,
    val dispatch: (List<com.yichao.evilgodxu.core.model.uiplugin.UiActionSpec>, Map<String, Any?>) -> Unit,
    val hostViews: Map<String, @Composable (onClose: () -> Unit) -> Unit> = emptyMap(),
) {
    fun token(key: String, fallback: String = ""): String = document.tokens[key] ?: fallback

    fun colorToken(key: String, fallback: Color): Color =
        parseUiColor(document.tokens[key], fallback)
}

internal data class UiRenderContext(
    val extras: Map<String, Any?> = emptyMap(),
    val depth: Int = 0,
)


internal fun evalBindingValue(
    binding: UiBinding?,
    env: UiRenderEnv,
    ctx: UiRenderContext,
): Any? {
    if (binding == null) return null
    return binding.evaluate { segments -> resolveRenderPath(segments, env.stateMaps, ctx.extras) }
}

internal fun resolveRenderPath(
    segments: List<String>,
    stateMaps: Map<String, SnapshotStateMap<String, Any?>>,
    extras: Map<String, Any?>,
): Any? {
    if (segments.isEmpty()) return null
    val first = segments.first()
    val rest = segments.drop(1)
    if (first in extras) {
        val base = extras[first]
        return if (rest.isEmpty()) base else resolvePathValue(base, rest)
    }
    val scopeMap = stateMaps[first] ?: return null
    if (rest.isEmpty()) return scopeMap.toMap()
    val firstValue = scopeMap[rest.first()]
    return if (rest.size == 1) firstValue else resolvePathValue(firstValue, rest.drop(1))
}

internal fun strValue(v: Any?, default: String = ""): String = when (v) {
    null -> default
    is Double -> if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()
    is Float -> if (v % 1.0f == 0f) v.toLong().toString() else v.toString()
    else -> v.toString()
}

internal fun numValue(v: Any?, default: Float = 0f): Float = when (v) {
    is Number -> v.toFloat()
    is String -> v.removeSuffix("dp").removeSuffix("sp").toFloatOrNull() ?: default
    is Boolean -> if (v) 1f else 0f
    else -> default
}

internal fun boolValue(v: Any?, default: Boolean = false): Boolean = when (v) {
    is Boolean -> v
    is Number -> v.toFloat() != 0f
    is String -> v.equals("true", ignoreCase = true)
    else -> default
}

internal fun parseUiColor(value: Any?, fallback: Color): Color {
    if (value is Color) return value
    if (value is Long || value is Int) return Color((value as Number).toInt())
    val raw = (value as? String)?.trim() ?: return fallback
    parseHexUiColor(raw)?.let { return it }
    return when (raw.lowercase()) {
        "transparent" -> Color.Transparent
        "black" -> Color.Black
        "white" -> Color.White
        else -> fallback
    }
}

private fun parseHexUiColor(raw: String): Color? {
    if (!raw.startsWith('#')) return null
    val hex = raw.substring(1)
    if (hex.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) return null
    val v = hex.toLongOrNull(16) ?: return null
    return when (hex.length) {
        3 -> {
            val r = ((v shr 8) and 0xF) * 17
            val g = ((v shr 4) and 0xF) * 17
            val b = (v and 0xF) * 17
            Color((0xFF000000L or (r shl 16) or (g shl 8) or b).toInt())
        }
        6 -> Color((0xFF000000L or v).toInt())
        8 -> Color(v.toInt())
        else -> null
    }
}

internal fun dpValue(v: Any?, default: Float = 0f): Float = numValue(v, default).coerceAtLeast(0f)

private fun edgeInsets(value: Any?): PaddingValues? {
    if (value is Number || value is String) {
        val d = dpValue(value, 0f).dp
        return PaddingValues(d)
    }
    val map = value as? Map<*, *> ?: return null
    val h = dpValue(map["horizontal"], 0f)
    val v = dpValue(map["vertical"], 0f)
    val start = dpValue(map["start"] ?: map["left"] ?: map["startOrLeft"], h)
    val end = dpValue(map["end"] ?: map["right"] ?: map["endOrRight"], h)
    val top = dpValue(map["top"], v)
    val bottom = dpValue(map["bottom"], v)
    return PaddingValues(start.dp, top.dp, end.dp, bottom.dp)
}

@Composable
internal fun Modifier.buildLayoutModifier(
    evaluatedLayout: Map<String, Any?>,
    alpha: Float,
    background: Color,
    borderColor: Color,
    borderWidth: Float,
    cornerRadius: Float,
    clip: Boolean,
    rowScope: RowScope?,
    columnScope: ColumnScope?,
    boxScope: BoxScope?,
): Modifier {
    var m: Modifier = this
    edgeInsets(evaluatedLayout["margin"])?.let { m = m.padding(it) }
    // 系统安全区先于尺寸与权重测量扣除，避免 fillMaxSize 子节点压到手势条/状态栏
    // 沉浸式隐藏系统状态栏时 statusBars 高度为 0，并入 displayCutout 才能避开摄像头挖孔
    val statusBand = boolValue(evaluatedLayout["statusBand"], false)
    if (boolValue(evaluatedLayout["statusBarsPadding"], false) && !statusBand) {
        m = m.windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout))
    }
    if (boolValue(evaluatedLayout["navigationBarsPadding"], false)) m = m.navigationBarsPadding()

    val width = evaluatedLayout["width"]
    val height = evaluatedLayout["height"]
    val fillMaxSize = boolValue(evaluatedLayout["fillMaxSize"], false)
    val fillW = boolValue(evaluatedLayout["fillMaxWidth"], false)
    val fillH = boolValue(evaluatedLayout["fillMaxHeight"], false)

    if (fillMaxSize) m = m.fillMaxSize()
    if (fillW) m = m.fillMaxWidth()
    if (fillH) m = m.fillMaxHeight()

    val weight = evaluatedLayout["weight"]?.let { numValue(it, 0f) }?.takeIf { it > 0f }
    if (weight != null) {
        val fill = boolValue(evaluatedLayout["weightFill"], true)
        if (rowScope != null) m = with(rowScope) { m.weight(weight, fill) }
        else if (columnScope != null) m = with(columnScope) { m.weight(weight, fill) }
    }

    when (width) {
        is Number -> m = m.width(width.toFloat().coerceAtLeast(0f).dp)
        is String -> if (width == "fill") m = m.fillMaxWidth()
    }
    when (height) {
        is Number -> m = m.height(height.toFloat().coerceAtLeast(0f).dp)
        is String -> if (height == "fill") m = m.fillMaxHeight()
    }
    evaluatedLayout["minWidth"]?.let { m = m.widthIn(min = dpValue(it).dp) }
    evaluatedLayout["minHeight"]?.let { m = m.heightIn(min = dpValue(it).dp) }
    evaluatedLayout["maxWidth"]?.let { m = m.widthIn(max = dpValue(it, 10000f).dp) }
    evaluatedLayout["maxHeight"]?.let { m = m.heightIn(max = dpValue(it, 10000f).dp) }
    evaluatedLayout["aspectRatio"]?.let { r -> numValue(r).takeIf { v -> v > 0f }?.let { m = m.aspectRatio(it) } }

    if (alpha < 0.999f) m = m.alpha(alpha.coerceIn(0f, 1f))
    val shape = RoundedCornerShape(cornerRadius.coerceAtLeast(0f).dp)
    if (clip || cornerRadius > 0f) m = m.clip(shape)
    if (background.alpha > 0f) m = m.background(background, shape)
    if (borderWidth > 0f) m = m.border(borderWidth.dp, borderColor, shape)
    if (statusBand) {
        val d = LocalDensity.current
        val view = LocalView.current
        val containerW = LocalWindowInfo.current.containerSize.width
        val w = if (view.width > 0) view.width else containerW
        val topInsetPx = WindowInsets.statusBarsIgnoringVisibility.getTop(d)
        val bandHeight = with(d) { maxOf(26.dp.toPx(), topInsetPx.toFloat()).toDp() }
        m = m.height(bandHeight)
        var padL = 22.dp
        var padR = 22.dp
        val extra = 6.dp
        view.rootWindowInsets?.displayCutout?.boundingRects.orEmpty().forEach { r ->
            if (r.top <= 0 && w > 0) {
                if (r.centerX() < w / 3f) {
                    padL = maxOf(padL, with(d) { r.right.toDp() } + extra)
                } else if (r.centerX() > w * 2f / 3f) {
                    padR = maxOf(padR, with(d) { (w - r.left).toDp() } + extra)
                }
            }
        }
        val basePad = edgeInsets(evaluatedLayout["padding"])
        m = m.padding(
            PaddingValues(
                start = padL,
                top = basePad?.calculateTopPadding() ?: 0.dp,
                end = padR,
                bottom = basePad?.calculateBottomPadding() ?: 0.dp,
            ),
        )
    } else {
        edgeInsets(evaluatedLayout["padding"])?.let { m = m.padding(it) }
    }

    val align = evaluatedLayout["align"] as? String
    if (align != null && boxScope != null) {
        m = with(boxScope) { m.align(parseAlignment(align)) }
    }
    return m
}


fun parseAlignment(name: String): Alignment = when (name.lowercase()) {
    "topstart", "topleft" -> Alignment.TopStart
    "topcenter", "top" -> Alignment.TopCenter
    "topend", "topright" -> Alignment.TopEnd
    "centerstart", "left", "centerleft" -> Alignment.CenterStart
    "center", "centre" -> Alignment.Center
    "centerend", "right", "centerright" -> Alignment.CenterEnd
    "bottomstart", "bottomleft" -> Alignment.BottomStart
    "bottomcenter", "bottom" -> Alignment.BottomCenter
    "bottomend", "bottomright" -> Alignment.BottomEnd
    else -> Alignment.TopStart
}

internal fun parseHorizontalAlignment(name: Any?): Alignment.Horizontal = when (strValue(name, "start").lowercase()) {
    "center", "centre" -> Alignment.CenterHorizontally
    "end", "right" -> Alignment.End
    else -> Alignment.Start
}

internal fun parseVerticalAlignment(name: Any?): Alignment.Vertical = when (strValue(name, "top").lowercase()) {
    "center", "centre" -> Alignment.CenterVertically
    "bottom", "end" -> Alignment.Bottom
    else -> Alignment.Top
}

internal fun horizontalArrangement(value: Any?, spacingDp: Float): Arrangement.Horizontal = when (strValue(value, "start").lowercase()) {
    "center", "centre" -> Arrangement.Center
    "end", "right" -> Arrangement.End
    "spacebetween" -> Arrangement.SpaceBetween
    "spacearound" -> Arrangement.SpaceAround
    "spaceevenly" -> Arrangement.SpaceEvenly
    "spacedby" -> Arrangement.spacedBy(spacingDp.dp)
    else -> if (spacingDp > 0f) Arrangement.spacedBy(spacingDp.dp) else Arrangement.Start
}

internal fun verticalArrangement(value: Any?, spacingDp: Float): Arrangement.Vertical = when (strValue(value, "top").lowercase()) {
    "center", "centre" -> Arrangement.Center
    "bottom", "end" -> Arrangement.Bottom
    "spacebetween" -> Arrangement.SpaceBetween
    "spacearound" -> Arrangement.SpaceAround
    "spaceevenly" -> Arrangement.SpaceEvenly
    "spacedby" -> Arrangement.spacedBy(spacingDp.dp)
    else -> if (spacingDp > 0f) Arrangement.spacedBy(spacingDp.dp) else Arrangement.Top
}

internal fun fontWeightOf(value: Any?): FontWeight = when (val n = numValue(value, 400f).roundToInt()) {
    in 700..1000 -> FontWeight.Bold
    in 600..699 -> FontWeight.SemiBold
    in 500..599 -> FontWeight.Medium
    in 300..399 -> FontWeight.Light
    else -> FontWeight.Normal
}

internal fun fontFamilyOf(env: UiRenderEnv, value: Any?): FontFamily {
    val key = strValue(value, "default")
    env.fonts[key]?.let { return it }
    return when (key.lowercase()) {
        "serif" -> FontFamily.Serif
        "sans", "sansserif" -> FontFamily.SansSerif
        "mono", "monospace" -> FontFamily.Monospace
        else -> env.fonts["serif"] ?: FontFamily.Default
    }
}

// 96x96 低频纸墨密度 tile：低频起伏 0.72..1 + 少量针孔
internal fun paperAlphaTile(): Bitmap {
    val size = 96
    val grid = 24
    val random = kotlin.random.Random(7)
    val low = FloatArray(grid * grid) { 0.72f + random.nextFloat() * 0.28f }
    val pixels = IntArray(size * size)
    for (y in 0 until size) {
        val fy = y * grid / size.toFloat()
        val y0 = fy.toInt() % grid
        val y1 = (y0 + 1) % grid
        val ty = fy - fy.toInt()
        for (x in 0 until size) {
            val fx = x * grid / size.toFloat()
            val x0 = fx.toInt() % grid
            val x1 = (x0 + 1) % grid
            val tx = fx - fx.toInt()
            val top = low[y0 * grid + x0] * (1 - tx) + low[y0 * grid + x1] * tx
            val bottom = low[y1 * grid + x0] * (1 - tx) + low[y1 * grid + x1] * tx
            var alpha = (top * (1 - ty) + bottom * ty).coerceIn(0.65f, 1f)
            if (random.nextFloat() < 0.035f) alpha *= 0.45f
            val a = (alpha * 255).roundToInt().coerceIn(0, 255)
            pixels[y * size + x] = (a shl 24)
        }
    }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
}

private val paperBrushCache = HashMap<Pair<Int, Int>, ShaderBrush>()
private var cachedAlphaValues: IntArray? = null

internal fun paperTextBrush(density: Float, color: Color): ShaderBrush = synchronized(paperBrushCache) {
    val alphaValues = cachedAlphaValues ?: IntArray(96 * 96) { 255 }.also { full ->
        // 用与纸纹一致的概率分布填充 alpha（重建小矩阵，与色值无关可跨颜色复用）
        val size = 96
        val grid = 24
        val random = kotlin.random.Random(7)
        val low = FloatArray(grid * grid) { 0.72f + random.nextFloat() * 0.28f }
        for (y in 0 until size) {
            val fy = y * grid / size.toFloat()
            val y0 = fy.toInt() % grid
            val y1 = (y0 + 1) % grid
            val ty = fy - fy.toInt()
            for (x in 0 until size) {
                val fx = x * grid / size.toFloat()
                val x0 = fx.toInt() % grid
                val x1 = (x0 + 1) % grid
                val tx = fx - fx.toInt()
                val top = low[y0 * grid + x0] * (1 - tx) + low[y0 * grid + x1] * tx
                val bottom = low[y1 * grid + x0] * (1 - tx) + low[y1 * grid + x1] * tx
                var alpha = (top * (1 - ty) + bottom * ty).coerceIn(0.65f, 1f)
                if (random.nextFloat() < 0.035f) alpha *= 0.45f
                full[y * size + x] = (alpha * 255).toInt().coerceIn(0, 255)
            }
        }
    }
    cachedAlphaValues = alphaValues
    val colorKey = (color.value.toInt())
    val key = (density * 100).roundToInt() to colorKey
    paperBrushCache.getOrPut(key) {
        val rgb = color.copy(alpha = 1f).value.toInt() and 0x00FFFFFF
        val pixels = IntArray(alphaValues.size) { i ->
            (((alphaValues[i] * color.alpha).toInt().coerceIn(0, 255)) shl 24) or rgb
        }
        val bitmap = Bitmap.createBitmap(pixels, 96, 96, Bitmap.Config.ARGB_8888).asImageBitmap()
        if (paperBrushCache.size > 16) paperBrushCache.clear()
        ShaderBrush(ImageShader(bitmap, TileMode.Repeated, TileMode.Repeated))
    }
}

internal fun iconFor(name: String): ImageVector = when (name.lowercase()) {
    "play", "playarrow" -> AppIcons.PlayArrow
    "pause" -> AppIcons.Pause
    "next", "skipnext" -> AppIcons.SkipNext
    "previous", "prev", "skipprevious" -> AppIcons.SkipPrevious
    "queue", "queuemusic", "playlist" -> AppIcons.QueueMusic
    "repeat", "repeatall" -> AppIcons.Repeat
    "repeatone" -> AppIcons.RepeatOne
    "shuffle" -> AppIcons.Shuffle
    "favorite", "heart", "favoriteborder" -> AppIcons.FavoriteBorder
    "favoritefill", "favoritefilled", "liked" -> AppIcons.Favorite
    "search" -> AppIcons.Search
    "settings", "gear" -> AppIcons.Settings
    "close", "clear" -> AppIcons.Close
    "more", "morevert" -> AppIcons.MoreVert
    "back", "chevronleft" -> AppIcons.ChevronLeft
    "forward", "chevronright" -> AppIcons.KeyboardArrowRight
    "arrowback" -> AppIcons.ArrowBack
    "timer", "alarm", "sleep" -> AppIcons.Timer
    "equalizer", "spectrum" -> AppIcons.Equalizer
    "edit" -> AppIcons.Edit
    "folder", "local" -> AppIcons.Folder
    "person", "user", "artist" -> AppIcons.Person
    "album" -> AppIcons.Album
    "storage" -> AppIcons.Storage
    "add", "plus" -> AppIcons.Add
    "check" -> AppIcons.Check
    "history" -> AppIcons.History
    "musicnote", "music" -> AppIcons.MusicNote
    "refresh" -> AppIcons.Refresh
    "sort" -> extraIcon("Sort", "M3 18h6v-2H3v2zM3 6v2h18V6H3zm0 7h12v-2H3v2z")
    "lyrics" -> extraIcon("Lyrics", "M6 3h12v2H6V3zm0 4h12v2H6V7zm0 4h7v2H6v-2z")
    "share" -> extraIcon("Share", "M18 16.08c-.76 0-1.44.3-1.96.77L8.91 12.7c.05-.23.09-.46.09-.7s-.04-.47-.09-.7l7.05-4.11c.54.5 1.25.81 2.04.81 1.66 0 3-1.34 3-3s-1.34-3-3-3-3 1.34-3 3c0 .24.04.47.09.7L8.04 9.81C7.5 9.31 6.79 9 6 9c-1.66 0-3 1.34-3 3s1.34 3 3 3c.79 0 1.5-.31 2.04-.81l7.12 4.16c-.05.21-.08.43-.08.65 0 1.61 1.31 2.92 2.92 2.92s2.92-1.31 2.92-2.92-1.31-2.92-2.92-2.92z")
    "chevrondown", "collapse" -> extraIcon("ChevronDown", "M7.41 7.84L12 12.42l4.59-4.58L18 9.25l-6 6-6-6z")
    "info", "audiinfo", "audioinfo" -> extraIcon("Info", "M11 17h2v-6h-2v6zm1-15C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm0 18c-4.41 0-8-3.59-8-8s3.59-8 8-8 8 3.59 8 8-3.59 8-8 8zm-1-12h2V6h-2v2z")
    "link", "chain", "cable" -> extraIcon("Link", "M3.9 12c0-1.71 1.39-3.1 3.1-3.1h4V7H7c-2.76 0-5 2.24-5 5s2.24 5 5 5h4v-1.9H7c-1.71 0-3.1-1.39-3.1-3.1zM8 13h8v-2H8v2zm9-6h-4v1.9h4c1.71 0 3.1 1.39 3.1 3.1s-1.39 3.1-3.1 3.1h-4V17h4c2.76 0 5-2.24 5-5s-2.24-5-5-5z")
    else -> AppIcons.MusicNote
}

private fun extraIcon(name: String, path: String): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
        addPath(pathData = addPathNodes(path), fill = SolidColor(Color.Black))
    }.build()

internal fun currentTrackIdFromState(env: UiRenderEnv): Long? =
    (env.stateMaps["player"]?.get("currentTrackId") as? Number)?.toLong()
        ?: (env.stateMaps["player"]?.get("id") as? Number)?.toLong()

internal fun defaultTokenColor(env: UiRenderEnv, key: String, fallbackHex: String): Color =
    parseUiColor(env.document.tokens[key] ?: fallbackHex, Color.Unspecified)
