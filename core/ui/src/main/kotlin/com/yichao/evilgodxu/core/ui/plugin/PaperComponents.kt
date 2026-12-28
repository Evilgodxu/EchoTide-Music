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
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import com.yichao.evilgodxu.core.model.MusicTrack
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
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
import com.yichao.evilgodxu.core.ui.LocalCoverVisuals
import com.yichao.evilgodxu.core.ui.rememberThumbnailState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

private val PaperPictureEase = CubicBezierEasing(0.3f, 0f, 0.15f, 1f)
private const val PaperPictureMs = 560

/** 参考 surfaceMatrix 主题 A 的封面调色：饱和度 ×0.78，再做对比度 ×0.9 与 +18 亮度抬升（蓝通道再 ×0.97）。 */
private val PaperCoverColorMatrix: ColorMatrix = run {
    val saturation = ColorMatrix().apply { setToSaturation(0.78f) }
    val contrast = ColorMatrix(
        floatArrayOf(
            0.9f, 0f, 0f, 0f, 18f,
            0f, 0.9f, 0f, 0f, 18f,
            0f, 0f, 0.9f * 0.97f, 0f, 18f,
            0f, 0f, 0f, 1f, 0f,
        ),
    )
    saturation.apply { timesAssign(contrast) }
}

@Composable
internal fun PaperCoverNode(
    node: UiNode,
    env: UiRenderEnv,
    ctx: UiRenderContext,
    modifier: Modifier,
) {
    val borderC = parseUiColor(evalBindingValue(node.prop("borderColor"), env, ctx), env.colorToken("colors.fg", Color(0xFF191919)))
    val showBorder = evalBindingValue(node.prop("border"), env, ctx)?.let { boolValue(it, true) } ?: true
    // 尺寸在布局约束里一次算定（不靠 onSizeChanged 事后回填），避免首帧先用兜底尺寸请求缩略图、
    // 测到真实宽度后又按新尺寸重解码，导致同一封面二次切换。
    val frameModifier = if (showBorder) modifier.border(1.dp, borderC).padding(4.dp) else modifier
    BoxWithConstraints(modifier = frameModifier, contentAlignment = Alignment.Center) {
        val fallbackDp = (node.layoutVal("width") as? UiBinding.Const)?.value?.let { (it as? Number)?.toFloat() } ?: 360f
        val density = LocalDensity.current
        val targetPx = (if (constraints.hasBoundedWidth) constraints.maxWidth else with(density) { fallbackDp.dp.roundToPx() })
            .takeIf { it > 0 } ?: with(density) { fallbackDp.dp.roundToPx() }
        PaperCoverContent(
            node = node,
            env = env,
            ctx = ctx,
            targetPx = targetPx.coerceIn(64, 1400),
        )
    }
}

@Composable
private fun PaperCoverContent(
    node: UiNode,
    env: UiRenderEnv,
    ctx: UiRenderContext,
    targetPx: Int,
) {
    val coverUrl = strValue(evalBindingValue(node.prop("coverUrl"), env, ctx), "")
    val explicitTrack = evalBindingValue(node.prop("trackId"), env, ctx) as? Number
    val currentId = if (coverUrl.isNotBlank()) null else (if (node.prop("trackId") == null) currentTrackIdFromState(env) else explicitTrack?.toLong())
    val track = currentId?.let { env.bridge.findTrack(it) }
    val explicitCoverUrl = coverUrl.trim()
    val thumbState = rememberThumbnailState(track, targetPx)
    val coverVisuals = LocalCoverVisuals.current
    val coverRevision = coverVisuals.revision

    var remoteThumb by remember(explicitCoverUrl, targetPx) {
        mutableStateOf(
            explicitCoverUrl.takeIf { it.isNotBlank() }?.let { u ->
                runCatching { coverVisuals.peekRemote(u, targetPx)?.asImageBitmap() }.getOrNull()
            },
        )
    }
    var remotePending by remember(explicitCoverUrl, targetPx) { mutableStateOf(explicitCoverUrl.isNotBlank() && remoteThumb == null) }
    LaunchedEffect(explicitCoverUrl, targetPx, coverRevision) {
        if (explicitCoverUrl.isBlank()) {
            remoteThumb = null
            remotePending = false
            return@LaunchedEffect
        }
        val peeked = runCatching { coverVisuals.peekRemote(explicitCoverUrl, targetPx)?.asImageBitmap() }.getOrNull()
        if (peeked != null) remoteThumb = peeked
        remotePending = remoteThumb == null
        val loaded = withContext(Dispatchers.IO) {
            runCatching { coverVisuals.loadRemote(explicitCoverUrl, targetPx)?.asImageBitmap() }.getOrNull()
        }
        remotePending = false
        if (loaded != null) remoteThumb = loaded
    }

    val coverKey: String = when {
        explicitCoverUrl.isNotBlank() -> "url:$explicitCoverUrl"
        currentId != null -> "track:$currentId"
        track != null -> "track:${track.id}:${track.audioUri}"
        else -> "empty"
    }
    val directCandidate = if (explicitCoverUrl.isNotBlank()) remoteThumb else thumbState.bitmap
    val candidate = directCandidate ?: PaperCoverHold.get(coverKey)
    // 曲目 id 已切到新歌但曲库快照里还查不到时按“仍在加载”处理，否则会把 committed 置成空图闪一帧占位
    val trackUnresolved = explicitCoverUrl.isBlank() && currentId != null && track == null
    val stillPending = when {
        explicitCoverUrl.isNotBlank() -> remotePending
        trackUnresolved -> true
        else -> thumbState.pending
    }
    var committed by remember { mutableStateOf(PaperCoverFrame(coverKey, candidate, 0)) }
    LaunchedEffect(coverKey, candidate, stillPending) {
        val current = committed
        when {
            candidate != null -> {
                PaperCoverHold.put(coverKey, candidate)
                committed = when {
                    // 切歌换封面：整框走一次墨迹过渡
                    current.key != coverKey -> PaperCoverFrame(coverKey, candidate, current.revision + 1)
                    // 同曲首次从占位图显影：走一次过渡
                    current.image == null -> PaperCoverFrame(coverKey, candidate, current.revision + 1)
                    // 同曲图片实例更新（尺寸档位升级/缓存刷新）：只换底层位图，不重播整框切换
                    current.image !== candidate -> PaperCoverFrame(coverKey, candidate, current.revision)
                    else -> current
                }
            }
            !stillPending && current.key != coverKey -> {
                committed = PaperCoverFrame(coverKey, null, current.revision + 1)
            }
            // 新歌封面尚未解码：保留上一张封面直到新图到达，再直接做一次切歌过渡，不先闪占位图
        }
    }

    // 整屏墨粉着色器按封面矩形跳过图片像素（参考主题的 noToner 标记在宿主单层着色器里无法透传）
    val tonerRoot = LocalPaperTonerRoot.current
    val currentTonerRoot by rememberUpdatedState(tonerRoot)
    val coverRectOwner = remember { Any() }
    val latestCoverCoords = remember { arrayOfNulls<LayoutCoordinates>(1) }
    fun syncTonerRect(coords: LayoutCoordinates?, root: LayoutCoordinates?) {
        val rect = if (coords != null && root != null && coords.isAttached && root.isAttached) {
            runCatching { root.localBoundingBoxOf(coords, clipBounds = false) }.getOrNull()
        } else {
            null
        }
        if (rect != null && rect.width > 0f && rect.height > 0f) {
            PaperTonerCoverRects.set(coverRectOwner, rect)
        } else {
            PaperTonerCoverRects.remove(coverRectOwner)
        }
    }
    LaunchedEffect(tonerRoot) { syncTonerRect(latestCoverCoords[0], tonerRoot) }
    DisposableEffect(coverRectOwner) { onDispose { PaperTonerCoverRects.remove(coverRectOwner) } }

    val bg = parseUiColor(evalBindingValue(node.prop("background"), env, ctx), env.colorToken("colors.bg", Color(0xFFECEBE6)))
    val fa = env.colorToken("colors.fa", Color(0xFFDCDAD3))
    val ln = env.colorToken("colors.ln", Color(0xFFC4C2BB))
    val mu = env.colorToken("colors.mu", Color(0xFF6E6D68))
    val mu2 = env.colorToken("colors.mu2", Color(0xFFA5A39D))
    val paperTint = evalBindingValue(node.prop("paperTint"), env, ctx)?.let { boolValue(it, true) } ?: true
    val morphChange = strValue(evalBindingValue(node.prop("changeEffect"), env, ctx), "") == "paperMorph"

    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                latestCoverCoords[0] = coords
                syncTonerRect(coords, currentTonerRoot)
            },
    ) {
        if (morphChange) {
            PaperGrainRefresh(
                target = committed,
                targetKey = "${committed.key}#${committed.revision}",
                modifier = Modifier.fillMaxSize(),
                durationMs = PaperPictureMs,
                easing = PaperPictureEase,
                contentAlignment = Alignment.Center,
                grainScale = 1f,
                blur = true,
                picture = true,
            ) { frame ->
                PaperCoverArtwork(
                    image = frame.image,
                    bg = bg,
                    fa = fa,
                    ln = ln,
                    mu = mu,
                    mu2 = mu2,
                    paperTint = paperTint,
                    contentDesc = track?.title,
                )
            }
        } else {
            PaperCoverArtwork(
                image = committed.image,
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

private data class PaperCoverFrame(val key: String, val image: ImageBitmap?, val revision: Int)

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
        // 参考 Cover：coverTint 打开时先按 surfaceMatrix 调色，再叠纸色与纸粒正片叠底
        val colorFilter = if (paperTint) ColorFilter.colorMatrix(PaperCoverColorMatrix) else null
        Image(
            bitmap = image,
            contentDescription = contentDesc,
            contentScale = ContentScale.Crop,
            colorFilter = colorFilter,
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

    val canvasModifier = Modifier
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
    val bg = env.colorToken("colors.bg", Color(0xFFECEBE6))
    val deviceState = env.stateMaps["device"]
    val charging = evalBindingValue(node.prop("charging"), env, ctx)?.let { boolValue(it, false) }
        ?: boolValue(deviceState?.get("batteryCharging"), false)
    val full = evalBindingValue(node.prop("full"), env, ctx)?.let { boolValue(it, false) }
        ?: boolValue(deviceState?.get("batteryFull"), false)
    Canvas(modifier) {
        val w = 1.3.dp.toPx()
        val capW = 2.dp.toPx()
        val bodyW = (size.width - capW).coerceAtLeast(w * 4)
        drawRect(fg, Offset(0f, 0f), Size(bodyW, size.height), style = Stroke(w))
        drawRect(fg, Offset(bodyW, size.height * 0.3f), Size(capW, size.height * 0.4f))
        val lit = if (full) 4 else ((percent + 12) / 25).coerceIn(0, 4)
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
        if (charging) {
            // 充电闪电从电量条里镂空，再描一圈墨线，保持电子纸只有纸色与墨色两层。
            val cx = bodyW / 2f
            val h = size.height
            val bolt = Path().apply {
                moveTo(cx + h * 0.10f, h * 0.08f)
                lineTo(cx - h * 0.32f, h * 0.56f)
                lineTo(cx - h * 0.02f, h * 0.56f)
                lineTo(cx - h * 0.12f, h * 0.92f)
                lineTo(cx + h * 0.32f, h * 0.44f)
                lineTo(cx + h * 0.02f, h * 0.44f)
                close()
            }
            drawPath(bolt, bg)
            drawPath(bolt, fg, style = Stroke(w * 0.8f))
        }
    }
}
