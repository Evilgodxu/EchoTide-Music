package com.yichao.evilgodxu.core.ui.plugin

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yichao.evilgodxu.core.model.uiplugin.UiNode
import com.yichao.evilgodxu.core.model.uiplugin.UiPluginDocument
import com.yichao.evilgodxu.core.ui.LocalIsTopLayer
import com.yichao.evilgodxu.core.ui.LocalScreenActive
import com.yichao.evilgodxu.core.ui.theme.SystemBarAppearance
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * 第三方声明式 UI 的统一入口。只渲染 JSON 节点树，不嵌任何官方页面 Composable。
 */
@Composable
fun JsonUiSurface(
    document: UiPluginDocument,
    bridge: UiHostBridge,
    session: UiSessionController,
    fontFamilies: Map<String, FontFamily>,
    modifier: Modifier = Modifier,
    hostViews: Map<String, @Composable (onClose: () -> Unit) -> Unit> = emptyMap(),
) {
    val windowFlow = remember { MutableStateFlow<Map<String, Any?>>(emptyMap()) }
    val hostProvidesWindow = remember(bridge) { "window" in bridge.scopes }
    val allScopeFlows = remember(document.id, bridge, session, windowFlow, hostProvidesWindow) {
        buildMap<String, kotlinx.coroutines.flow.Flow<Map<String, Any?>>> {
            putAll(bridge.scopes)
            putAll(session.scopeFlows)
            if (!hostProvidesWindow) put("window", windowFlow)
        }
    }
    val stateMaps = remember(allScopeFlows) {
        HashMap<String, SnapshotStateMap<String, Any?>>().apply {
            allScopeFlows.keys.forEach { put(it, mutableStateMapOf()) }
        }
    }
    val configuration = LocalConfiguration.current
    val widthDp = configuration.screenWidthDp.toFloat()
    val heightDp = configuration.screenHeightDp.toFloat()
    SideEffect {
        if (!hostProvidesWindow) {
            val next = mapOf<String, Any?>(
                "widthDp" to widthDp,
                "heightDp" to heightDp,
                "isLandscape" to (widthDp > heightDp),
                "isWide" to (widthDp >= 600f),
            )
            if (windowFlow.value != next) windowFlow.value = next
        }
    }

    allScopeFlows.forEach { (name, flow) ->
        key(name) {
            LaunchedEffect(flow, stateMaps) {
                flow.collect { incoming ->
                    val target = stateMaps[name] ?: return@collect
                    val staleKeys = target.keys.filterNot { incoming.containsKey(it) }
                    staleKeys.forEach { target.remove(it) }
                    incoming.forEach { (k, v) ->
                        if (target[k] != v) target[k] = v
                    }
                }
            }
        }
    }

    SideEffect {
        session.scopeValuesProvider = { scopeName -> stateMaps[scopeName]?.toMap().orEmpty() }
    }

    val coroutineScope = rememberCoroutineScope()
    val env = remember(document, bridge, session, stateMaps, fontFamilies, hostViews) {
        UiRenderEnv(
            document = document,
            bridge = bridge,
            session = session,
            stateMaps = stateMaps,
            fonts = fontFamilies,
            dispatch = { actions, extras -> coroutineScope.launch { session.dispatchAll(actions, extras) } },
            hostViews = hostViews,
        )
    }

    val bg = env.colorToken("colors.bg", Color(0xFFECEBE6))
    // 未提供 theme 作用域的旧主题保持默认开启，只有明确关掉时才跳过整屏墨粉着色器。
    val trueScreenEnabled = stateMaps["theme"]?.get("trueScreenEnabled") as? Boolean ?: true
    val fg = env.colorToken("colors.fg", Color(0xFF191919))
    val fa = env.colorToken("colors.fa", Color(0xFFDCDAD3))
    val mu = env.colorToken("colors.mu", Color(0xFF6E6D68))
    val ln = env.colorToken("colors.ln", Color(0xFFC4C2BB))
    val dark = bg.luminance() < 0.5f
    val baseScheme = if (dark) darkColorScheme() else lightColorScheme()
    val colorScheme = baseScheme.copy(
        primary = fg,
        onPrimary = bg,
        background = bg,
        onBackground = fg,
        surface = bg,
        onSurface = fg,
        surfaceVariant = fa,
        onSurfaceVariant = mu,
        outline = ln,
        outlineVariant = ln,
    )

    val isTopLayer = LocalIsTopLayer.current
    val lightBarsToken = document.tokens["statusBar.lightIcons"]?.toBooleanStrictOrNull() ?: !dark
    PluginSystemBarsEffect(isTopLayer, lightBarsToken)
    PluginBackHandler(session, enabled = isTopLayer)

    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var tonerRootCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    MaterialTheme(colorScheme = colorScheme) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(bg)
                .pointerInput(focusManager, keyboardController) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.type == PointerEventType.Press) {
                                focusManager.clearFocus()
                                keyboardController?.hide()
                            }
                        }
                    }
                }
                .onGloballyPositioned { tonerRootCoords = it }
                .then(if (trueScreenEnabled) Modifier.paperTonerSurface(bg) else Modifier),
        ) {
            CompositionLocalProvider(LocalPaperTonerRoot provides tonerRootCoords) {
                val shell = document.shell
                if (shell != null) {
                    UiRenderNode(shell, env)
                } else {
                    UiRenderNode(UiNode(type = "RouteView"), env)
                }
                val shellHasSheetHost = remember(shell) { containsNodeType(shell, "SheetHost") }
                if (!shellHasSheetHost) {
                    SheetOverlayHost(env)
                }
            }
        }
    }
}

@Composable
private fun PluginSystemBarsEffect(active: Boolean, lightIcons: Boolean) {
    val activeState = LocalScreenActive.current
    SideEffect {
        if (active && activeState) {
            SystemBarAppearance.isLightStatusBars = lightIcons
            SystemBarAppearance.isLightNavigationBars = lightIcons
        }
    }
}

@Composable
private fun PluginBackHandler(session: UiSessionController, enabled: Boolean) {
    val state by session.state.collectAsStateWithLifecycle()
    BackHandler(enabled = enabled && session.canHandleBackFor(state)) {
        session.handleBack()
    }
}

@Composable
internal fun SheetOverlayHost(env: UiRenderEnv) {
    val state by env.session.state.collectAsStateWithLifecycle()
    var lastSheet by remember { mutableStateOf(state.activeSheet) }
    LaunchedEffect(state.activeSheet) {
        if (state.activeSheet != null) lastSheet = state.activeSheet
    }
    val effectiveSheet = state.activeSheet ?: lastSheet
    val sheetNode = effectiveSheet?.let { env.document.sheets[it] }
    val dismissOnScrim = sheetNode?.let { n ->
        (n.props["dismissOnScrim"] as? com.yichao.evilgodxu.core.model.uiplugin.UiBinding.Const)?.value
    }?.let { boolValue(it, true) } ?: true
    val bg = env.colorToken("colors.bg", Color(0xFFECEBE6))
    val scrimColor = if (env.document.tokens.containsKey("colors.scrim")) env.colorToken("colors.scrim", Color.Black) else Color.Black

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        AnimatedVisibility(
            visible = state.activeSheet != null,
            enter = fadeIn(tween(380, easing = SheetAppleEase)),
            exit = fadeOut(tween(280, easing = SheetAppleEase)),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(scrimColor.copy(alpha = 0.26f))
                    .then(
                        if (dismissOnScrim) Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { env.session.handleBack() },
                        ) else Modifier,
                    ),
            )
        }

        val windowInfo = LocalWindowInfo.current
        val density = LocalDensity.current
        val maxSheetHeightDp = with(density) { windowInfo.containerSize.height.toDp() } * 0.9f
        AnimatedVisibility(
            visible = state.activeSheet != null && sheetNode != null,
            enter = slideInVertically(tween(460, easing = SheetAppleEase)) { it },
            exit = slideOutVertically(tween(340, easing = SheetAppleEase)) { it },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxSheetHeightDp)
                    .background(bg)
                    .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)),
            ) {
                if (sheetNode != null) UiRenderNode(sheetNode, env)
            }
        }
    }
}

private val SheetAppleEase = CubicBezierEasing(.32f, .72f, 0f, 1f)

internal fun containsNodeType(node: UiNode?, targetType: String): Boolean {
    if (node == null) return false
    if (node.type == targetType) return true
    if (node.children.any { containsNodeType(it, targetType) }) return true
    if (containsNodeType(node.template, targetType)) return true
    if (containsNodeType(node.thenNode, targetType) || containsNodeType(node.elseNode, targetType)) return true
    return node.branches.any { containsNodeType(it.node, targetType) }
}
