package com.yichao.evilgodxu.core.ui.plugin

import androidx.compose.animation.Crossfade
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import com.yichao.evilgodxu.core.model.uiplugin.UiActionSpec
import com.yichao.evilgodxu.core.model.uiplugin.UiBinding
import com.yichao.evilgodxu.core.model.uiplugin.UiNode
import com.yichao.evilgodxu.core.model.uiplugin.formatDurationMs
import com.yichao.evilgodxu.core.ui.rememberSystemThumbnail
import kotlinx.coroutines.isActive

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
    val widthDp = (node.layoutVal("width") as? UiBinding.Const)?.value?.let { numValue(it, 240f) } ?: 240f
    val density = LocalDensity.current.density
    val targetPx = (widthDp * density).toInt().coerceIn(64, 1400)
    val thumb = rememberSystemThumbnail(track, targetPx)
    val bg = parseUiColor(evalBindingValue(node.prop("background"), env, ctx), env.colorToken("colors.bg", Color(0xFFECEBE6)))
    val borderC = parseUiColor(evalBindingValue(node.prop("borderColor"), env, ctx), env.colorToken("colors.fg", Color(0xFF191919)))
    val showBorder = evalBindingValue(node.prop("border"), env, ctx)?.let { boolValue(it, true) } ?: true
    val paperTint = evalBindingValue(node.prop("paperTint"), env, ctx)?.let { boolValue(it, true) } ?: true

    val content: @Composable () -> Unit = {
        Crossfade(
            targetState = thumb,
            animationSpec = tween(420),
            label = "paper_cover",
            modifier = Modifier.fillMaxSize().clipToBounds(),
        ) { image ->
            if (image != null) {
                Image(
                    bitmap = image,
                    contentDescription = track?.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Canvas(Modifier.fillMaxSize()) {
                    drawRect(bg)
                    clipRect {
                        val step = 9.dp.toPx()
                        var x = -size.height
                        while (x < size.width) {
                            drawLine(borderC.copy(alpha = 0.12f), Offset(x, 0f), Offset(x + size.height, size.height), 1.dp.toPx())
                            x += step
                        }
                    }
                }
            }
        }
        if (paperTint) {
            Canvas(Modifier.fillMaxSize()) {
                drawRect(color = bg.copy(alpha = 0.16f), blendMode = BlendMode.Multiply)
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

    // 直接读快照状态与普通参数，避免 remember 捕获首轮 durationMs=0 导致总时长冻结
    val currentSec = (positionHolder.longValue.coerceAtLeast(0L) / 1000L).toInt()
    val totalSec = (durationMs.coerceAtLeast(0L) / 1000L).toInt()
    val fg = parseUiColor(evalBindingValue(node.prop("color"), env, ctx), env.colorToken("colors.fg", Color(0xFF191919)))
    val ln = env.colorToken("colors.ln", Color(0xFFC4C2BB))
    val mu = env.colorToken("colors.mu", Color(0xFF6E6D68))
    val showTimes = evalBindingValue(node.prop("showTimes"), env, ctx)?.let { boolValue(it, true) } ?: true
    val formatLabel = strValue(evalBindingValue(node.prop("formatLabel"), env, ctx), "")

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

    Column(modifier = modifier) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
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
                },
        ) {
            val y = size.height / 2f
            val frac = dragFraction.value ?: if (durationMs > 0L) {
                (positionHolder.longValue.toFloat() / durationMs).coerceIn(0f, 1f)
            } else 0f
            drawRect(ln, Offset(0f, y - 1.dp.toPx()), Size(size.width, 2.dp.toPx()))
            drawRect(fg, Offset(0f, y - 1.dp.toPx()), Size(size.width * frac, 2.dp.toPx()))
            drawCircle(fg, 5.dp.toPx(), Offset(size.width * frac, y))
        }
        if (showTimes || formatLabel.isNotBlank()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = formatDurationMs((currentSec * 1000L).toDouble()),
                    fontSize = 10.5.sp,
                    fontFamily = fontFamily,
                    color = mu,
                    modifier = Modifier.padding(end = 8.dp),
                )
                Spacer(Modifier.weight(1f))
                if (formatLabel.isNotBlank()) {
                    Box(
                        Modifier
                            .border(1.dp, mu)
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    ) {
                        Text(formatLabel, fontSize = 9.sp, fontFamily = fontFamily, color = mu, maxLines = 1)
                    }
                }
                Spacer(Modifier.weight(1f))
                Text(
                    text = formatDurationMs((totalSec * 1000L).toDouble()),
                    fontSize = 10.5.sp,
                    fontFamily = fontFamily,
                    color = mu,
                    textAlign = TextAlign.End,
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
