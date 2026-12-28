package com.yichao.evilgodxu.core.ui.plugin

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.yichao.evilgodxu.core.model.uiplugin.EtuiArchive
import com.yichao.evilgodxu.core.model.uiplugin.UiActionSpec
import com.yichao.evilgodxu.core.model.uiplugin.UiBinding
import com.yichao.evilgodxu.core.model.uiplugin.UiNode
import com.yichao.evilgodxu.core.model.uiplugin.UiPluginDocument
import com.yichao.evilgodxu.core.ui.LocalCoverVisuals
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File

/**
 * 单个快照用例配置。
 * - [route]：目标路由（为空则用主题 startRoute）；[sheet]：目标弹层名。
 * - [fromRoute]：非空时先落在该路由稳定 [initialSettleMs] 毫秒，再触发到 [route]（或打开 [sheet]）的转场，随后按 [advanceStepsMs] 逐步出图。
 * - [advanceStepsMs]：每一步相对上一步推进的动画毫秒数（<=0 时推进一帧），元素个数决定出几张 PNG。
 * - [scopes]：按作用域字段覆盖默认假数据，例如 `mapOf("lyrics" to mapOf("translation" to "译文"))`。
 * - [tokenOverrides]：覆盖文档 tokens，例如 `mapOf("colors.bg" to "#1E1D1A", "colors.fg" to "#ECEBE6")` 模拟深色纸面。
 */
data class UiSnapshotCase(
    val name: String,
    val route: String? = null,
    val fromRoute: String? = null,
    val sheet: String? = null,
    val sheetParams: Map<String, Any?> = emptyMap(),
    val routeParams: Map<String, Any?> = emptyMap(),
    val local: Map<String, Any?> = emptyMap(),
    val initialSettleMs: Long = 600L,
    val scopes: Map<String, Map<String, Any?>> = emptyMap(),
    val tokenOverrides: Map<String, String> = emptyMap(),
    val widthPx: Int = 1080,
    val heightPx: Int = 2400,
    val advanceStepsMs: List<Long> = listOf(600L),
    val expectTexts: List<String> = emptyList(),
    val minSemanticsNodes: Int = 6,
    val strictOverlap: Boolean = false,
    val failOnErrorIssues: Boolean = true,
)

data class UiSnapshotFrame(
    val caseName: String,
    val label: String,
    val pngFile: File,
    val widthPx: Int,
    val heightPx: Int,
    val nodes: List<UiSnapshotNodeInfo>,
    val issues: List<UiLayoutIssue>,
) {
    val errors: List<UiLayoutIssue> get() = issues.filter { it.level == UiLayoutIssueLevel.ERROR }
}

/**
 * 本地 JVM 原生图形快照引擎：在内存 Activity 中运行真实 Compose 节点树，把画面画到 Bitmap 并导出语义树坐标。
 *
 * 说明：根节点 paperTonerSurface 的全局 RuntimeShader 采用真机 AGSL 语法，桌面 Skia 不兼容，因此本引擎使用与
 * JsonUiSurface 相同的主题、状态收集和弹层挂载，但默认不叠加这层根滤镜；如需渲染 HostView（如原生队列面板），
 * 可通过 [renderCases] 的 hostViews 参数显式注入，未注入的 HostView 画成占位框避免误判为空白。
 */
class UiThemeSnapshotter(
    private val rule: AndroidComposeTestRule<*, UiSnapshotActivity>,
    private val positionMs: Long = UiSnapshotDefaults.DEFAULT_POSITION_MS,
) {
    private data class CaseBundle(
        val key: Int,
        val case: UiSnapshotCase,
        val document: UiPluginDocument,
        val bridge: UiSnapshotBridge,
        val session: UiSessionController,
        val fontFamilies: Map<String, FontFamily>,
        val hostViews: Map<String, @Composable (onClose: () -> Unit) -> Unit>,
        val coverVisuals: com.yichao.evilgodxu.core.ui.CoverVisuals,
    )

    fun renderCases(
        document: UiPluginDocument,
        archive: EtuiArchive?,
        cases: List<UiSnapshotCase>,
        outDir: File,
        hostViews: Map<String, @Composable (onClose: () -> Unit) -> Unit> = emptyMap(),
    ): List<UiSnapshotFrame> {
        outDir.mkdirs()
        val activeBundle: MutableState<CaseBundle?> = mutableStateOf(null)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            val bundle = activeBundle.value
            if (bundle != null) {
                key(bundle.key) {
                    CompositionLocalProvider(LocalCoverVisuals provides bundle.coverVisuals) {
                        SnapshotHost(bundle.document, bundle.bridge, bundle.session, bundle.fontFamilies, bundle.hostViews)
                    }
                }
            }
        }

        val allFrames = mutableListOf<UiSnapshotFrame>()
        val failures = mutableListOf<String>()
        val placeholderViews = defaultHostViews(document, hostViews)
        val sharedFonts = UiSnapshotDefaults.fontFamilies(document, archive, File(outDir, "_fonts"))
        val tokenDocCache = mutableMapOf<Map<String, String>, UiPluginDocument>()
        var bundleSeq = 0

        for (case in cases) {
            activeBundle.value = null
            advanceAndWait(0L)
            val doc = if (case.tokenOverrides.isEmpty()) {
                document
            } else {
                tokenDocCache.getOrPut(case.tokenOverrides) {
                    if (archive != null) UiThemeSnapshotLoader.withTokenOverrides(archive, case.tokenOverrides)
                    else document.copy(tokens = document.tokens + case.tokenOverrides)
                }
            }
            val scopeValues = UiSnapshotDefaults.mergeScopes(UiSnapshotDefaults.defaultScopes(positionMs), case.scopes)
            val bridge = UiSnapshotBridge(scopeValues, UiSnapshotDefaults.lyricSnapshot(), UiSnapshotDefaults.tracks(), positionMs)
            val session = UiSessionController(doc, bridge)
            session.scopeValuesProvider = { name -> scopeValues[name].orEmpty() }

            val initialRoute = case.fromRoute ?: case.route
            runBlocking {
                if (initialRoute != null) dispatchRoute(session, doc, initialRoute, case.routeParams)
                if (case.local.isNotEmpty()) {
                    for ((k, v) in case.local) {
                        session.dispatch(UiActionSpec("local.set", mapOf("key" to UiBinding.Const(k), "value" to UiBinding.Const(v))), emptyMap())
                    }
                }
                if (case.fromRoute == null && case.sheet != null) dispatchSheet(session, doc, case.sheet, case.sheetParams)
            }

            val bundle = CaseBundle(
                key = ++bundleSeq,
                case = case,
                document = doc,
                bridge = bridge,
                session = session,
                fontFamilies = sharedFonts,
                hostViews = placeholderViews,
                coverVisuals = UiSnapshotDefaults.coverVisuals(UiSnapshotDefaults.coverBitmap(case.name.hashCode())),
            )
            activeBundle.value = bundle
            advanceAndWait(0L)
            val decor = rule.activity.window.decorView
            measureAndLayoutExact(decor, case.widthPx, case.heightPx)
            rule.waitForIdle()

            if (case.fromRoute != null) {
                advanceAndWait(case.initialSettleMs)
                rule.runOnIdle {
                    runBlocking {
                        if (case.route != null) dispatchRoute(session, doc, case.route, case.routeParams)
                        if (case.sheet != null) dispatchSheet(session, doc, case.sheet, case.sheetParams)
                    }
                }
            }

            var elapsedMs = 0L
            val steps = case.advanceStepsMs.ifEmpty { listOf(600L) }
            steps.forEachIndexed { stepIndex, delta ->
                advanceAndWait(delta)
                elapsedMs += delta.coerceAtLeast(0L)
                measureAndLayoutExact(decor, case.widthPx, case.heightPx)
                rule.waitForIdle()

                val isLastStep = stepIndex == steps.lastIndex
                val label = if (steps.size == 1) "settled" else "t${elapsedMs}ms"
                val fileName = if (steps.size == 1) "${safeFileName(case.name)}.png" else "${safeFileName(case.name)}@${elapsedMs}ms.png"
                val pngFile = File(outDir, fileName)
                writePng(decor, pngFile, case.widthPx, case.heightPx)

                val nodes = collectSemanticNodes()
                val issues = UiLayoutAudit.audit(
                    nodes = nodes,
                    widthPx = case.widthPx,
                    heightPx = case.heightPx,
                    minSemanticsNodes = case.minSemanticsNodes,
                    strictOverlap = isLastStep && case.strictOverlap,
                ).toMutableList()
                if (isLastStep) {
                    for (expected in case.expectTexts) {
                        if (nodes.none { it.text.contains(expected) }) {
                            issues += UiLayoutIssue(UiLayoutIssueLevel.ERROR, "MISSING_EXPECTED_TEXT", "未找到期望文本 [$expected]")
                        }
                    }
                }
                val frame = UiSnapshotFrame(case.name, label, pngFile, case.widthPx, case.heightPx, nodes, issues)
                allFrames += frame
                writeFrameJson(File(outDir, fileName.removeSuffix(".png") + ".json"), frame)
                if (case.failOnErrorIssues && frame.errors.isNotEmpty()) {
                    failures += "${case.name}/$label: ${frame.errors.joinToString(" | ") { "${it.rule}: ${it.message}" }}"
                }
            }
        }
        writeIndexJson(File(outDir, "index.json"), allFrames)
        activeBundle.value = null
        advanceAndWait(0L)
        if (failures.isNotEmpty()) throw AssertionError("快照布局检查未通过：\n" + failures.joinToString("\n"))
        return allFrames
    }

    private fun advanceAndWait(deltaMs: Long) {
        if (deltaMs > 0L) rule.mainClock.advanceTimeBy(deltaMs) else rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
    }

    private fun measureAndLayoutExact(view: android.view.View, w: Int, h: Int) {
        rule.runOnIdle {
            view.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(h, android.view.View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, w, h)
        }
    }

    private suspend fun dispatchRoute(session: UiSessionController, doc: UiPluginDocument, route: String, params: Map<String, Any?>) {
        if (route !in doc.routes) throw IllegalArgumentException("主题中不存在路由：$route")
        val action = if (route in doc.rootRoutes) "nav.tab" else "nav.open"
        session.dispatch(UiActionSpec(action, mapOf("route" to UiBinding.Const(route)) + params.mapValues { UiBinding.Const(it.value) }), emptyMap())
    }

    private suspend fun dispatchSheet(session: UiSessionController, doc: UiPluginDocument, sheet: String, params: Map<String, Any?>) {
        if (sheet !in doc.sheets) throw IllegalArgumentException("主题中不存在弹层：$sheet")
        session.dispatch(UiActionSpec("nav.openSheet", mapOf("sheet" to UiBinding.Const(sheet)) + params.mapValues { UiBinding.Const(it.value) }), emptyMap())
    }

    private fun writePng(view: android.view.View, file: File, w: Int, h: Int) {
        file.parentFile?.mkdirs()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
    }

    private fun collectSemanticNodes(): List<UiSnapshotNodeInfo> {
        val out = mutableListOf<UiSnapshotNodeInfo>()
        fun walk(node: androidx.compose.ui.semantics.SemanticsNode, parentId: Int?) {
            val r = node.boundsInWindow
            val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }.orEmpty()
            val cd = node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString("").orEmpty()
            val clickable = node.config.getOrNull(SemanticsActions.OnClick) != null
            out += UiSnapshotNodeInfo(
                node.id, parentId, text, cd, clickable,
                UiSnapshotBounds(r.left, r.top, r.right, r.bottom),
                layoutWidthPx = node.size.width.toFloat(),
                layoutHeightPx = node.size.height.toFloat(),
            )
            node.children.forEach { walk(it, node.id) }
        }
        walk(rule.onRoot().fetchSemanticsNode(), null)
        return out
    }

    private fun defaultHostViews(
        document: UiPluginDocument,
        supplied: Map<String, @Composable (onClose: () -> Unit) -> Unit>,
    ): Map<String, @Composable (onClose: () -> Unit) -> Unit> {
        val names = linkedSetOf("queue", "playlistSwitcher")
        fun scan(n: UiNode) {
            if (n.type == "HostView") {
                (n.props["view"] as? UiBinding.Const)?.value?.toString()?.let { names += it }
            }
            n.children.forEach(::scan)
            n.thenNode?.let(::scan)
            n.elseNode?.let(::scan)
            n.template?.let(::scan)
            n.branches.forEach { scan(it.node) }
        }
        document.shell?.let(::scan)
        document.routes.values.forEach(::scan)
        document.sheets.values.forEach(::scan)
        val result = mutableMapOf<String, @Composable (onClose: () -> Unit) -> Unit>()
        for (name in names) {
            result[name] = supplied[name] ?: { _ -> PlaceholderHostView(name) }
        }
        return result
    }

    private fun writeFrameJson(file: File, frame: UiSnapshotFrame) {
        val obj = JsonObject(
            mapOf(
                "case" to JsonPrimitive(frame.caseName),
                "label" to JsonPrimitive(frame.label),
                "png" to JsonPrimitive(frame.pngFile.name),
                "widthPx" to JsonPrimitive(frame.widthPx),
                "heightPx" to JsonPrimitive(frame.heightPx),
                "issues" to JsonArray(frame.issues.map { issue ->
                    JsonObject(mapOf("level" to JsonPrimitive(issue.level.name), "rule" to JsonPrimitive(issue.rule), "message" to JsonPrimitive(issue.message)))
                }),
                "nodes" to JsonArray(frame.nodes.map { n ->
                    JsonObject(
                        mapOf(
                            "id" to JsonPrimitive(n.id),
                            "text" to JsonPrimitive(n.text),
                            "contentDescription" to JsonPrimitive(n.contentDescription),
                            "clickable" to JsonPrimitive(n.clickable),
                            "left" to JsonPrimitive(n.bounds.left.toInt()),
                            "top" to JsonPrimitive(n.bounds.top.toInt()),
                            "right" to JsonPrimitive(n.bounds.right.toInt()),
                            "bottom" to JsonPrimitive(n.bounds.bottom.toInt()),
                            "layoutWidthPx" to JsonPrimitive(n.layoutWidthPx.toInt()),
                            "layoutHeightPx" to JsonPrimitive(n.layoutHeightPx.toInt()),
                        ),
                    )
                }),
            ),
        )
        file.writeText(prettyJson(obj), Charsets.UTF_8)
    }

    private fun writeIndexJson(file: File, frames: List<UiSnapshotFrame>) {
        val arr = JsonArray(frames.map { f ->
            JsonObject(
                mapOf(
                    "case" to JsonPrimitive(f.caseName),
                    "label" to JsonPrimitive(f.label),
                    "png" to JsonPrimitive(f.pngFile.name),
                    "errorCount" to JsonPrimitive(f.errors.size),
                    "warningCount" to JsonPrimitive(f.issues.size - f.errors.size),
                    "nodeCount" to JsonPrimitive(f.nodes.size),
                ),
            )
        })
        file.writeText(prettyJson(arr), Charsets.UTF_8)
    }

    private fun prettyJson(el: kotlinx.serialization.json.JsonElement): String =
        kotlinx.serialization.json.Json { prettyPrint = true }.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), el)

    private fun safeFileName(raw: String): String = raw.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_")
}

@Composable
private fun PlaceholderHostView(name: String) {
    Box(
        modifier = Modifier.fillMaxSize().padding(16.dp).border(1.dp, Color(0xFF8A8880), RoundedCornerShape(8.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Text("原生视图占位：$name", color = Color(0xFF6E6D68))
    }
}

@Composable
private fun SnapshotHost(
    document: UiPluginDocument,
    bridge: UiHostBridge,
    session: UiSessionController,
    fonts: Map<String, FontFamily>,
    hostViews: Map<String, @Composable (onClose: () -> Unit) -> Unit>,
) {
    val allScopeFlows = remember(document.id, bridge, session) {
        buildMap<String, Flow<Map<String, Any?>>> {
            putAll(bridge.scopes)
            putAll(session.scopeFlows)
        }
    }
    val stateMaps = remember(allScopeFlows) {
        HashMap<String, SnapshotStateMap<String, Any?>>().apply {
            allScopeFlows.keys.forEach { put(it, mutableStateMapOf()) }
        }
    }
    allScopeFlows.forEach { (name, flow) ->
        key(name) {
            LaunchedEffect(flow, stateMaps) {
                flow.collect { incoming ->
                    val target = stateMaps[name] ?: return@collect
                    val staleKeys = target.keys.filterNot { incoming.containsKey(it) }
                    staleKeys.forEach { target.remove(it) }
                    incoming.forEach { (k, v) -> if (target[k] != v) target[k] = v }
                }
            }
        }
    }
    SideEffect {
        session.scopeValuesProvider = { scopeName -> stateMaps[scopeName]?.toMap().orEmpty() }
    }
    val coroutineScope = rememberCoroutineScope()
    val env = remember(document, bridge, session, stateMaps, fonts, hostViews) {
        UiRenderEnv(
            document = document,
            bridge = bridge,
            session = session,
            stateMaps = stateMaps,
            fonts = fonts,
            dispatch = { actions, extras -> coroutineScope.launch { session.dispatchAll(actions, extras) } },
            hostViews = hostViews,
        )
    }

    val bg = env.colorToken("colors.bg", Color(0xFFECEBE6))
    val fg = env.colorToken("colors.fg", Color(0xFF191919))
    val fa = env.colorToken("colors.fa", Color(0xFFDCDAD3))
    val mu = env.colorToken("colors.mu", Color(0xFF6E6D68))
    val ln = env.colorToken("colors.ln", Color(0xFFC4C2BB))
    val dark = bg.luminance() < 0.5f
    val baseScheme = if (dark) darkColorScheme() else lightColorScheme()
    val colorScheme = baseScheme.copy(
        primary = fg, onPrimary = bg, background = bg, onBackground = fg, surface = bg, onSurface = fg,
        surfaceVariant = fa, onSurfaceVariant = mu, outline = ln, outlineVariant = ln,
    )
    MaterialTheme(colorScheme = colorScheme) {
        Box(Modifier.fillMaxSize().background(bg)) {
            val shell = document.shell
            if (shell != null) UiRenderNode(shell, env) else UiRenderNode(UiNode(type = "RouteView"), env)
            val shellHasSheetHost = remember(shell) { containsNodeType(shell, "SheetHost") }
            if (!shellHasSheetHost) SheetOverlayHost(env)
        }
    }
}

