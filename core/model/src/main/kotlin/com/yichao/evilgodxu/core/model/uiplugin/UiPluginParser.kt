package com.yichao.evilgodxu.core.model.uiplugin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

sealed interface UiParseResult {
    data class Success(val document: UiPluginDocument, val warnings: List<UiDiagnostic> = emptyList()) : UiParseResult
    data class Failure(val errors: List<UiDiagnostic>) : UiParseResult
}

object UiPluginParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = false }

    private val allowedLayout = setOf(
        "width", "height", "minWidth", "minHeight", "maxWidth", "maxHeight",
        "fillMaxWidth", "fillMaxHeight", "fillMaxSize", "weight", "weightFill", "aspectRatio",
        "padding", "margin", "align", "horizontalAlignment", "verticalAlignment", "statusBarsPadding", "navigationBarsPadding",
        "horizontalArrangement", "verticalArrangement", "spacedBy", "clip", "zIndex", "statusBand",
    )

    private val allowedProps = setOf(
        "text", "color", "contentColor", "background", "backgroundColor", "borderColor", "borderWidth", "cornerRadius",
        "alpha", "fontSize", "fontSizeSp", "fontWeight", "font", "fontFamily", "lineHeight", "letterSpacing", "maxLines",
        "overflow", "textAlign", "textStyle", "changeEffect", "icon", "size", "iconSize", "tint", "iconTint", "iconStyle",
        "shapePreset", "pressPreset", "thickness", "dotted", "double", "count", "label", "subtitle", "value", "checked",
        "enabled", "placeholder", "singleLine", "maxLength", "keyboardAction", "items", "columns", "itemWidth", "spacing", "centered",
        "rowSpacing", "preset", "trackId", "showTranslation", "anchor", "lineSpacing", "draggable", "formatLabel",
        "showTimes", "showDurationBadges", "buffering", "durationMs", "positionMs", "level", "percent", "charging", "route",
        "transition", "component", "direction", "showHandle", "title", "message", "dismissOnScrim", "maxHeightFraction",
        "verticalBias", "horizontalBias", "border", "shadow", "fadeEdges", "frame", "paperTint", "motionLevel", "asset",
        "variant", "view", "overscroll", "autoFocus", "coverUrl", "noBarsRoutes", "pullLoad", "hasMore", "loadBusy",
    )

    private val systemFonts = setOf("default", "sans", "sansSerif", "serif", "monospace")

    fun parse(jsonText: String): UiParseResult {
        if (jsonText.encodeToByteArray().size > 2 * 1024 * 1024) {
            return UiParseResult.Failure(listOf(UiDiagnostic("$", "单个 JSON 超过 2 MiB 上限")))
        }
        val root = try {
            json.parseToJsonElement(jsonText) as? JsonObject
                ?: return UiParseResult.Failure(listOf(UiDiagnostic("$", "根节点必须是 JSON 对象")))
        } catch (e: Exception) {
            return UiParseResult.Failure(listOf(UiDiagnostic("$", "JSON 语法错误：${e.message.orEmpty().take(180)}")))
        }
        val reader = Reader(root)
        return reader.run()
    }

    private class Reader(private val root: JsonObject) {
        private val errors = mutableListOf<UiDiagnostic>()
        private val warnings = mutableListOf<UiDiagnostic>()
        private val compiler = UiExprCompiler()
        private var tokens: Map<String, String> = emptyMap()
        private var nodeCount = 0
        private var componentNodes: Map<String, UiNode> = emptyMap()

        fun run(): UiParseResult {
            val schemaVersion = root.int("schemaVersion", 0)
            if (schemaVersion != UiPluginProtocol.SCHEMA_VERSION) {
                error("$.schemaVersion", "仅支持 schemaVersion=${UiPluginProtocol.SCHEMA_VERSION}，当前为 $schemaVersion")
            }
            val minEngine = root.int("minEngineVersion", 1)
            if (minEngine > UiPluginProtocol.HOST_ENGINE_VERSION) {
                error("$.minEngineVersion", "插件要求引擎版本 $minEngine，高于宿主 ${UiPluginProtocol.HOST_ENGINE_VERSION}")
            }
            val id = root.str("id").orEmpty()
            if (!Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$").matches(id)) {
                error("$.id", "插件 id 格式不合法（1–64 位字母数字 ._-）")
            }
            val name = root.str("name").orEmpty()
            if (name.isBlank()) error("$.name", "插件名称不能为空")
            val tokensObj = root.obj("tokens")
            tokens = flattenTokens(tokensObj, "")

            val fonts = parseFonts(root.obj("fonts"))
            val licenses = (root.arr("licenses") ?: JsonArray(emptyList())).mapNotNull {
                (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content
            }
            licenses.forEach { p ->
                if (!isSafeRelativePath(p)) error("$.licenses", "不安全的许可文件路径 $p")
            }

            componentNodes = root.obj("components")?.mapValues { (key, el) ->
                parseNode(el, "$.components.$key", 1)
            }.orEmpty()

            val routes = root.obj("routes")?.mapValues { (key, el) ->
                parseNode(el, "$.routes.$key", 1)
            }.orEmpty()
            if (routes.isEmpty()) error("$.routes", "至少声明一个路由页面")

            val sheets = root.obj("sheets")?.mapValues { (key, el) ->
                parseNode(el, "$.sheets.$key", 1)
            }.orEmpty()

            val shell = root.obj("shell")?.let { parseNode(it, "$.shell", 1) }
            val startRoute = root.str("startRoute").orEmpty()
            if (startRoute !in routes) error("$.startRoute", "起始路由 '$startRoute' 未在 routes 中定义")
            val rootRoutes = root.arr("rootRoutes")?.mapNotNull { (it as? JsonPrimitive)?.content }
                ?: if (startRoute.isBlank()) emptyList() else listOf(startRoute)
            rootRoutes.forEach { if (it !in routes) error("$.rootRoutes", "根路由 '$it' 未定义") }

            val backTargetRoutes = linkedMapOf<String, String>()
            (root.obj("backTargetRoutes") ?: JsonObject(emptyMap())).forEach { (from, value) ->
                val to = (value as? JsonPrimitive)?.contentOrNull
                if (to == null || from !in routes || to !in routes || from == to) {
                    error("$.backTargetRoutes.$from", "返回重定向 '$from' -> '$to' 无效，必须指向不同的已定义路由")
                } else {
                    backTargetRoutes[from] = to
                }
            }

            if (errors.isNotEmpty()) return UiParseResult.Failure(errors.take(50))

            val doc = UiPluginDocument(
                schemaVersion = schemaVersion,
                minEngineVersion = minEngine,
                id = id,
                name = name,
                version = root.str("version").orEmpty().ifBlank { "1.0.0" },
                author = root.str("author").orEmpty(),
                license = root.str("license").orEmpty(),
                sourceUrl = root.str("sourceUrl").orEmpty(),
                startRoute = startRoute,
                rootRoutes = rootRoutes.distinct(),
                backToStartRoute = root.bool("backToStartRoute", true),
                backTargetRoutes = backTargetRoutes,
                tokens = tokens,
                fonts = fonts,
                licenses = licenses,
                shell = shell,
                routes = routes,
                sheets = sheets,
                components = componentNodes,
                nodeCount = nodeCount,
            )
            validateCrossReferences(doc)
            return if (errors.isEmpty()) UiParseResult.Success(doc, warnings) else UiParseResult.Failure(errors.take(50))
        }

        private fun flattenTokens(obj: JsonObject?, prefix: String): Map<String, String> {
            if (obj == null) return emptyMap()
            val out = linkedMapOf<String, String>()
            obj.forEach { (k, v) ->
                val key = if (prefix.isEmpty()) k else "$prefix.$k"
                when (v) {
                    is JsonObject -> out.putAll(flattenTokens(v, key))
                    is JsonPrimitive -> if (!v.isString || v.content.isNotBlank()) {
                        out[key] = if (v.isString) v.content else v.content.trim()
                    }
                    else -> Unit
                }
            }
            return out
        }

        private fun parseFonts(obj: JsonObject?): Map<String, UiFontSpec> {
            if (obj == null) return emptyMap()
            val result = linkedMapOf<String, UiFontSpec>()
            obj.forEach { (name, el) ->
                val path = "$.fonts.$name"
                val o = el as? JsonObject ?: run { error(path, "字体定义必须是对象"); return@forEach }
                val system = o.str("fallbackSystem") ?: "serif"
                val faces = mutableListOf<UiFontFaceSpec>()
                (o.arr("faces") ?: JsonArray(emptyList())).forEachIndexed { index, faceEl ->
                    val f = faceEl as? JsonObject ?: run { error("$path.faces[$index]", "字体项必须是对象"); return@forEachIndexed }
                    val weight = f.int("weight", 400).coerceIn(100, 900)
                    val italic = f.str("style") == "italic"
                    val asset = f.str("asset").orEmpty()
                    val variable = f.bool("variable", false)
                    if (!isSafeRelativePath(asset)) {
                        error("$path.faces[$index].asset", "字体 asset 路径不合法：$asset")
                    } else {
                        faces.add(UiFontFaceSpec(weight, italic, asset, variable))
                    }
                }
                val fallbackTokens = (o.arr("fallbackTokens") ?: JsonArray(emptyList())).mapNotNull { (it as? JsonPrimitive)?.content }
                result[name] = UiFontSpec(system, faces, fallbackTokens)
            }
            return result
        }

        private fun parseNode(el: JsonElement, path: String, depth: Int): UiNode {
            nodeCount++
            if (nodeCount > 5000) {
                error(path, "节点总数超过 5000 上限")
                return emptyNode("Text")
            }
            if (depth > 32) {
                error(path, "节点嵌套深度超过 32 上限")
                return emptyNode("Text")
            }
            val obj = el as? JsonObject ?: run {
                error(path, "节点必须是 JSON 对象")
                return emptyNode("Text")
            }
            val type = obj.str("type").orEmpty()
            if (type !in UiPluginProtocol.NODE_TYPES) {
                error("$path.type", "未知组件类型 '$type'")
                return emptyNode("Text")
            }
            val layout = parseBindingMap(obj.obj("layout"), allowedLayout, "$path.layout")
            val props = parseBindingMap(obj.obj("props"), allowedProps, "$path.props")
            val args = parseBindingMap(obj.obj("args"), null, "$path.args")
            val events = parseEvents(obj.obj("events"), "$path.events")
            val children = obj.arr("children")?.mapIndexed { i, child -> parseNode(child, "$path.children[$i]", depth + 1) }.orEmpty()
            val template = obj.obj("template")?.let { parseNode(it, "$path.template", depth + 1) }
            val condition = obj["condition"]?.let { parseBinding(it, "$path.condition") }
            val thenNode = obj.obj("then")?.let { parseNode(it, "$path.then", depth + 1) }
            val elseNode = obj.obj("else")?.let { parseNode(it, "$path.else", depth + 1) }
            val branches = obj.arr("branches")?.mapIndexedNotNull { i, b ->
                val bo = b as? JsonObject ?: return@mapIndexedNotNull null
                val cond = (bo["when"] ?: bo["condition"])?.let { parseBinding(it, "$path.branches[$i].when") }
                val nodeEl = bo.obj("node") ?: bo["child"]
                val bn = nodeEl?.let { parseNode(it, "$path.branches[$i].node", depth + 1) }
                if (bn != null) UiWhenBranch(cond, bn) else null
            }.orEmpty()

            if (type in setOf("LazyColumn", "LazyRow", "LazyVerticalGrid", "ForEach") && template == null && children.isEmpty()) {
                warnings.add(UiDiagnostic(path, "$type 未提供 template，将显示为空列表"))
            }
            return UiNode(
                type = type,
                id = obj.str("id"),
                key = obj["key"]?.let { parseBinding(it, "$path.key") },
                visible = obj["visible"]?.let { parseBinding(it, "$path.visible") },
                layout = layout,
                props = props,
                args = args,
                events = events,
                children = children,
                template = template,
                condition = condition,
                thenNode = thenNode,
                elseNode = elseNode,
                branches = branches,
            )
        }

        private fun emptyNode(type: String) = UiNode(type = type)

        private fun parseBindingMap(
            obj: JsonObject?,
            allowedKeys: Set<String>?,
            path: String,
        ): Map<String, UiBinding> {
            if (obj == null) return emptyMap()
            val out = linkedMapOf<String, UiBinding>()
            obj.forEach { (k, v) ->
                if (allowedKeys != null && k !in allowedKeys) {
                    error("$path.$k", "不支持的属性 '$k'")
                } else {
                    val binding = parseBinding(v, "$path.$k")
                    if (binding != null) out[k] = binding
                }
            }
            return out
        }

        private fun parseEvents(obj: JsonObject?, path: String): Map<String, List<UiActionSpec>> {
            if (obj == null) return emptyMap()
            val knownEvents = setOf(
                "onClick", "onLongClick", "onDoubleClick", "onSwipeLeft", "onSwipeRight", "onSwipeUp", "onSwipeDown",
                "onSeekFraction", "onChange", "onSubmit", "onEndReached", "onLineTap", "onRefresh",
            )
            val result = linkedMapOf<String, List<UiActionSpec>>()
            obj.forEach { (eventName, value) ->
                if (eventName !in knownEvents) {
                    error("$path.$eventName", "不支持的事件 '$eventName'")
                    return@forEach
                }
                val list = if (value is JsonArray) value else JsonArray(listOf(value))
                val specs = list.mapIndexedNotNull { i, item ->
                    val o = item as? JsonObject ?: run {
                        error("$path.$eventName[$i]", "动作必须是对象")
                        return@mapIndexedNotNull null
                    }
                    val action = o.str("action").orEmpty()
                    if (action !in UiPluginProtocol.ALL_ACTIONS) {
                        error("$path.$eventName[$i].action", "不允许的动作 '$action'")
                        return@mapIndexedNotNull null
                    }
                    val params = o.obj("params")?.let { parseBindingMap(it, null, "$path.$eventName[$i].params") }.orEmpty()
                    val condition = (o["when"] ?: o["condition"])?.let { parseBinding(it, "$path.$eventName[$i].when") }
                    UiActionSpec(action, params, condition)
                }
                result[eventName] = specs
            }
            return result
        }

        private fun parseBinding(element: JsonElement, path: String): UiBinding? {
            try {
                return when (element) {
                    JsonNull -> UiBinding.Const(null)
                    is JsonPrimitive -> if (element.isString) parseStringBinding(element.content, path) else {
                        val raw = element.content
                        val v: Any = raw.toLongOrNull() ?: raw.toDoubleOrNull() ?: raw.toBooleanStrict()
                        UiBinding.Const(v)
                    }
                    else -> UiBinding.Const(toPlainValue(element, path))
                }
            } catch (e: IllegalArgumentException) {
                error(path, e.message ?: "表达式非法")
                return UiBinding.Const(null)
            }
        }

        private fun parseStringBinding(text: String, path: String): UiBinding {
            if (text.startsWith("$$")) return UiBinding.Const(text.substring(1))
            if (text.startsWith("\$token:")) {
                val key = text.removePrefix("\$token:")
                val token = tokens[key] ?: throw IllegalArgumentException("引用了不存在的 token '$key'")
                return UiBinding.Const(token)
            }
            for (prefix in listOf("\$font:", "\$asset:", "\$icon:")) {
                if (text.startsWith(prefix)) return UiBinding.Const(text.removePrefix(prefix))
            }
            if (text.startsWith('$') && text.length > 1 && !text.startsWith("\${")) {
                val expr = compiler.compile(text.substring(1))
                checkScopes(expr, path)
                return UiBinding.Dynamic(UiCompiledTemplate(listOf(UiTemplatePart.Expression(expr)), exprScopes(expr)))
            }
            if (!text.contains("\${")) return UiBinding.Const(text)
            val parts = mutableListOf<UiTemplatePart>()
            val scopes = mutableSetOf<String>()
            var cursor = 0
            while (cursor < text.length) {
                val start = text.indexOf("\${", cursor)
                if (start < 0) {
                    parts.add(UiTemplatePart.Text(text.substring(cursor)))
                    break
                }
                if (start > cursor) parts.add(UiTemplatePart.Text(text.substring(cursor, start)))
                val end = findTemplateEnd(text, start + 2)
                    ?: throw IllegalArgumentException("模板 \${...} 未闭合")
                val expr = compiler.compile(text.substring(start + 2, end))
                checkScopes(expr, path)
                scopes.addAll(exprScopes(expr))
                parts.add(UiTemplatePart.Expression(expr))
                cursor = end + 1
            }
            return UiBinding.Dynamic(UiCompiledTemplate(parts, scopes))
        }

        private fun findTemplateEnd(text: String, from: Int): Int? {
            var quote: Char? = null
            var escaped = false
            var i = from
            while (i < text.length) {
                val c = text[i]
                when {
                    escaped -> escaped = false
                    c == '\\' && quote != null -> escaped = true
                    quote != null -> if (c == quote) quote = null
                    c == '\'' || c == '"' -> quote = c
                    c == '}' -> return i
                }
                i++
            }
            return null
        }

        private fun checkScopes(expr: UiExpr, path: String) {
            exprScopes(expr).forEach { scope ->
                if (scope !in UiPluginProtocol.SCOPES) error(path, "未知状态作用域 '$scope'")
            }
        }

        private fun exprScopes(expr: UiExpr): Set<String> = when (expr) {
            is UiExpr.Literal -> emptySet()
            is UiExpr.Path -> setOf(expr.segments.first())
            is UiExpr.Unary -> exprScopes(expr.operand)
            is UiExpr.Binary -> exprScopes(expr.left) + exprScopes(expr.right)
            is UiExpr.Conditional -> exprScopes(expr.cond) + exprScopes(expr.yes) + exprScopes(expr.no)
            is UiExpr.Call -> expr.args.flatMap(::exprScopes).toSet()
        }

        private fun toPlainValue(el: JsonElement, path: String): Any? = when (el) {
            JsonNull -> null
            is JsonPrimitive -> if (el.isString) {
                val s = el.content
                if (s.startsWith("\$token:")) tokens[s.removePrefix("\$token:")]
                    ?: throw IllegalArgumentException("引用了不存在的 token '$s'")
                else if (s.startsWith('$') && s.length > 1 && !s.startsWith("$$")) {
                    // 静态 map 内的单个绑定也保持可读字符串（运行期再由调用方或布局解析器处理数值字符串）
                    s
                } else s
            } else el.content.toLongOrNull() ?: el.content.toDoubleOrNull() ?: el.content.toBooleanStrict()
            is JsonArray -> el.map { toPlainValue(it, path) }
            is JsonObject -> el.mapValues { toPlainValue(it.value, path) }
        }

        private fun validateCrossReferences(doc: UiPluginDocument) {
            val componentGraph = mutableMapOf<String, MutableList<String>>()

            fun scanNode(node: UiNode, ownerComponent: String?, path: String) {
                if (node.type == "Component") {
                    val target = (node.prop("component") as? UiBinding.Const)?.value as? String
                    if (target == null) {
                        error("$path.props.component", "Component 节点的 component 必须是固定字符串")
                    } else {
                        if (target !in doc.components) error(path, "组件模板 '$target' 未定义")
                        else if (ownerComponent != null) componentGraph.getOrPut(ownerComponent) { mutableListOf() }.add(target)
                    }
                }
                node.events.values.flatten().forEach { action ->
                    if (action.name in setOf("nav.open", "nav.tab", "nav.replace")) {
                        val route = (action.params["route"] as? UiBinding.Const)?.value as? String
                        if (route != null && route !in doc.routes) error("$path.action.route", "引用了未定义路由 '$route'")
                    }
                    if (action.name == "nav.openSheet") {
                        val sheet = (action.params["sheet"] as? UiBinding.Const)?.value as? String
                        if (sheet != null && sheet !in doc.sheets) error("$path.action.sheet", "引用了未定义弹层 '$sheet'")
                    }
                }
                node.children.forEachIndexed { i, n -> scanNode(n, ownerComponent, "$path/$i") }
                node.template?.let { scanNode(it, ownerComponent, "$path/template") }
                node.thenNode?.let { scanNode(it, ownerComponent, "$path/then") }
                node.elseNode?.let { scanNode(it, ownerComponent, "$path/else") }
                node.branches.forEachIndexed { i, b -> scanNode(b.node, ownerComponent, "$path/branch$i") }
            }

            doc.routes.forEach { (name, node) -> scanNode(node, null, "routes.$name") }
            doc.sheets.forEach { (name, node) -> scanNode(node, null, "sheets.$name") }
            doc.shell?.let { scanNode(it, null, "shell") }
            doc.components.forEach { (name, node) -> scanNode(node, name, "components.$name") }

            val visited = mutableSetOf<String>()
            val stack = mutableSetOf<String>()
            fun dfs(c: String) {
                if (c in stack) {
                    error("components.$c", "组件模板存在循环引用（${stack.joinToString(" → ")} → $c）")
                    return
                }
                if (!visited.add(c)) return
                stack.add(c)
                componentGraph[c].orEmpty().distinct().forEach { next -> if (next in doc.components) dfs(next) }
                stack.remove(c)
            }
            doc.components.keys.forEach(::dfs)
            doc.fonts.keys.forEach { name -> checkFontCycle(name, name, doc.fonts, mutableSetOf()) }
        }

        private fun checkFontCycle(
            root: String,
            current: String,
            all: Map<String, UiFontSpec>,
            visited: MutableSet<String>,
        ) {
            if (!visited.add(current)) return
            val spec = all[current] ?: return
            spec.fallbackTokens.forEach { next ->
                if (next == root) error("fonts.$root", "字体回退链存在循环引用 '$root'")
                else if (next !in all) error("fonts.$current.fallbackTokens", "字体回退引用 '$next' 不存在")
                else checkFontCycle(root, next, all, visited)
            }
        }

        private fun error(path: String, message: String) {
            if (errors.size < 100) errors.add(UiDiagnostic(path, message))
        }
    }

    fun isSafeRelativePath(path: String): Boolean =
        path.isNotBlank() && path.length <= 240 && !path.startsWith('/') &&
            '\\' !in path && ':' !in path &&
            path.split('/').none { it.isBlank() || it == "." || it == ".." }

    private fun JsonObject.str(key: String): String? =
        (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.int(key: String, default: Int): Int =
        (get(key) as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull() ?: default

    private fun JsonObject.bool(key: String, default: Boolean): Boolean =
        (get(key) as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toBooleanStrictOrNull() ?: default

    private fun JsonObject.obj(key: String): JsonObject? = get(key) as? JsonObject
    private fun JsonObject.arr(key: String): JsonArray? = get(key) as? JsonArray

}
