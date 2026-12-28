package com.yichao.evilgodxu.core.model.uiplugin

import kotlinx.serialization.Serializable

import com.yichao.evilgodxu.core.model.LyricLine

object UiPluginProtocol {
    const val SCHEMA_VERSION: Int = 1
    const val HOST_ENGINE_VERSION: Int = 1

    val SCOPES: Set<String> = setOf(
        "player", "lyrics", "time", "library", "playlists", "queue", "picker", "search", "sourceTracks",
        "timer", "device", "theme", "window", "capabilities", "route", "sheet", "local",
        "args", "item", "index", "isCurrentTrack", "isFavorite", "event",
    )

    val NODE_TYPES: Set<String> = setOf(
        "Box", "Row", "Column", "Spacer", "Text", "Icon", "Rule", "Badge",
        "Cover", "ProgressBar", "BatteryIndicator", "Lyrics", "LyricStrip",
        "Button", "IconButton", "TextField", "Switch", "Checkbox",
        "LazyColumn", "LazyRow", "LazyVerticalGrid", "ForEach",
        "If", "When", "Match", "Component", "RouteView", "SheetHost", "HostView",
    )

    val NAVIGATION_ACTIONS: Set<String> = setOf(
        "nav.tab", "nav.open", "nav.replace", "nav.back", "nav.openSheet", "nav.closeSheet",
        "local.set", "local.toggle", "host.switchToOfficial", "host.openSettings", "host.openSpectrum",
        "host.openMetadata", "audio.openPanel", "audio.closePanel",
    )

    val HOST_ACTIONS: Set<String> = setOf(
        "player.toggle", "player.play", "player.pause", "player.next", "player.previous",
        "player.seekFraction", "player.seekMs", "player.cycleMode", "player.setMode",
        "track.toggleFavorite", "track.playFromSource", "track.togglePlayNext",
        "track.removeFromQueue", "queue.playAt", "queue.switchToQueue", "queue.clearPlayNext",
        "playlist.create", "playlist.rename", "playlist.delete", "playlist.toggleTrack",
        "playlist.removeTrack", "playlist.moveTrack", "playlist.openPicker",
        "search.setQuery", "search.submit", "search.clear", "search.setSource",
        "search.historyClick", "search.historyRemove", "search.historyClear",
        "search.loadMore", "search.resultClick", "search.qualitySelect", "search.qualityDismiss",
        "timer.setMinutes", "timer.start", "timer.stop", "host.refreshLibrary", "lyrics.seekLine",
        "source.load", "source.playAll", "lyrics.requestMetadata", "lyrics.adjustOffset",
        "track.share", "playlist.switchSource", "source.refresh",
        "sourceTracks.setTab", "sourceTracks.setQuery", "sourceTracks.setSort", "sourceTracks.playVisible", "lyrics.toggleTranslation",
        "timer.adjustCustom", "theme.setTrueScreen",
    )

    val ALL_ACTIONS: Set<String> = NAVIGATION_ACTIONS + HOST_ACTIONS
}

data class UiDiagnostic(
    val path: String,
    val message: String,
) {
    override fun toString(): String = "$path: $message"
}

sealed interface UiTemplatePart {
    data class Text(val value: String) : UiTemplatePart
    data class Expression(val expr: UiExpr) : UiTemplatePart
}

/** 在导入阶段编译完成的值模板；纯函数，运行时只读快照作用域 */
class UiCompiledTemplate(
    val parts: List<UiTemplatePart>,
    val referencedScopes: Set<String>,
) {
    fun evaluate(resolve: (List<String>) -> Any?): Any? {
        if (parts.isEmpty()) return ""
        if (parts.size == 1) {
            return when (val part = parts.first()) {
                is UiTemplatePart.Text -> part.value
                is UiTemplatePart.Expression -> part.expr.eval(resolve)
            }
        }
        val out = StringBuilder()
        parts.forEach { part ->
            val value = when (part) {
                is UiTemplatePart.Text -> part.value
                is UiTemplatePart.Expression -> part.expr.eval(resolve)
            }
            when (value) {
                null -> Unit
                is Double -> if (value % 1.0 == 0.0) out.append(value.toLong()) else out.append(value)
                is Float -> if (value % 1.0f == 0f) out.append(value.toLong()) else out.append(value)
                else -> out.append(value)
            }
        }
        return out.toString()
    }
}

sealed interface UiBinding {
    val referencedScopes: Set<String>

    fun evaluate(resolve: (List<String>) -> Any?): Any?

    data class Const(val value: Any?) : UiBinding {
        override val referencedScopes: Set<String> = emptySet()
        override fun evaluate(resolve: (List<String>) -> Any?): Any? = value
    }

    data class Dynamic(val template: UiCompiledTemplate) : UiBinding {
        override val referencedScopes: Set<String> get() = template.referencedScopes
        override fun evaluate(resolve: (List<String>) -> Any?): Any? = template.evaluate(resolve)
    }
}

data class UiActionSpec(
    val name: String,
    val params: Map<String, UiBinding>,
    val condition: UiBinding? = null,
)

data class UiWhenBranch(
    val condition: UiBinding?,
    val node: UiNode,
)

data class UiFontFaceSpec(
    val weight: Int,
    val italic: Boolean,
    val asset: String,
    /** 可变字体需写入 'wght' 轴再构建；静态字体写入可变轴会被忽略或报错。 */
    val variable: Boolean = false,
)

data class UiFontSpec(
    val fallbackSystem: String = "serif",
    val faces: List<UiFontFaceSpec> = emptyList(),
    val fallbackTokens: List<String> = emptyList(),
)

data class UiNode(
    val type: String,
    val id: String? = null,
    val key: UiBinding? = null,
    val visible: UiBinding? = null,
    val layout: Map<String, UiBinding> = emptyMap(),
    val props: Map<String, UiBinding> = emptyMap(),
    val args: Map<String, UiBinding> = emptyMap(),
    val events: Map<String, List<UiActionSpec>> = emptyMap(),
    val children: List<UiNode> = emptyList(),
    val template: UiNode? = null,
    val condition: UiBinding? = null,
    val thenNode: UiNode? = null,
    val elseNode: UiNode? = null,
    val branches: List<UiWhenBranch> = emptyList(),
) {
    fun prop(name: String): UiBinding? = props[name]
    fun layoutVal(name: String): UiBinding? = layout[name]

    /** 本节点自身表达式依赖的作用域（子节点由各自组合作用域自行订阅） */
    val ownScopes: Set<String> by lazy {
        val set = mutableSetOf<String>()
        visible?.referencedScopes?.let(set::addAll)
        key?.referencedScopes?.let(set::addAll)
        condition?.referencedScopes?.let(set::addAll)
        layout.values.forEach { set.addAll(it.referencedScopes) }
        props.values.forEach { set.addAll(it.referencedScopes) }
        args.values.forEach { set.addAll(it.referencedScopes) }
        events.values.flatten().forEach { action ->
            action.condition?.referencedScopes?.let(set::addAll)
            action.params.values.forEach { set.addAll(it.referencedScopes) }
        }
        set
    }
}

data class UiPluginDocument(
    val schemaVersion: Int,
    val minEngineVersion: Int,
    val id: String,
    val name: String,
    val version: String,
    val author: String,
    val license: String,
    val sourceUrl: String,
    val startRoute: String,
    val rootRoutes: List<String>,
    val backToStartRoute: Boolean,
    val backTargetRoutes: Map<String, String> = emptyMap(),
    val tokens: Map<String, String>,
    val fonts: Map<String, UiFontSpec>,
    val licenses: List<String>,
    val shell: UiNode?,
    val routes: Map<String, UiNode>,
    val sheets: Map<String, UiNode>,
    val components: Map<String, UiNode>,
    val nodeCount: Int,
)

data class UiLyricsSnapshot(
    val trackId: Long? = null,
    val lines: List<LyricLine> = emptyList(),
    val isPlaying: Boolean = false,
    val loading: Boolean = false,
    val failed: Boolean = false,
)

@Serializable
data class UiInstalledPlugin(
    val id: String,
    val name: String,
    val version: String,
    val author: String,
    val license: String,
    val contentHash: String,
    val sizeBytes: Long,
    val installedAtMs: Long,
    val sourceUrl: String = "",
    val disabledForSafety: Boolean = false,
    val licenseFiles: List<String> = emptyList(),
)
