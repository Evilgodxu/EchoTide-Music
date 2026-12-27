package com.yichao.evilgodxu.core.ui.plugin

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import com.yichao.evilgodxu.core.model.MusicTrack
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import com.yichao.evilgodxu.core.model.uiplugin.UiActionSpec
import com.yichao.evilgodxu.core.model.uiplugin.UiBinding
import com.yichao.evilgodxu.core.model.uiplugin.UiNode
import com.yichao.evilgodxu.core.model.uiplugin.formatDurationMs
import com.yichao.evilgodxu.core.ui.rememberSystemThumbnail
import kotlinx.coroutines.isActive

private val PaperPictureEase = CubicBezierEasing(0.3f, 0f, 0.15f, 1f)
private const val PaperPictureMs = 560

@Composable
internal fun PaperCoverNode(
    node: UiNode,
    env: UiRenderEnv,
    ctx: UiRenderContext,
    modifier: Modifier,
) {
    val explicitTrack = evalBindingValue(node.prop("trackId"), env, ctx) as? Number
    val currentId = if (node.prop("trackId") == null) currentTrackIdFromState(env) else explicitTrack?.toLong()
    val track = currentId?.let { env.bridge.findTrack(it) }
    val fallbackDp = (node.layoutVal("width") as? UiBinding.Const)?.value?.let { (it as? Number)?.toFloat() } ?: 360f
    val density = LocalDensity.current.density
    var measuredPx by remember { mutableIntStateOf(0) }
    val targetPx = (measuredPx.takeIf { it > 0 } ?: (fallbackDp * density).toInt()).coerceIn(64, 1400)
    val thumb = rememberSystemThumbnail(track, targetPx)
    // 与参考主题一致：新图未就绪时保留上一张图，绝不退回斜纹占位图闪“加载态”
    var lastThumb by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(thumb) { if (thumb != null) lastThumb = thumb }

    val bg = parseUiColor(evalBindingValue(node.prop("background"), env, ctx), env.colorToken("colors.bg", Color(0xFFECEBE6)))
    val borderC = parseUiColor(evalBindingValue(node.prop("borderColor"), env, ctx), env.colorToken("colors.fg", Color(0xFF191919)))
    val fa = env.colorToken("colors.fa", Color(0xFFDCDAD3))
    val ln = env.colorToken("colors.ln", Color(0xFFC4C2BB))
    val mu = env.colorToken("colors.mu", Color(0xFF6E6D68))
    val mu2 = env.colorToken("colors.mu2", Color(0xFFA5A39D))
    val showBorder = evalBindingValue(node.prop("border"), env, ctx)?.let { boolValue(it, true) } ?: true
    val paperTint = evalBindingValue(node.prop("paperTint"), env, ctx)?.let { boolValue(it, true) } ?: true
    val morphChange = strValue(evalBindingValue(node.prop("changeEffect"), env, ctx), "") == "paperMorph"

    val content: @Composable () -> Unit = {
        Box(
            Modifier
                .fillMaxSize()
                .clipToBounds()
                .onSizeChanged { if (it.width > 0) measuredPx = it.width },
        ) {
            if (morphChange) {
                val coverKey = currentId ?: 0L
                AnimatedContent(
                    targetState = coverKey,
                    modifier = Modifier.fillMaxSize().clipToBounds(),
                    contentAlignment = Alignment.Center,
                    transitionSpec = {
                        (EnterTransition.None togetherWith ExitTransition.KeepUntilTransitionsFinished) using SizeTransform(clip = false)
                    },
                    label = "paper_cover_morph",
                ) { key ->
                    val branchTrack = if (key == coverKey) track else (key.takeIf { it != 0L }?.let { env.bridge.findTrack(it) })
                    val branchThumb = rememberSystemThumbnail(branchTrack, targetPx)
                    val v by transition.animateFloat(
                        transitionSpec = { tween(PaperPictureMs, easing = PaperPictureEase) },
                        label = "cover_morph",
                    ) { s -> if (s == EnterExitState.Visible) 1f else 0f }
                    val blurDp = ((1f - v) * 7f).coerceAtLeast(0f).dp
                    val alphaV = if (v <= 0.001f) 0f else v.coerceIn(0f, 1f)
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val r = blurDp.toPx()
                                renderEffect = if (r > 0.3f) BlurEffect(r, r, TileMode.Decal) else null
                                alpha = alphaV
                                clip = false
                            },
                    ) {
                        PaperCoverArtwork(
                            image = branchThumb,
                            bg = bg,
                            fa = fa,
                            ln = ln,
                            mu = mu,
                            mu2 = mu2,
                            paperTint = paperTint,
                            contentDesc = branchTrack?.title,
                        )
                    }
                }
            } else {
                PaperCoverArtwork(
                    image = thumb ?: lastThumb,
                    bg = bg,
                    fa = fa,
                    ln = ln,
                    mu = mu,
                    mu2 = mu2,
                    paperTint = paperTint,
                    contentDesc = track?.title,
                )
            }
        }
    }

    if (!showBorder) {
        Box(modifier = modifier.clipToBounds(), contentAlignment = Alignment.Center) { content() }
    } else {
        // 画框外缘与墨晕同在 1:1 外盒内，四周各留 18dp 供散墨晕不裁切地铺开
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val inset = 18.dp.toPx()
                val l = inset
                val t = inset
                val r = size.width - inset
                val b = size.height - inset
                val dot = 0.85.dp.toPx()
                for (i in 0 until 360) {
                    val h1 = ((i * 1103515245 + 12345) ushr 8) and 0xFFFF
                    val h2 = ((i * 22695477 + 31337) ushr 8) and 0xFFFF
                    val h3 = ((i * 747796405 + 2891336453L).toInt() ushr 8) and 0xFFFF
                    val edge = i % 4
                    val along = (h1 % 1000) / 1000f
                    val dist = 2.dp.toPx() + (h2 % 1000) / 1000f * 15.dp.toPx()
                    val spread = ((h3 % 1000) / 1000f - 0.5f) * 12.dp.toPx()
                    val (x, y) = when (edge) {
                        0 -> (l + along * (r - l)) to (t - dist)
                        1 -> (l + along * (r - l)) to (b + dist)
                        2 -> (l - dist) to (t + along * (b - t))
                        else -> (r + dist) to (t + along * (b - t))
                    }
                    val fade = (1f - dist / (18.dp.toPx())).coerceIn(0.08f, 0.85f)
                    drawRect(
                        borderC.copy(alpha = fade * 0.55f),
                        Offset(x + spread * 0.3f, y + spread * 0.3f),
                        Size(dot, dot),
                    )
                }
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(18.dp)
                    .border(1.dp, borderC)
                    .padding(4.dp),
            ) {
                Box(Modifier.fillMaxSize().clipToBounds().border(1.dp, borderC)) { content() }
            }
        }
    }
}

@Composable
private fun PaperCoverArtwork(
    image: ImageBitmap?,
    bg: Color,
    fa: Color,
    ln: Color,
    mu: Color,
    mu2: Color,
    paperTint: Boolean,
    contentDesc: String?,
) {
    if (image != null) {
        Image(
            bitmap = image,
            contentDescription = contentDesc,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().paperCoverSurface(paper = bg, enabled = paperTint),
        )
    } else {
        PaperCoverPlaceholder(bg = bg, fa = fa, ln = ln, mu = mu, mu2 = mu2)
    }
}

/** 参考主题 A 的封面占位：纸灰底、6dp 斜纹细线与同心圆纹章（仅在首次无缓存时显示）。 */
@Composable
private fun PaperCoverPlaceholder(bg: Color, fa: Color, ln: Color, mu: Color, mu2: Color) {
    Canvas(Modifier.fillMaxSize().paperTonerMark()) {
        drawRect(fa)
        val step = 6.dp.toPx()
        var x = -size.height
        while (x < size.width) {
            drawLine(ln, Offset(x, size.height), Offset(x + size.height, 0f), 1f)
            x += step
        }
        drawCircle(bg, size.width * 0.16f, Offset(size.width / 2f, size.height / 2f))
        drawCircle(
            mu2,
            size.width * 0.16f,
            Offset(size.width / 2f, size.height / 2f),
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.2f),
        )
        drawCircle(mu, size.width * 0.025f, Offset(size.width / 2f, size.height / 2f))
    }
}

@Composable
internal fun PaperProgressNode(
    node: UiNode,
    env: UiRenderEnv,
    ctx: UiRenderContext,
    modifier: Modifier,
    fontFamily: FontFamily,
) {
    val trackId = currentTrackIdFromState(env)
    val isPlaying = boolValue(env.stateMaps["player"]?.get("isPlaying"), false)
    val trackDuration = currentTrackIdFromState(env)?.let { env.bridge.findTrack(it)?.duration } ?: 0L
    val durationMs = (evalBindingValue(node.prop("durationMs"), env, ctx) as? Number)?.toLong()
        ?.takeIf { it > 0L } ?: trackDuration
    val positionHolder = remember { mutableLongStateOf(env.bridge.positionMsProvider()) }
    val dragFraction = remember { mutableStateOf<Float?>(null) }

    LaunchedEffect(trackId, isPlaying, durationMs) {
        positionHolder.longValue = env.bridge.positionMsProvider()
        if (isPlaying) {
            while (isActive) {
                androidx.compose.runtime.withFrameMillis {
                    positionHolder.longValue = env.bridge.positionMsProvider()
                }
            }
        }
    }

    val variant = strValue(evalBindingValue(node.prop("variant"), env, ctx), "default")
    val displayPosMs = dragFraction.value?.let { (it * durationMs).toLong() } ?: positionHolder.longValue
    val currentSec = (displayPosMs.coerceAtLeast(0L) / 1000L).toInt()
    val totalSec = (durationMs.coerceAtLeast(0L) / 1000L).toInt()
    val fg = parseUiColor(evalBindingValue(node.prop("color"), env, ctx), env.colorToken("colors.fg", Color(0xFF191919)))
    val ln = env.colorToken("colors.ln", Color(0xFFC4C2BB))
    val mu = env.colorToken("colors.mu", Color(0xFF6E6D68))
    val showTimes = evalBindingValue(node.prop("showTimes"), env, ctx)?.let { boolValue(it, true) } ?: true
    val formatLabel = strValue(evalBindingValue(node.prop("formatLabel"), env, ctx), "")

    if (variant == "mini") {
        val rawFrac = if (durationMs > 0L) (positionHolder.longValue.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
        val smoothFrac by animateFloatAsState(
            targetValue = rawFrac,
            animationSpec = tween(480, easing = LinearEasing),
            label = "mini_progress_frac",
        )
        Canvas(modifier = modifier.fillMaxWidth().height(2.dp)) {
            drawLine(ln, Offset(0f, size.height / 2f), Offset(size.width, size.height / 2f), 1.dp.toPx())
            drawRect(fg, size = Size(size.width * smoothFrac, size.height))
        }
        return
    }

    fun seekToFraction(frac: Float) {
        val safe = frac.coerceIn(0f, 1f)
        val custom = node.events["onSeekFraction"]
        if (!custom.isNullOrEmpty()) {
            env.dispatch(custom, ctx.extras + ("event" to mapOf("value" to safe)))
        } else {
            env.dispatch(
                listOf(UiActionSpec("player.seekFraction", mapOf("fraction" to UiBinding.Const(safe)))),
                ctx.extras,
            )
        }
    }

    val canvasModifier = (if (variant == "lyrics") Modifier else modifier)
        .fillMaxWidth()
        .height(if (variant == "lyrics") 24.dp else 28.dp)
        .pointerInput(durationMs) {
            detectTapGestures { pos ->
                if (durationMs > 0L && size.width > 0) seekToFraction(pos.x / size.width)
            }
        }
        .pointerInput(durationMs) {
            detectHorizontalDragGestures(
                onDragStart = { offset ->
                    if (durationMs > 0L && size.width > 0) dragFraction.value = (offset.x / size.width).coerceIn(0f, 1f)
                },
                onHorizontalDrag = { change, _ ->
                    if (durationMs > 0L && size.width > 0) {
                        change.consume()
                        dragFraction.value = (change.position.x / size.width).coerceIn(0f, 1f)
                    }
                },
                onDragEnd = {
                    val f = dragFraction.value
                    dragFraction.value = null
                    if (f != null) seekToFraction(f)
                },
                onDragCancel = { dragFraction.value = null },
            )
        }

    if (variant == "lyrics") {
        Column(modifier = modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 18.dp)) {
            Canvas(modifier = canvasModifier) {
                val y = size.height / 2f
                val frac = dragFraction.value ?: if (durationMs > 0L) {
                    (positionHolder.longValue.toFloat() / durationMs).coerceIn(0f, 1f)
                } else 0f
                drawRect(ln, Offset(0f, y - 1.dp.toPx()), Size(size.width, 2.dp.toPx()))
                drawRect(fg, Offset(0f, y - 1.dp.toPx()), Size(size.width * frac, 2.dp.toPx()))
                // 歌词页仅在拖动时显示竖向墨条游标，平时不画圆点
                val drag = dragFraction.value
                if (drag != null) {
                    drawRect(
                        fg,
                        Offset(size.width * drag - 1.5.dp.toPx(), y - 7.dp.toPx()),
                        Size(3.dp.toPx(), 14.dp.toPx()),
                    )
                }
            }
            val timeStyle = TextStyle(
                fontSize = 10.5.sp,
                lineHeight = 13.sp,
                lineHeightStyle = LineHeightStyle(alignment = LineHeightStyle.Alignment.Center, trim = LineHeightStyle.Trim.Both),
                fontFamily = fontFamily,
                color = mu,
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val leftMs = (dragFraction.value?.let { (it * durationMs).toLong() } ?: positionHolder.longValue).coerceAtLeast(0L)
                BasicText(
                    text = formatDurationMs(leftMs.toDouble()),
                    style = timeStyle.copy(color = if (dragFraction.value != null) fg else mu),
                    maxLines = 1,
                    softWrap = false,
                )
                Spacer(Modifier.weight(1f))
                Box(
                    modifier = Modifier.size(42.dp).clickable {
                        env.dispatch(listOf(UiActionSpec("player.previous", emptyMap())), ctx.extras)
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(iconFor("previous"), contentDescription = "上一首", tint = fg, modifier = Modifier.size(22.dp))
                }
                Box(
                    modifier = Modifier
                        .padding(horizontal = 30.dp)
                        .size(42.dp)
                        .border(1.5.dp, fg)
                        .clickable {
                            env.dispatch(listOf(UiActionSpec("player.toggle", emptyMap())), ctx.extras)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        iconFor(if (isPlaying) "pause" else "play"),
                        contentDescription = if (isPlaying) "暂停" else "播放",
                        tint = fg,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Box(
                    modifier = Modifier.size(42.dp).clickable {
                        env.dispatch(listOf(UiActionSpec("player.next", emptyMap())), ctx.extras)
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(iconFor("next"), contentDescription = "下一首", tint = fg, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.weight(1f))
                BasicText(
                    text = formatDurationMs((totalSec * 1000L).toDouble()),
                    style = timeStyle,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        return
    }

    Column(modifier = modifier) {
        Canvas(modifier = canvasModifier) {
            val y = size.height / 2f
            val frac = dragFraction.value ?: if (durationMs > 0L) {
                (positionHolder.longValue.toFloat() / durationMs).coerceIn(0f, 1f)
            } else 0f
            drawRect(ln, Offset(0f, y - 1.dp.toPx()), Size(size.width, 2.dp.toPx()))
            drawRect(fg, Offset(0f, y - 1.dp.toPx()), Size(size.width * frac, 2.dp.toPx()))
            drawCircle(fg, 5.dp.toPx(), Offset(size.width * frac, y))
        }
        if (showTimes) {
            val timeStyle = TextStyle(
                fontSize = 10.5.sp,
                lineHeight = 13.sp,
                lineHeightStyle = LineHeightStyle(alignment = LineHeightStyle.Alignment.Center, trim = LineHeightStyle.Trim.Both),
                fontFamily = fontFamily,
                color = mu,
            )
            val badgeText = formatLabel.ifBlank { "无损" }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                BasicText(
                    text = formatDurationMs((currentSec * 1000L).toDouble()),
                    style = timeStyle.copy(color = if (dragFraction.value != null) fg else mu),
                    maxLines = 1,
                    softWrap = false,
                )
                Spacer(Modifier.weight(1f))
                Box(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier.border(1.dp, mu).padding(horizontal = 3.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        BasicText(
                            text = badgeText,
                            style = TextStyle(
                                fontSize = 9.sp,
                                lineHeight = 11.sp,
                                lineHeightStyle = LineHeightStyle(
                                    alignment = LineHeightStyle.Alignment.Center,
                                    trim = LineHeightStyle.Trim.Both,
                                ),
                                fontFamily = fontFamily,
                                fontWeight = androidx.compose.ui.text.font.FontWeight.Normal,
                                color = if (formatLabel.isBlank()) Color.Transparent else mu,
                                textAlign = TextAlign.Center,
                            ),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Clip,
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                BasicText(
                    text = formatDurationMs((totalSec * 1000L).toDouble()),
                    style = timeStyle,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
internal fun PaperBatteryNode(
    node: UiNode,
    env: UiRenderEnv,
    ctx: UiRenderContext,
    modifier: Modifier,
) {
    val percent = (evalBindingValue(node.prop("percent"), env, ctx) as? Number)?.toInt()
        ?: (env.stateMaps["device"]?.get("batteryPercent") as? Number)?.toInt() ?: 0
    val fg = parseUiColor(evalBindingValue(node.prop("color"), env, ctx), env.colorToken("colors.fg", Color(0xFF191919)))
    Canvas(modifier) {
        val w = 1.3.dp.toPx()
        val capW = 2.dp.toPx()
        val bodyW = (size.width - capW).coerceAtLeast(w * 4)
        drawRect(fg, Offset(0f, 0f), Size(bodyW, size.height), style = androidx.compose.ui.graphics.drawscope.Stroke(w))
        drawRect(fg, Offset(bodyW, size.height * 0.3f), Size(capW, size.height * 0.4f))
        val lit = ((percent + 12) / 25).coerceIn(0, 4)
        val gap = 1.5.dp.toPx()
        val inset = 2.5.dp.toPx()
        val bw = ((bodyW - inset * 2 - gap * 3) / 4).coerceAtLeast(1f)
        for (i in 0 until 4) {
            drawRect(
                fg.copy(alpha = if (i < lit) 1f else 0.12f),
                Offset(inset + i * (bw + gap), inset),
                Size(bw, (size.height - inset * 2).coerceAtLeast(1f)),
            )
        }
    }
}
