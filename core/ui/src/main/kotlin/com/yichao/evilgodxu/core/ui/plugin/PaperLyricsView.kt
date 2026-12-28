package com.yichao.evilgodxu.core.ui.plugin

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import com.yichao.evilgodxu.core.model.LyricLine
import com.yichao.evilgodxu.core.model.lyricEndLeadMs
import com.yichao.evilgodxu.core.model.lyricWordEnds
import com.yichao.evilgodxu.core.model.uiplugin.UiActionSpec
import com.yichao.evilgodxu.core.model.uiplugin.UiBinding
import com.yichao.evilgodxu.core.model.uiplugin.UiNode
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun PaperLyricsNode(
    node: UiNode,
    env: UiRenderEnv,
    ctx: UiRenderContext,
    modifier: Modifier,
    fontFamily: FontFamily,
) {
    val lyrics by env.bridge.lyrics.collectAsStateWithLifecycle()
    val positionHolder = remember { mutableLongStateOf(env.bridge.lyricPositionMsProvider()) }
    LaunchedEffect(lyrics.trackId, lyrics.isPlaying, lyrics.lines) {
        positionHolder.longValue = env.bridge.lyricPositionMsProvider()
        if (lyrics.isPlaying) {
            while (isActive) {
                androidx.compose.runtime.withFrameMillis {
                    positionHolder.longValue = env.bridge.lyricPositionMsProvider()
                }
            }
        }
    }

    val currentIndex by remember(lyrics.lines) {
        derivedStateOf { findLyricIndexAt(lyrics.lines, positionHolder.longValue) }
    }
    val anchor = numValue(evalBindingValue(node.prop("anchor"), env, ctx), 0.5f).coerceIn(0.1f, 0.9f)
    val centered = evalBindingValue(node.prop("centered"), env, ctx)?.let { boolValue(it, true) } ?: true
    val fontSizeSp = numValue(evalBindingValue(node.prop("fontSizeSp"), env, ctx), 23f)
    val lineSpacing = numValue(evalBindingValue(node.prop("lineSpacing"), env, ctx), 18f)
    val showTranslation = evalBindingValue(node.prop("showTranslation"), env, ctx)?.let { boolValue(it, true) } ?: true
    val draggable = evalBindingValue(node.prop("draggable"), env, ctx)?.let { boolValue(it, true) } ?: true
    val fg = parseUiColor(evalBindingValue(node.prop("color"), env, ctx), env.colorToken("colors.fg", Color(0xFF191919)))
    val mu = env.colorToken("colors.mu", Color(0xFF6E6D68))
    val mu2 = env.colorToken("colors.mu2", Color(0xFFA5A39D))
    val bg = env.colorToken("colors.bg", Color(0xFFECEBE6))

    if (lyrics.lines.isEmpty()) {
        val text = when {
            lyrics.loading -> "正在加载…"
            lyrics.failed -> "歌词加载失败"
            lyrics.trackId == null -> "暂无播放曲目"
            else -> "暂无歌词"
        }
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            BasicText(text, style = TextStyle(color = mu, fontSize = 18.sp, fontFamily = fontFamily, fontWeight = FontWeight.Medium))
        }
        return
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize().clipToBounds()) {
        val listState = rememberLazyListState()
        val topSpace = maxHeight * anchor
        val density = LocalDensity.current
        val topSpacePx = with(density) { topSpace.toPx() }.toInt()
        val hasIntro = (lyrics.lines.firstOrNull()?.timeMs ?: 0L) > 0L
        val introStep by remember(lyrics.lines) {
            derivedStateOf { introCountInStep(lyrics.lines, positionHolder.longValue) }
        }
        val cur = if (introStep != null) -1 else currentIndex
        val dragged by listState.interactionSource.collectIsDraggedAsState()
        var browsing by remember { mutableStateOf(false) }
        LaunchedEffect(dragged, listState.isScrollInProgress) {
            if (dragged) browsing = true
            else if (browsing && !listState.isScrollInProgress) {
                delay(3000)
                browsing = false
            }
        }
        var placed by remember(lyrics.trackId) { mutableStateOf(false) }
        LaunchedEffect(lyrics.lines, cur, browsing) {
            if (lyrics.lines.isEmpty() || browsing) return@LaunchedEffect
            val target = (cur + 1).coerceAtLeast(0)
            // 先定位到目标行量出实际高度，再按半行高把当前行中心（或行顶）对齐到锚点
            fun halfPx(): Int = if (centered) {
                (listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }?.size ?: 0) / 2
            } else {
                0
            }
            if (!placed) {
                listState.scrollToItem(target)
                listState.scrollToItem(target, halfPx())
                placed = true
                return@LaunchedEffect
            }
            val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }
            if (info != null) {
                listState.animateScrollBy(
                    (info.offset + halfPx()).toFloat(),
                    tween(durationMillis = 600, easing = CubicBezierEasing(0.3f, 0f, 0.2f, 1f)),
                )
            } else {
                listState.animateScrollToItem(target, halfPx())
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    drawRect(
                        brush = Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.13f to Color.Black,
                            0.87f to Color.Black,
                            1f to Color.Transparent,
                            startY = 0f,
                            endY = size.height,
                        ),
                        blendMode = BlendMode.DstIn,
                    )
                },
            userScrollEnabled = draggable,
            contentPadding = PaddingValues(top = topSpace, bottom = maxHeight),
        ) {
            val lines = lyrics.lines
            // 倒数圆点槽位在整首歌内保持固定 40dp 高度，首句开始后不塌缩，避免把下方歌词猛拉上去
            item(key = "paper_intro_dots") {
                Box(
                    Modifier.fillMaxWidth().height(if (hasIntro) 40.dp else 0.dp).padding(start = 26.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    val step = introStep
                    if (step != null) {
                        androidx.compose.foundation.Canvas(Modifier.size(width = 44.dp, height = 16.dp)) {
                            val r = 3.5.dp.toPx()
                            val cy = size.height / 2f
                            val stroke = androidx.compose.ui.graphics.drawscope.Stroke(1.2.dp.toPx())
                            for (i in 0 until 3) {
                                val cx = r + i * 12.dp.toPx()
                                if (i <= step) drawCircle(mu, radius = r, center = Offset(cx, cy))
                                else drawCircle(mu, radius = r, center = Offset(cx, cy), style = stroke)
                            }
                        }
                    }
                }
            }
            items(
                count = lines.size,
                key = { index -> "${lines[index].timeMs}-$index" },
            ) { index ->
                val line = lines[index]
                val nextTime = lines.getOrNull(index + 1)?.timeMs ?: (line.timeMs + 3000L)
                PaperLyricLine(
                    line = line,
                    nextTimeMs = nextTime,
                    positionHolder = positionHolder,
                    isCurrent = index == cur,
                    distance = index - cur,
                    browsing = browsing,
                    fontFamily = fontFamily,
                    fontSizeSp = fontSizeSp,
                    lineGap = lineSpacing,
                    mu = mu,
                    mu2 = mu2,
                    fg = fg,
                    translation = if (showTranslation) line.translation else null,
                    onSeek = {
                        val custom = node.events["onLineTap"]
                        if (!custom.isNullOrEmpty()) {
                            env.dispatch(custom, ctx.extras + ("event" to mapOf("timeMs" to line.timeMs, "text" to line.text)))
                        } else {
                            env.dispatch(
                                listOf(UiActionSpec("lyrics.seekLine", mapOf("timeMs" to UiBinding.Const(line.timeMs)))),
                                ctx.extras,
                            )
                        }
                    },
                )
            }
        }

        if (browsing) {
            val aimedIndex by remember(lyrics.lines, currentIndex, topSpacePx) {
                derivedStateOf {
                    val infos = listState.layoutInfo.visibleItemsInfo.filter { it.index > 0 }
                    val hit = infos.firstOrNull { it.offset <= 0 && it.offset + it.size > 0 }
                        ?: infos.minByOrNull { abs(it.offset.toFloat()) }
                    ((hit?.index ?: (currentIndex + 1)) - 1).coerceIn(0, linesLastIndex(lyrics.lines))
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .padding(top = (topSpace - 14.dp).coerceAtLeast(0.dp), start = 24.dp, end = 24.dp)
                    .height(28.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText(
                    text = formatGuideTime(lyrics.lines.getOrNull(aimedIndex)?.timeMs ?: 0L),
                    style = TextStyle(color = mu, fontSize = 10.sp, fontFamily = fontFamily),
                )
                Canvas(
                    Modifier
                        .weight(1f)
                        .padding(horizontal = 10.dp)
                        .height(2.dp),
                ) {
                    drawLine(
                        color = mu,
                        start = Offset(0f, size.height / 2f),
                        end = Offset(size.width, size.height / 2f),
                        strokeWidth = 1.5.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx())),
                    )
                }
                Box(
                    Modifier
                        .size(28.dp)
                        .backgroundGuide(bg)
                        .border(1.dp, fg)
                        .pointerInput(aimedIndex) {
                            detectTapGestures {
                                val t = lyrics.lines.getOrNull(aimedIndex)?.timeMs ?: return@detectTapGestures
                                env.dispatch(
                                    listOf(UiActionSpec("lyrics.seekLine", mapOf("timeMs" to UiBinding.Const(t)))),
                                    ctx.extras,
                                )
                                browsing = false
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(Modifier.size(12.dp)) {
                        val p = Path().apply {
                            moveTo(size.width * 0.22f, size.height * 0.12f)
                            lineTo(size.width * 0.88f, size.height * 0.5f)
                            lineTo(size.width * 0.22f, size.height * 0.88f)
                            close()
                        }
                        drawPath(p, color = fg)
                    }
                }
            }
        }
    }
}

private fun linesLastIndex(lines: List<LyricLine>): Int = (lines.size - 1).coerceAtLeast(0)


private fun Modifier.backgroundGuide(color: Color): Modifier = this.drawWithContent {
        drawRect(color)
        drawContent()
}

private fun formatGuideTime(ms: Long): String {
    val s = (ms.coerceAtLeast(0L) / 1000L)
    return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
}

internal fun findLyricIndexAt(lines: List<LyricLine>, positionMs: Long): Int {
    var low = 0
    var high = lines.lastIndex
    var result = -1
    while (low <= high) {
        val mid = (low + high) ushr 1
        if (lines[mid].timeMs <= positionMs) {
            result = mid
            low = mid + 1
        } else high = mid - 1
    }
    return result
}

@Composable
private fun PaperLyricLine(
    line: LyricLine,
    nextTimeMs: Long,
    positionHolder: State<Long>,
    isCurrent: Boolean,
    distance: Int,
    browsing: Boolean,
    fontFamily: FontFamily,
    fontSizeSp: Float,
    lineGap: Float,
    mu: Color,
    mu2: Color,
    fg: Color,
    translation: String?,
    onSeek: () -> Unit,
) {
    val e by animateFloatAsState(
        targetValue = if (isCurrent) 1f else 0f,
        animationSpec = tween(600, easing = FastOutSlowInEasing),
        label = "lyric_active_ease",
    )
    // 与参考主题一致：未唱色只随 mu2/mu 过渡，景深交给真实 lyricBlur（模糊 + 颗粒镂空）而非纸色冲淡
    val base = if (distance < 0) mu2.copy(alpha = 0.7f) else mu2
    val blurDist by animateFloatAsState(
        targetValue = if (browsing) 0f else minOf(3, abs(distance)).toFloat(),
        animationSpec = tween(600, easing = FastOutSlowInEasing),
        label = "lyric_blur",
    )
    val knots = listOf(0f, 0.55f, 1.5f, 2.85f)
    val lo = floor(blurDist).toInt().coerceIn(0, 2)
    val frac = (blurDist - lo).coerceIn(0f, 1f)
    val radiusPx = with(LocalDensity.current) { (knots[lo] + (knots[lo + 1] - knots[lo]) * frac).dp.toPx() }
    val levelIdx = blurDist.roundToInt().coerceIn(0, 3)
    val holes = listOf(0f, 0.17f, 0.34f, 0.51f)[levelIdx]
    val tile = remember(levelIdx) { dissolvePaperTile(holes) }
    val tileBrush = remember(tile) { ShaderBrush(ImageShader(tile, TileMode.Repeated, TileMode.Repeated)) }
    val currentBase = lerp(base, mu, e)
    val sungColor = lerp(base, fg, e)
    // 不使用 positionHolder 做组合期判断，逐字进度只走绘制阶段
    val wordEnds = remember(line.words, nextTimeMs, line.timeMs) {
        lyricWordEnds(line.words, nextTimeMs, tailLeadMs = lyricEndLeadMs(line, nextTimeMs))
    }
    var layoutResult by remember(line.text, fontSizeSp) { mutableStateOf<TextLayoutResult?>(null) }
    val style = TextStyle(
        color = currentBase,
        fontFamily = fontFamily,
        fontSize = fontSizeSp.sp,
        fontWeight = FontWeight.Bold,
        lineHeight = (fontSizeSp * 1.36f).sp,
        lineBreak = LineBreak.Heading,
        textAlign = TextAlign.Start,
    )

    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = (lineGap / 2f).dp)
            .graphicsLayer {
                compositingStrategy = CompositingStrategy.Offscreen
                renderEffect = if (radiusPx > 0.2f) BlurEffect(radiusPx, radiusPx, TileMode.Decal) else null
                clip = false
            }
            .drawWithContent {
                drawContent()
                if (holes > 0f) drawRect(brush = tileBrush, blendMode = BlendMode.DstIn)
            },
    ) {
        BasicText(
            text = line.text,
            style = style,
            onTextLayout = { layoutResult = it },
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 26.dp, end = 26.dp)
                .pointerInput(line.timeMs, line.text) {
                    detectTapGestures { onSeek() }
                }
                .drawWithContent {
                    drawContent()
                    val l = layoutResult ?: return@drawWithContent
                    val pos = positionHolder.value
                    val endOfLine = nextTimeMs - lyricEndLeadMs(line, nextTimeMs)
                    val frac = when {
                        pos >= endOfLine -> 1f
                        pos < line.timeMs -> 0f
                        wordEnds.isNotEmpty() -> com.yichao.evilgodxu.core.model.lyricWordFillFraction(line.words, wordEnds, pos)
                        else -> ((pos - line.timeMs).toFloat() / (endOfLine - line.timeMs).coerceAtLeast(1L)).coerceIn(0f, 1f)
                    }
                    if (frac <= 0f) return@drawWithContent
                    val total = line.text.length
                    val done = (frac * total).coerceIn(0f, total.toFloat())
                    val full = done.toInt().coerceAtMost(total)
                    val partial = done - full
                    val drawColor = sungColor
                    if (full > 0) {
                        var ln = 0
                        while (ln < l.lineCount) {
                            val start = l.getLineStart(ln)
                            val end = minOf(l.getLineEnd(ln, visibleEnd = true), full)
                            if (end > start) {
                                val r0 = l.getBoundingBox(start)
                                val r1 = l.getBoundingBox(end - 1)
                                clipRect(
                                    minOf(r0.left, r1.left),
                                    l.getLineTop(ln),
                                    maxOf(r0.right, r1.right),
                                    l.getLineBottom(ln),
                                ) {
                                    drawText(l, drawColor)
                                }
                            }
                            ln++
                        }
                    }
                    if (partial > 0f && full < total) {
                        val r = l.getBoundingBox(full)
                        val ln = l.getLineForOffset(full)
                        clipRect(
                            r.left,
                            l.getLineTop(ln),
                            r.left + r.width * partial,
                            l.getLineBottom(ln),
                        ) {
                            drawText(l, drawColor.copy(alpha = drawColor.alpha * (0.45f + 0.55f * partial)))
                        }
                    }
                },
        )
        if (!translation.isNullOrBlank()) {
            BasicText(
                text = translation,
                style = TextStyle(
                    color = mu,
                    fontFamily = fontFamily,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.Medium,
                ),
                modifier = Modifier.padding(start = 26.dp, end = 26.dp, top = 4.dp),
            )
        }
    }
}

/** 与参考主题 dissolveTile 相同：holes 比例的像素 alpha 降为 0.15，模拟散焦后颗粒化镂空。 */
private fun dissolvePaperTile(holes: Float): androidx.compose.ui.graphics.ImageBitmap {
    val r = kotlin.random.Random((holes * 100).toInt())
    val n = 64
    val px = IntArray(n * n) {
        if (r.nextFloat() < holes) android.graphics.Color.argb(0x26, 0, 0, 0) else android.graphics.Color.BLACK
    }
    return android.graphics.Bitmap.createBitmap(px, n, n, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap()
}
