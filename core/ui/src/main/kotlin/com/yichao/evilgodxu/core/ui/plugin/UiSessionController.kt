package com.yichao.evilgodxu.core.ui.plugin

import com.yichao.evilgodxu.core.model.uiplugin.UiActionSpec
import com.yichao.evilgodxu.core.model.uiplugin.UiPluginDocument
import com.yichao.evilgodxu.core.model.uiplugin.UiPluginProtocol
import com.yichao.evilgodxu.core.model.uiplugin.resolvePathValue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

data class UiRouteEntry(
    val route: String,
    val params: Map<String, Any?> = emptyMap(),
)

data class UiSessionState(
    val stack: List<UiRouteEntry>,
    val activeSheet: String? = null,
    val sheetParams: Map<String, Any?> = emptyMap(),
    val local: Map<String, Any?> = emptyMap(),
)

/**
 * 插件私有 UI 状态机：管理内部路由栈、弹层和 local 标量状态。
 * 不持有 Android Context，所有业务修改均委托给 UiHostBridge。
 */
class UiSessionController(
    val document: UiPluginDocument,
    private val bridge: UiHostBridge,
    private val onHostUiAction: (String, Map<String, Any?>) -> Unit = { _, _ -> },
    private val onMessage: (String) -> Unit = {},
    private val backInterceptor: (String) -> Boolean = { false },
) {
    private val mutableState = MutableStateFlow(UiSessionState(listOf(UiRouteEntry(document.startRoute))))

    val state: StateFlow<UiSessionState> = mutableState.asStateFlow()

    /** 由界面层注入同步读取最新宿主作用域快照的能力（仅用于点击时解析参数） */
    var scopeValuesProvider: (String) -> Map<String, Any?> = { emptyMap() }

    val scopeFlows: Map<String, Flow<Map<String, Any?>>> by lazy {
        mapOf(
            "route" to state.map { s ->
                val top = s.stack.last()
                mapOf<String, Any?>(
                    "name" to top.route,
                    "params" to top.params,
                    "canBack" to (s.stack.size > 1),
                    "stackDepth" to s.stack.size,
                    "isRoot" to (s.stack.size == 1),
                ).let { base ->
                    val merged = HashMap(base)
                    top.params.forEach { (k, v) -> if (k !in merged) merged[k] = v }
                    merged
                }
            }.distinctUntilChanged(),
            "sheet" to state.map { s ->
                val base = hashMapOf<String, Any?>(
                    "name" to s.activeSheet.orEmpty(),
                    "open" to (s.activeSheet != null),
                    "params" to s.sheetParams,
                )
                s.sheetParams.forEach { (k, v) -> if (k !in base) base[k] = v }
                base as Map<String, Any?>
            }.distinctUntilChanged(),
            "local" to state.map { it.local }.distinctUntilChanged(),
        )
    }

    val canHandleBack: Boolean
        get() = canHandleBackFor(mutableState.value)

    /** 根据已收集的 Compose 快照状态计算能否消费返回，保证 BackHandler 随状态变化重组。 */
    fun canHandleBackFor(s: UiSessionState): Boolean {
        val top = s.stack.last().route
        val override = document.backTargetRoutes[top]
        val isTargetRoot = top in document.backTargetRoutes.values
        return s.activeSheet != null || s.stack.size > 1 || override != null ||
            (document.backToStartRoute && top != document.startRoute && !isTargetRoot)
    }

    fun handleBack(): Boolean {
        val s = mutableState.value
        val top = s.stack.last().route
        val override = document.backTargetRoutes[top]
        if (s.activeSheet == null && backInterceptor(top)) return true
        when {
            s.activeSheet != null -> mutableState.update { it.copy(activeSheet = null, sheetParams = emptyMap()) }
            override != null && s.stack.size >= 2 && s.stack[s.stack.lastIndex - 1].route == override ->
                mutableState.update { it.copy(stack = it.stack.dropLast(1), activeSheet = null, sheetParams = emptyMap()) }
            override != null ->
                mutableState.update { it.copy(stack = listOf(UiRouteEntry(override)), activeSheet = null, sheetParams = emptyMap()) }
            s.stack.size > 1 -> mutableState.update { it.copy(stack = it.stack.dropLast(1)) }
            document.backToStartRoute && top != document.startRoute && top !in document.backTargetRoutes.values ->
                mutableState.update { it.copy(stack = listOf(UiRouteEntry(document.startRoute))) }
            else -> return false
        }
        return true
    }

    suspend fun dispatchAll(
        actions: List<UiActionSpec>,
        extras: Map<String, Any?>,
    ) {
        for (action in actions.take(8)) dispatch(action, extras)
    }

    suspend fun dispatch(action: UiActionSpec, extras: Map<String, Any?>) {
        val resolve: (List<String>) -> Any? = { segments -> resolveScopeValue(segments, extras) }
        val condition = action.condition
        if (condition != null) {
            val cond = condition.evaluate(resolve)
            if (cond != true) return
        }
        val params = action.params.mapValues { it.value.evaluate(resolve) }
        when (action.name) {
            "nav.tab" -> openRootRoute(params)
            "nav.open" -> pushRoute(params)
            "nav.replace" -> replaceRoute(params)
            "nav.back" -> handleBack()
            "nav.openSheet" -> {
                val sheet = params["sheet"] as? String
                if (sheet != null && document.sheets.containsKey(sheet)) {
                    mutableState.update { it.copy(activeSheet = sheet, sheetParams = params - "sheet") }
                }
            }
            "nav.closeSheet" -> mutableState.update { it.copy(activeSheet = null, sheetParams = emptyMap()) }
            "local.set" -> {
                val rawKey = params["key"] as? String
                if (rawKey != null) {
                    val key = rawKey.removePrefix("local.")
                    if (key.isNotBlank()) {
                        val value = params["value"]
                        if (value == null || value is String || value is Number || value is Boolean) {
                            mutableState.update { s -> s.copy(local = s.local + (key to value)) }
                        }
                    }
                }
            }
            "local.toggle" -> {
                val rawKey = params["key"] as? String
                if (rawKey != null) {
                    val key = rawKey.removePrefix("local.")
                    mutableState.update { s -> s.copy(local = s.local + (key to !(s.local[key] == true))) }
                }
            }
            in UiPluginProtocol.NAVIGATION_ACTIONS -> onHostUiAction(action.name, params)
            in UiPluginProtocol.HOST_ACTIONS -> {
                val message = bridge.execute(action.name, params)
                if (!message.isNullOrBlank()) onMessage(message)
            }
            else -> Unit
        }
    }

    private fun openRootRoute(params: Map<String, Any?>) {
        val route = params["route"] as? String ?: return
        if (route !in document.routes) return
        mutableState.update { it.copy(stack = listOf(UiRouteEntry(route, params - "route")), activeSheet = null, sheetParams = emptyMap()) }
    }

    private fun pushRoute(params: Map<String, Any?>) {
        val route = params["route"] as? String ?: return
        if (route !in document.routes) return
        val entry = UiRouteEntry(route, params - "route")
        mutableState.update { s ->
            val filtered = s.stack.filterNot { it == entry }
            val next = (filtered + entry).let { list -> if (list.size > MAX_ROUTE_DEPTH) list.takeLast(MAX_ROUTE_DEPTH) else list }
            s.copy(stack = next)
        }
    }

    private fun replaceRoute(params: Map<String, Any?>) {
        val route = params["route"] as? String ?: return
        if (route !in document.routes) return
        mutableState.update { s -> s.copy(stack = s.stack.dropLast(1) + UiRouteEntry(route, params - "route")) }
    }

    private fun resolveScopeValue(segments: List<String>, extras: Map<String, Any?>): Any? {
        if (segments.isEmpty()) return null
        val first = segments.first()
        val rest = segments.drop(1)
        if (first in extras) {
            val value = extras[first]
            return if (rest.isEmpty()) value else resolvePathValue(value, rest)
        }
        val root = scopeValuesProvider(first)
        return if (rest.isEmpty()) root else resolvePathValue(root, rest)
    }

    companion object {
        private const val MAX_ROUTE_DEPTH = 32
    }
}
