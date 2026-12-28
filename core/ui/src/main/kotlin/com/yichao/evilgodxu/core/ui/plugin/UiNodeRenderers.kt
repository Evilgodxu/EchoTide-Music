package com.yichao.evilgodxu.core.ui.plugin

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yichao.evilgodxu.core.model.uiplugin.UiActionSpec
import com.yichao.evilgodxu.core.model.uiplugin.UiBinding
import com.yichao.evilgodxu.core.model.uiplugin.UiNode
import com.yichao.evilgodxu.core.ui.rememberSyncedTextFieldState
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
internal fun UiRenderNode(
    node: UiNode,
    env: UiRenderEnv,
    ctx: UiRenderContext = UiRenderContext(),
    rowScope: RowScope? = null,
    columnScope: ColumnScope? = null,
    boxScope: BoxScope? = null,
) {
    if (ctx.depth > 24) return
    if (node.visible != null && !boolValue(evalBindingValue(node.visible, env, ctx), true)) return

    val evaluatedLayout = node.layout.mapValues { evalBindingValue(it.value, env, ctx) }
    val alpha = evalBindingValue(node.prop("alpha"), env, ctx)?.let { numValue(it, 1f) } ?: 1f
    val bg = parseUiColor(evalBindingValue(node.prop("background"), env, ctx), Color.Transparent)
    val borderC = parseUiColor(evalBindingValue(node.prop("borderColor"), env, ctx), Color.Transparent)
    val bw = numValue(evalBindingValue(node.prop("borderWidth"), env, ctx), 0f)
    val corner = numValue(evalBindingValue(node.prop("cornerRadius"), env, ctx), 0f)
    val clip = boolValue(evalBindingValue(node.prop("clip"), env, ctx), false)

    var modifier = Modifier.buildLayoutModifier(
        evaluatedLayout = evaluatedLayout,
        alpha = alpha,
        background = bg,
        borderColor = borderC,
        borderWidth = bw,
        cornerRadius = corner,
        clip = clip,
        rowScope = rowScope,
        columnScope = columnScope,
        boxScope = boxScope,
    )
    modifier = modifier.applyEventsModifier(node, env, ctx)

    when (node.type) {
        "Box" -> Box(
            modifier = modifier,
            contentAlignment = boxAlignmentOf(evaluatedLayout["horizontalAlignment"], evaluatedLayout["verticalAlignment"]),
        ) {
            node.children.forEach { child ->
                UiRenderNode(child, env, ctx, boxScope = this)
            }
        }
        "Row" -> {
            val arrangement = horizontalArrangement(
                evaluatedLayout["horizontalArrangement"],
                numValue(evaluatedLayout["spacedBy"], 0f),
            )
            val alignment = parseVerticalAlignment(evaluatedLayout["verticalAlignment"] ?: "center")
            Row(modifier = modifier, horizontalArrangement = arrangement, verticalAlignment = alignment) {
                node.children.forEach { child ->
                    UiRenderNode(child, env, ctx, rowScope = this)
                }
            }
        }
        "Column" -> {
            val arrangement = verticalArrangement(
                evaluatedLayout["verticalArrangement"],
                numValue(evaluatedLayout["spacedBy"], 0f),
            )
            val alignment = parseHorizontalAlignment(evaluatedLayout["horizontalAlignment"] ?: "start")
            Column(modifier = modifier, verticalArrangement = arrangement, horizontalAlignment = alignment) {
                node.children.forEach { child ->
                    UiRenderNode(child, env, ctx, columnScope = this)
                }
            }
        }
        "Spacer" -> Box(modifier)
        "Text" -> TextNode(node, env, ctx, modifier)
        "Icon" -> {
            val name = strValue(evalBindingValue(node.prop("icon"), env, ctx), "music")
            val tint = parseUiColor(evalBindingValue(node.prop("tint"), env, ctx) ?: node.prop("color")?.let { evalBindingValue(it, env, ctx) }, env.colorToken("colors.fg", Color.Black))
            val iconSize = numValue(evalBindingValue(node.prop("size"), env, ctx), 22f).dp
            Icon(imageVector = iconFor(name), contentDescription = null, tint = tint, modifier = modifier.size(iconSize))
        }
        "Rule" -> RuleNode(node, env, ctx, modifier)
        "Badge" -> {
            val text = strValue(evalBindingValue(node.prop("text"), env, ctx) ?: evalBindingValue(node.prop("label"), env, ctx))
            val fg = parseUiColor(evalBindingValue(node.prop("color"), env, ctx), env.colorToken("colors.mu", Color.Gray))
            Box(
                modifier = modifier.defaultMinSize(minWidth = 14.dp, minHeight = 15.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(text, fontSize = 9.sp, color = fg, fontWeight = fontWeightOf(700), maxLines = 1)
            }
        }
        "Cover" -> {
            val asset = evalBindingValue(node.prop("asset"), env, ctx) as? String
            if (!asset.isNullOrBlank()) AssetImageNode(asset, env, modifier) else PaperCoverNode(node, env, ctx, modifier)
        }
        "ProgressBar" -> PaperProgressNode(
            node = node,
            env = env,
            ctx = ctx,
            modifier = modifier,
            fontFamily = fontFamilyOf(env, evalBindingValue(node.prop("font"), env, ctx)),
        )
        "BatteryIndicator" -> PaperBatteryNode(node, env, ctx, modifier)
        "Lyrics" -> PaperLyricsNode(
            node = node,
            env = env,
            ctx = ctx,
            modifier = modifier,
            fontFamily = fontFamilyOf(env, evalBindingValue(node.prop("font"), env, ctx)),
        )
        "LyricStrip" -> PaperLyricStripNode(
            node = node,
            env = env,
            modifier = modifier,
            fontFamily = fontFamilyOf(env, evalBindingValue(node.prop("font"), env, ctx)),
        )
        "Button" -> ButtonNode(node, env, ctx, modifier)
        "IconButton" -> {
            val iconName = strValue(evalBindingValue(node.prop("icon"), env, ctx), "music")
            val iconSize = numValue(evalBindingValue(node.prop("size"), env, ctx), 22f).dp
            val tint = parseUiColor(evalBindingValue(node.prop("tint"), env, ctx), env.colorToken("colors.fg", Color.Black))
            Box(modifier = modifier.defaultMinSize(40.dp, 40.dp), contentAlignment = Alignment.Center) {
                Icon(iconFor(iconName), contentDescription = null, tint = tint, modifier = Modifier.size(iconSize))
            }
        }
        "TextField" -> TextFieldNode(node, env, ctx, modifier)
        "Switch" -> {
            val checked = boolValue(evalBindingValue(node.prop("checked"), env, ctx), false)
            val fg = env.colorToken("colors.fg", Color(0xFF191919))
            val bgc = env.colorToken("colors.bg", Color(0xFFECEBE6))
            Switch(
                checked = checked,
                onCheckedChange = { value -> env.dispatch(node.events["onChange"].orEmpty(), ctx.extras + ("event" to mapOf("value" to value, "checked" to value))) },
                modifier = modifier,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = bgc,
                    checkedTrackColor = fg,
                    uncheckedThumbColor = muOutline(env),
                    uncheckedTrackColor = Color.Transparent,
                    uncheckedBorderColor = fg,
                ),
            )
        }
        "Checkbox" -> {
            val checked = boolValue(evalBindingValue(node.prop("checked"), env, ctx), false)
            val fg = env.colorToken("colors.fg", Color(0xFF191919))
            Checkbox(
                checked = checked,
                onCheckedChange = { value -> env.dispatch(node.events["onChange"].orEmpty(), ctx.extras + ("event" to mapOf("value" to value))) },
                modifier = modifier,
                colors = CheckboxDefaults.colors(checkedColor = fg),
            )
        }
        "LazyColumn" -> LazyColumnNode(node, env, ctx, modifier)
        "LazyRow" -> LazyRowNode(node, env, ctx, modifier)
        "LazyVerticalGrid" -> LazyGridNode(node, env, ctx, modifier)
        "ForEach" -> ForEachNode(node, env, ctx, rowScope, columnScope, boxScope)
        "If" -> {
            val condition = evalBindingValue(node.condition ?: node.prop("value"), env, ctx)
            val showThen = boolValue(condition, false)
            val changeEffect = strValue(evalBindingValue(node.prop("changeEffect"), env, ctx), "")
            if (changeEffect == "scan") {
                PaperScanBranchSwitch(
                    showFirst = showThen,
                    modifier = modifier,
                    firstContent = {
                        val then = node.thenNode ?: node.children.firstOrNull()
                        then?.let { UiRenderNode(it, env, ctx, rowScope, columnScope, boxScope) }
                    },
                    secondContent = {
                        val elseNode = node.elseNode ?: node.children.getOrNull(1)
                        elseNode?.let { UiRenderNode(it, env, ctx, rowScope, columnScope, boxScope) }
                    },
                )
            } else if (changeEffect == "fade") {
                Crossfade(targetState = showThen, modifier = modifier, animationSpec = tween(280), label = "if_branch_fade") { target ->
                    if (target) {
                        val then = node.thenNode ?: node.children.firstOrNull()
                        then?.let { UiRenderNode(it, env, ctx) }
                    } else {
                        val elseNode = node.elseNode ?: node.children.getOrNull(1)
                        elseNode?.let { UiRenderNode(it, env, ctx) }
                    }
                }
            } else if (showThen) {
                val then = node.thenNode ?: node.children.firstOrNull()
                then?.let { UiRenderNode(it, env, ctx, rowScope, columnScope, boxScope) }
            } else {
                val elseNode = node.elseNode ?: node.children.getOrNull(1)
                elseNode?.let { UiRenderNode(it, env, ctx, rowScope, columnScope, boxScope) }
            }
        }
        "When", "Match" -> {
            val branch = node.branches.firstOrNull { b -> b.condition == null || boolValue(evalBindingValue(b.condition, env, ctx), false) }
            if (branch != null) {
                UiRenderNode(branch.node, env, ctx, rowScope, columnScope, boxScope)
            } else {
                (node.elseNode ?: node.children.firstOrNull())?.let { UiRenderNode(it, env, ctx, rowScope, columnScope, boxScope) }
            }
        }
        "Component" -> {
            val name = strValue(evalBindingValue(node.prop("component"), env, ctx), "")
            val target = env.document.components[name]
            if (target != null) {
                val evaluatedArgs = node.args.mapValues { evalBindingValue(it.value, env, ctx) }
                val childCtx = UiRenderContext(extras = ctx.extras + ("args" to evaluatedArgs), depth = ctx.depth + 1)
                UiRenderNode(target, env, childCtx, rowScope, columnScope, boxScope)
            }
        }
        "RouteView" -> RouteViewNode(node, modifier, env, ctx)
        "HostView" -> {
            val viewName = strValue(evalBindingValue(node.prop("view"), env, ctx), "")
            env.hostViews[viewName]?.invoke { env.session.handleBack() }
        }
        "SheetHost" -> {
            val sessionState by env.session.state.collectAsStateWithLifecycle()
            val sheetNode = sessionState.activeSheet?.let { env.document.sheets[it] }
            if (sheetNode != null) UiRenderNode(sheetNode, env, ctx)
        }
        else -> Unit
    }
}

private fun muOutline(env: UiRenderEnv): Color = env.colorToken("colors.mu", Color.Gray)

private fun boxAlignmentOf(horizontal: Any?, vertical: Any?): Alignment {
    val h = strValue(horizontal, "start").lowercase()
    val v = strValue(vertical, "top").lowercase()
    val hc = h == "center" || h == "centre"
    val he = h == "end" || h == "right"
    val vc = v == "center" || v == "centre"
    val vb = v == "bottom" || v == "end"
    return when {
        hc && vc -> Alignment.Center
        hc && vb -> Alignment.BottomCenter
        hc -> Alignment.TopCenter
        he && vc -> Alignment.CenterEnd
        he && vb -> Alignment.BottomEnd
        he -> Alignment.TopEnd
        vc -> Alignment.CenterStart
        vb -> Alignment.BottomStart
        else -> Alignment.TopStart
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Modifier.applyEventsModifier(
    node: UiNode,
    env: UiRenderEnv,
    ctx: UiRenderContext,
): Modifier {
    var m = this
    val hasClick = !node.events["onClick"].isNullOrEmpty()
    val hasLong = !node.events["onLongClick"].isNullOrEmpty()
    val hasDouble = !node.events["onDoubleClick"].isNullOrEmpty()
    val hasSwipe = SWIPE_EVENTS.any { !node.events[it].isNullOrEmpty() }

    if (hasClick || hasLong || hasDouble) {
        val interactionSource = remember(node.id) { MutableInteractionSource() }
        val pressEffect = node.props["pressPreset"]?.let { strValue(evalBindingValue(it, env, ctx)) }
        if (pressEffect != "none") {
            m = m.paperInkPress(
                enabled = true,
                interactionSource = interactionSource,
                color = env.colorToken("colors.fg", Color(0xFF191919)),
            )
        }
        m = m.combinedClickable(
            interactionSource = interactionSource,
            indication = null,
            onClick = { env.dispatch(node.events["onClick"].orEmpty(), ctx.extras) },
            onLongClick = if (hasLong) ({ env.dispatch(node.events["onLongClick"].orEmpty(), ctx.extras) }) else null,
            onDoubleClick = if (hasDouble) ({ env.dispatch(node.events["onDoubleClick"].orEmpty(), ctx.extras) }) else null,
        )
    }
    if (hasSwipe) {
        val thresholdPx = with(LocalDensity.current) { 52.dp.toPx() }
        m = m.pointerInput(thresholdPx, node.id) {
            var dx = 0f
            var dy = 0f
            detectDragGestures(
                onDragStart = { dx = 0f; dy = 0f },
                onDragEnd = {
                    val event = when {
                        kotlin.math.abs(dx) >= kotlin.math.abs(dy) && dx < -thresholdPx -> "onSwipeLeft"
                        kotlin.math.abs(dx) >= kotlin.math.abs(dy) && dx > thresholdPx -> "onSwipeRight"
                        dy < -thresholdPx -> "onSwipeUp"
                        dy > thresholdPx -> "onSwipeDown"
                        else -> null
                    }
                    if (event != null) env.dispatch(node.events[event].orEmpty(), ctx.extras)
                },
            ) { change, dragAmount ->
                dx += dragAmount.x
                dy += dragAmount.y
                if (kotlin.math.abs(dx) > 12 || kotlin.math.abs(dy) > 12) change.consume()
            }
        }
    }
    return m
}

private val SWIPE_EVENTS = listOf("onSwipeLeft", "onSwipeRight", "onSwipeUp", "onSwipeDown")

@Composable
private fun TextNode(node: UiNode, env: UiRenderEnv, ctx: UiRenderContext, modifier: Modifier) {
    val text = strValue(evalBindingValue(node.prop("text"), env, ctx))
    val fontSize = numValue(
        evalBindingValue(node.prop("fontSizeSp"), env, ctx) ?: evalBindingValue(node.prop("fontSize"), env, ctx),
        14f,
    )
    val weight = fontWeightOf(evalBindingValue(node.prop("fontWeight"), env, ctx))
    val family = fontFamilyOf(env, evalBindingValue(node.prop("font"), env, ctx))
    val color = parseUiColor(evalBindingValue(node.prop("color"), env, ctx), env.colorToken("colors.fg", Color(0xFF191919)))
    val maxLines = numValue(evalBindingValue(node.prop("maxLines"), env, ctx), 1f).toInt().coerceAtLeast(1)
    val overflowMode = strValue(evalBindingValue(node.prop("overflow"), env, ctx), "ellipsis")
    val textAlignMode = strValue(evalBindingValue(node.prop("textAlign"), env, ctx), "start")
    val textStyleKind = strValue(evalBindingValue(node.prop("textStyle"), env, ctx), "")
    val changeEffect = strValue(evalBindingValue(node.prop("changeEffect"), env, ctx), "")
    val density = LocalDensity.current.density
    val lineHeightValue = numValue(evalBindingValue(node.prop("lineHeight"), env, ctx), fontSize * 1.4f)

    val brush = if (textStyleKind == "paper" && fontSize >= 15f) paperTextBrush(density, color) else null
    val style = if (brush != null) {
        TextStyle(
            brush = brush,
            fontSize = fontSize.sp,
            lineHeight = lineHeightValue.sp,
            fontFamily = family,
            fontWeight = weight,
            shadow = Shadow(color.copy(alpha = 0.16f), Offset.Zero, 1.2f),
            textAlign = when (textAlignMode.lowercase()) {
                "center", "centre" -> TextAlign.Center
                "end", "right" -> TextAlign.End
                else -> TextAlign.Start
            },
        )
    } else {
        TextStyle(
            color = color,
            fontSize = fontSize.sp,
            lineHeight = lineHeightValue.sp,
            fontFamily = family,
            fontWeight = weight,
            textAlign = when (textAlignMode.lowercase()) {
                "center", "centre" -> TextAlign.Center
                "end", "right" -> TextAlign.End
                else -> TextAlign.Start
            },
        )
    }
    // 先约束宽度再进入 basicMarquee，否则内部无限宽测量会把父容器撑破屏幕
    val m = if (overflowMode == "marquee" && maxLines == 1) modifier.fillMaxWidth().basicMarquee() else modifier

    val content: @Composable (String) -> Unit = { value ->
        Text(
            text = value,
            modifier = m,
            style = style,
            maxLines = maxLines,
            overflow = when (overflowMode) {
                "clip", "marquee" -> TextOverflow.Clip
                else -> TextOverflow.Ellipsis
            },
        )
    }
    if (changeEffect == "paperMorph") {
        PaperGrainRefresh(
            target = text,
            durationMs = 460,
            contentAlignment = Alignment.Center,
        ) { value -> content(value) }
    } else if (changeEffect == "fade") {
        androidx.compose.animation.Crossfade(
            targetState = text,
            animationSpec = tween(320),
            label = "paper_text_change",
        ) { value -> content(value) }
    } else {
        content(text)
    }
}

@Composable
private fun RuleNode(node: UiNode, env: UiRenderEnv, ctx: UiRenderContext, modifier: Modifier) {
    val color = parseUiColor(evalBindingValue(node.prop("color"), env, ctx), env.colorToken("colors.ln", Color.Gray))
    val thickness = numValue(evalBindingValue(node.prop("thickness"), env, ctx), 1f).coerceAtLeast(0.5f)
    val dotted = boolValue(evalBindingValue(node.prop("dotted"), env, ctx), false)
    val double = boolValue(evalBindingValue(node.prop("double"), env, ctx), false)
    Box(Modifier.fillMaxWidth().height(2.dp).then(modifier)) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            val dash = if (dotted) PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 2.dp.toPx())) else null
            val w = size.width
            if (double) {
                val y1 = size.height * 0.25f
                val y2 = size.height * 0.8f
                drawLine(color, Offset(0f, y1), Offset(w, y1), thickness.dp.toPx(), pathEffect = dash)
                drawLine(color, Offset(0f, y2), Offset(w, y2), thickness.dp.toPx(), pathEffect = dash)
            } else {
                drawLine(color, Offset(0f, size.height / 2f), Offset(w, size.height / 2f), thickness.dp.toPx(), pathEffect = dash)
            }
        }
    }
}

@Composable
private fun ButtonNode(node: UiNode, env: UiRenderEnv, ctx: UiRenderContext, modifier: Modifier) {
    val bg = parseUiColor(evalBindingValue(node.prop("background"), env, ctx), Color.Transparent)
    val shape = RoundedCornerShape(numValue(evalBindingValue(node.prop("cornerRadius"), env, ctx), 0f).dp)
    val iconName = strValue(evalBindingValue(node.prop("icon"), env, ctx), "")
    val label = strValue(evalBindingValue(node.prop("label"), env, ctx) ?: evalBindingValue(node.prop("text"), env, ctx), "")
    val contentColor = parseUiColor(
        evalBindingValue(node.prop("iconTint"), env, ctx) ?: evalBindingValue(node.prop("color"), env, ctx),
        if (bg.alpha > 0.5f) env.colorToken("colors.bg", Color.White) else env.colorToken("colors.fg", Color.Black),
    )
    val m = modifier
        .clipToBounds()
        .background(bg, shape)
        .then(if (bg.alpha > 0f) Modifier else Modifier)
    if (node.children.isNotEmpty()) {
        Box(m, contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                node.children.forEach { UiRenderNode(it, env, ctx, columnScope = this) }
            }
        }
    } else {
        Box(m.defaultMinSize(40.dp, 40.dp), contentAlignment = Alignment.Center) {
            if (iconName.isNotBlank()) {
                Icon(iconFor(iconName), contentDescription = label.ifBlank { null }, tint = contentColor, modifier = Modifier.size(numValue(evalBindingValue(node.prop("size"), env, ctx), 24f).dp))
            } else {
                Text(label, color = contentColor, fontSize = numValue(evalBindingValue(node.prop("fontSizeSp"), env, ctx), 13f).sp, fontWeight = fontWeightOf(evalBindingValue(node.prop("fontWeight"), env, ctx)), fontFamily = fontFamilyOf(env, evalBindingValue(node.prop("font"), env, ctx)))
            }
        }
    }
}

@Composable
private fun TextFieldNode(node: UiNode, env: UiRenderEnv, ctx: UiRenderContext, modifier: Modifier) {
    val externalValue = strValue(evalBindingValue(node.prop("value"), env, ctx))
    val placeholder = strValue(evalBindingValue(node.prop("placeholder"), env, ctx))
    val maxLength = numValue(evalBindingValue(node.prop("maxLength"), env, ctx), 200f).toInt().coerceIn(1, 2000)
    val singleLine = evalBindingValue(node.prop("singleLine"), env, ctx)?.let { boolValue(it, true) } ?: true
    val keyboardAction = strValue(evalBindingValue(node.prop("keyboardAction"), env, ctx), "search")
    val fg = env.colorToken("colors.fg", Color(0xFF191919))
    val mu = env.colorToken("colors.mu", Color(0xFF6E6D68))
    val family = fontFamilyOf(env, evalBindingValue(node.prop("font"), env, ctx))
    val autoFocus = evalBindingValue(node.prop("autoFocus"), env, ctx)?.let { boolValue(it, false) } ?: false
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    LaunchedEffect(autoFocus) {
        if (autoFocus) {
            // 弹层窗口刚组合时首帧焦点尚未就绪，多等几帧后再请求焦点并主动唤起 IME
            repeat(4) { withFrameNanos { } }
            focusRequester.requestFocus()
            keyboardController?.show()
            delay(120)
            focusRequester.requestFocus()
            keyboardController?.show()
        }
    }

    val fieldState = rememberSyncedTextFieldState(externalValue) { typed ->
        val trimmed = typed.take(maxLength)
        env.dispatch(node.events["onChange"].orEmpty(), ctx.extras + ("event" to mapOf("value" to trimmed, "text" to trimmed)))
    }

    val imeAction = when (keyboardAction) {
        "search" -> ImeAction.Search
        "done" -> ImeAction.Done
        "send" -> ImeAction.Send
        else -> ImeAction.Done
    }
    val submit: () -> Unit = {
        val custom = node.events["onSubmit"]
        if (!custom.isNullOrEmpty()) {
            env.dispatch(custom, ctx.extras + ("event" to mapOf("value" to fieldState.text.toString())))
        } else {
            env.dispatch(
                listOf(UiActionSpec("search.submit", emptyMap())),
                ctx.extras,
            )
        }
    }

    BasicTextField(
        state = fieldState,
        modifier = if (autoFocus) modifier.focusRequester(focusRequester) else modifier,
        textStyle = TextStyle(color = fg, fontFamily = family, fontSize = 14.sp),
        keyboardOptions = KeyboardOptions(imeAction = imeAction),
        onKeyboardAction = KeyboardActionHandler { submit() },
        lineLimits = if (singleLine) TextFieldLineLimits.SingleLine else TextFieldLineLimits.Default,
        cursorBrush = androidx.compose.ui.graphics.SolidColor(fg),
        decorator = TextFieldDecorator { inner ->
            Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.CenterStart) {
                if (fieldState.text.isEmpty() && placeholder.isNotEmpty()) {
                    BasicText(placeholder, style = TextStyle(color = mu, fontFamily = family, fontSize = 14.sp))
                }
                inner()
            }
        },
    )
}

@Composable
private fun RenderItemTemplate(
    node: UiNode,
    item: Any?,
    index: Int,
    env: UiRenderEnv,
    ctx: UiRenderContext,
    content: @Composable (UiRenderContext, Map<String, Any?>) -> Unit,
) {
    val itemMap: Map<String, Any?> = when (item) {
        is Map<*, *> -> item.entries.associate { (k, v) -> k.toString() to v }
        else -> mapOf("value" to item, "id" to index)
    }
    val keyBase: Any = itemMap["id"] ?: itemMap["key"] ?: index
    val evaluatedKey = node.key?.let { evalBindingValue(it, env, UiRenderContext(ctx.extras + mapOf("item" to itemMap, "index" to index))) }
    val itemKey: Any = evaluatedKey ?: if (itemMap["key"] != null) "${itemMap["key"]}-$index" else "$keyBase"

    val itemId = (itemMap["id"] as? Number)?.toLong()
    val isCurrent by remember(itemId) {
        derivedStateOf {
            val current = currentTrackIdFromState(env)
            itemId != null && current == itemId
        }
    }
    val extras = ctx.extras + mapOf(
        "item" to itemMap,
        "index" to index,
        "isCurrentTrack" to isCurrent,
        "isFavorite" to boolValue(itemMap["isFavorite"], false),
    )
    val childCtx = UiRenderContext(extras = extras, depth = ctx.depth + 1)
    content(childCtx, mapOf("itemKey" to itemKey))
}

@Composable
private fun LazyColumnNode(node: UiNode, env: UiRenderEnv, ctx: UiRenderContext, modifier: Modifier) {
    val items = (evalBindingValue(node.prop("items"), env, ctx) as? List<*>) ?: emptyList<Any?>()
    val spacing = numValue(evalBindingValue(node.prop("spacing"), env, ctx), 0f).dp
    val listState = rememberLazyListState()
    val pullLoad = boolValue(evalBindingValue(node.prop("pullLoad"), env, ctx), false)
    val hasMore = evalBindingValue(node.prop("hasMore"), env, ctx)?.let { boolValue(it, true) } ?: true
    val loadBusy = evalBindingValue(node.prop("loadBusy"), env, ctx)?.let { boolValue(it, false) } ?: false
    if (!pullLoad) {
        EndReachedEffect(node, env, ctx, items.size, listState)
    }
    val fontFamily = fontFamilyOf(env, evalBindingValue(node.prop("font"), env, ctx))
    val refreshActions = node.events["onRefresh"]
    val useGestures = (node.prop("overscroll") == null || boolValue(evalBindingValue(node.prop("overscroll"), env, ctx), true)) || !refreshActions.isNullOrEmpty()
    val mu = env.colorToken("colors.mu", Color(0xFF6E6D68))

    val listContent: @Composable () -> Unit = {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = listState,
            verticalArrangement = if (spacing.value > 0f) Arrangement.spacedBy(spacing) else Arrangement.Top,
            userScrollEnabled = evalBindingValue(node.prop("enabled"), env, ctx)?.let { boolValue(it, true) } ?: true,
        ) {
            if (items.isEmpty() && node.children.isNotEmpty()) {
                items(count = node.children.size, key = { "static-$it" }) { index ->
                    UiRenderNode(node.children[index], env, ctx)
                }
            } else {
                val template = node.template
                items(
                    count = items.size,
                    key = { index ->
                        val item = items[index]
                        val id = if (item is Map<*, *>) item["id"] ?: item["key"] else null
                        if (id != null) "${node.id.orEmpty()}-$id" else "$index-${item.hashCode()}"
                    },
                ) { index ->
                    val tpl = template ?: return@items
                    RenderItemTemplate(node, items[index], index, env, ctx) { childCtx, keyInfo ->
                        key(keyInfo["itemKey"]) {
                            UiRenderNode(tpl, env, childCtx)
                        }
                    }
                }
                if (pullLoad && !hasMore && items.isNotEmpty()) {
                    item(key = "pull-load-end") {
                        Box(
                            Modifier.fillMaxWidth().padding(vertical = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            BasicText(text = "已显示全部结果", style = TextStyle(color = mu.copy(alpha = 0.75f), fontSize = 11.sp, fontFamily = fontFamily))
                        }
                    }
                }
            }
        }
    }

    if (pullLoad) {
        PullLoadMoreBox(
            node = node,
            env = env,
            ctx = ctx,
            listState = listState,
            itemsCount = items.size,
            hasMore = hasMore,
            loadBusy = loadBusy,
            fontFamily = fontFamily,
            modifier = modifier,
        ) { listContent() }
    } else if (useGestures) {
        PaperOverscrollBox(
            node = node,
            env = env,
            ctx = ctx,
            fontFamily = fontFamily,
            modifier = modifier,
        ) { listContent() }
    } else {
        Box(modifier = modifier.fillMaxWidth()) { listContent() }
    }
}

internal fun pullLoadExpandTarget(
    loadInProgress: Boolean,
    hasMore: Boolean,
    pullDistance: Float,
    fullPullPx: Float,
): Float = when {
    loadInProgress -> 1f
    !hasMore -> 0f
    else -> (pullDistance / fullPullPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
}

internal fun pullLoadStatusLabel(loadInProgress: Boolean, pullDistance: Float, fullPullPx: Float): String = when {
    loadInProgress -> "加载中…"
    pullDistance >= fullPullPx -> "松开加载更多"
    else -> "上拉加载更多"
}

/** 底部上拉加载更多：滚动到底部后继续上滑展开提示行，松手加载一次，杜绝触底自动连发导致的无限加载。 */
@Composable
private fun PullLoadMoreBox(
    node: UiNode,
    env: UiRenderEnv,
    ctx: UiRenderContext,
    listState: androidx.compose.foundation.lazy.LazyListState,
    itemsCount: Int,
    hasMore: Boolean,
    loadBusy: Boolean,
    fontFamily: FontFamily,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    val loadActions = node.events["onEndReached"].orEmpty()
    var pullDistance by remember { mutableFloatStateOf(0f) }
    var loadInProgress by remember { mutableStateOf(false) }
    var loadRequest by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val fullPullPx = with(density) { 60.dp.toPx() }
    val rowHeight = 40.dp
    val rowHeightPx = with(density) { rowHeight.toPx() }
    val bg = env.colorToken("colors.bg", Color(0xFFECEBE6))
    val mu = env.colorToken("colors.mu", Color(0xFF6E6D68))

    fun settlePull() {
        val shouldLoad = pullDistance >= fullPullPx && !loadInProgress && !listState.canScrollForward &&
            hasMore && !loadBusy && itemsCount > 0 && loadActions.isNotEmpty()
        if (shouldLoad) {
            loadInProgress = true
            loadRequest++
        }
        pullDistance = 0f
    }

    LaunchedEffect(loadRequest) {
        if (loadRequest == 0) return@LaunchedEffect
        val startedAt = android.os.SystemClock.elapsedRealtime()
        try {
            env.session.dispatchAll(loadActions, ctx.extras)
            val remaining = 500L - (android.os.SystemClock.elapsedRealtime() - startedAt)
            if (remaining > 0) kotlinx.coroutines.delay(remaining)
        } finally {
            loadInProgress = false
        }
    }

    val expandFraction by animateFloatAsState(
        targetValue = pullLoadExpandTarget(loadInProgress, hasMore, pullDistance, fullPullPx),
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessHigh),
        label = "pull_load_more_expand",
    )
    val expandHeight = rowHeightPx * expandFraction

    Box(
        modifier = modifier
            .clipToBounds()
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        var anchorY: Float? = null
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            if (listState.canScrollForward) {
                                anchorY = null
                                pullDistance = 0f
                            } else {
                                val anchor = anchorY
                                if (anchor == null) {
                                    anchorY = change.position.y
                                    pullDistance = 0f
                                } else {
                                    pullDistance = (anchor - change.position.y).coerceAtLeast(0f)
                                }
                            }
                        }
                        settlePull()
                    }
                }
            },
    ) {
        Box(Modifier.fillMaxSize().graphicsLayer { translationY = -expandHeight }) {
            content()
        }
        Box(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(rowHeight * expandFraction)
                .background(bg).clipToBounds(),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.fillMaxWidth().requiredHeight(rowHeight), contentAlignment = Alignment.Center) {
                val label = pullLoadStatusLabel(loadInProgress, pullDistance, fullPullPx)
                BasicText(text = label, style = TextStyle(color = mu, fontSize = 11.sp, fontFamily = fontFamily))
            }
        }
    }
}

@Composable
private fun LazyRowNode(node: UiNode, env: UiRenderEnv, ctx: UiRenderContext, modifier: Modifier) {
    val items = (evalBindingValue(node.prop("items"), env, ctx) as? List<*>) ?: emptyList<Any?>()
    val spacing = numValue(evalBindingValue(node.prop("spacing"), env, ctx), 8f).dp
    val template = node.template ?: return
    LazyRow(
        modifier = modifier,
        horizontalArrangement = if (spacing.value > 0f) Arrangement.spacedBy(spacing) else Arrangement.Start,
    ) {
        items(
            count = items.size,
            key = { index ->
                val item = items[index]
                val id = if (item is Map<*, *>) item["id"] ?: item["key"] else null
                if (id != null) "row-$id" else "row-$index-${item.hashCode()}"
            },
        ) { index ->
            RenderItemTemplate(node, items[index], index, env, ctx) { childCtx, _ ->
                UiRenderNode(template, env, childCtx)
            }
        }
    }
}

@Composable
private fun LazyGridNode(node: UiNode, env: UiRenderEnv, ctx: UiRenderContext, modifier: Modifier) {
    val items = (evalBindingValue(node.prop("items"), env, ctx) as? List<*>) ?: emptyList<Any?>()
    val columns = numValue(evalBindingValue(node.prop("columns"), env, ctx), 3f).toInt().coerceIn(1, 8)
    val spacing = numValue(evalBindingValue(node.prop("spacing"), env, ctx), 10f).dp
    val template = node.template ?: return
    val gridState = rememberLazyGridState()
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        state = gridState,
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(spacing),
        verticalArrangement = Arrangement.spacedBy(spacing),
    ) {
        items(
            count = items.size,
            key = { index ->
                val item = items[index]
                val id = if (item is Map<*, *>) item["id"] ?: item["key"] else null
                if (id != null) "grid-$id" else "grid-$index-${item.hashCode()}"
            },
        ) { index ->
            RenderItemTemplate(node, items[index], index, env, ctx) { childCtx, _ ->
                UiRenderNode(template, env, childCtx)
            }
        }
    }
}

@Composable
private fun ForEachNode(
    node: UiNode,
    env: UiRenderEnv,
    ctx: UiRenderContext,
    rowScope: RowScope?,
    columnScope: ColumnScope?,
    boxScope: BoxScope?,
) {
    val items = ((evalBindingValue(node.prop("items"), env, ctx) as? List<*>) ?: emptyList<Any?>()).take(200)
    val template = node.template ?: node.children.firstOrNull() ?: return
    items.forEachIndexed { index, item ->
        key("foreach-${node.id}-$index-${item.hashCode()}") {
            RenderItemTemplate(node, item, index, env, ctx) { childCtx, _ ->
                UiRenderNode(template, env, childCtx, rowScope, columnScope, boxScope)
            }
        }
    }
}

@Composable
private fun EndReachedEffect(
    node: UiNode,
    env: UiRenderEnv,
    ctx: UiRenderContext,
    count: Int,
    listState: androidx.compose.foundation.lazy.LazyListState,
) {
    val events = node.events["onEndReached"] ?: return
    val reached by remember(count, listState) {
        derivedStateOf {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            count > 0 && last >= count - 3
        }
    }
    LaunchedEffect(reached, count) {
        if (reached) env.session.dispatchAll(events, ctx.extras)
    }
}

@Composable
private fun AssetImageNode(asset: String, env: UiRenderEnv, modifier: Modifier) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, asset, env.bridge) {
        value = env.bridge.loadAssetImage(asset)
    }
    val b = bitmap
    if (b != null) {
        Image(bitmap = b, contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier)
    } else Box(modifier)
}

