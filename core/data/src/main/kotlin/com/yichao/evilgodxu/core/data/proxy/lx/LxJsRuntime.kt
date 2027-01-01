package com.yichao.evilgodxu.core.data.proxy.lx

import android.content.Context
import androidx.javascriptengine.IsolateStartupParameters
import androidx.javascriptengine.JavaScriptIsolate
import androidx.javascriptengine.JavaScriptSandbox
import com.yichao.evilgodxu.core.data.api.MusicHttpClient
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

// 洛雪源脚本声明的平台能力
data class LxSourceDecl(
    val name: String,
    val actions: List<String>,
    val qualities: List<String>,
)

sealed interface LxSourceInit {
    data class Ready(val sources: Map<String, LxSourceDecl>) : LxSourceInit
    data class Failed(val message: String) : LxSourceInit
}

// 洛雪音源运行时：Jetpack JavaScriptEngine 提供进程外 JS 沙箱
// lx.request 走挂起-回填协议，由宿主 OkHttp 执行后回填，脚本不直接触网
class LxJsRuntime private constructor(
    private val sandbox: JavaScriptSandbox,
    private val isolate: JavaScriptIsolate,
    // 共享沙箱由持有方关闭，单个脚本运行时只关自己的隔离环境
    private val ownsSandbox: Boolean,
) : AutoCloseable {

    suspend fun load(script: String): LxSourceInit = withContext(Dispatchers.IO) {
        val meta = parseLxScriptMeta(script)
        try {
            // 大脚本不重复塞进 currentScriptInfo，避免桥脚本超过 Binder 事务上限
            val rawScript = if (script.length <= RAW_SCRIPT_LIMIT_CHARS) script else ""
            evaluate(LxHostBootstrap.bootstrap(meta, rawScript), BOOTSTRAP_TIMEOUT_MS)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return@withContext LxSourceInit.Failed(e.message ?: "宿主桥初始化失败")
        }
        try {
            evaluate("__lxRunScript(${JSONObject.quote(script)})", SCRIPT_TIMEOUT_MS)
            val loadError = evaluate("__lxTakeLoadError()", BOOTSTRAP_TIMEOUT_MS)
            if (loadError.isNotBlank()) return@withContext LxSourceInit.Failed(loadError)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return@withContext LxSourceInit.Failed(e.message ?: "脚本执行失败")
        }
        try {
            val outcome = drive("__lxBegin()", INIT_TIMEOUT_MS, INIT_MAX_STEPS)
            if (outcome.optString("type") == "inited") {
                LxSourceInit.Ready(parseSources(outcome.optJSONObject("sources")))
            } else {
                LxSourceInit.Failed(outcome.optString("error").ifBlank { "脚本未发送 inited" })
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LxSourceInit.Failed(e.message ?: "脚本初始化失败")
        }
    }

    suspend fun resolve(source: String, quality: String, musicInfo: JSONObject): Result<String> =
        withContext(Dispatchers.IO) {
            try {
                val call = "__lxResolve(${JSONObject.quote(source)}, ${JSONObject.quote(quality)}, " +
                    "${JSONObject.quote(musicInfo.toString())})"
                val outcome = drive(call, RESOLVE_TIMEOUT_MS, RESOLVE_MAX_STEPS)
                if (outcome.optString("type") == "url") {
                    val url = outcome.optString("url")
                    if (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) {
                        Result.success(url)
                    } else {
                        Result.failure(IllegalStateException("音源返回无效播放地址"))
                    }
                } else {
                    Result.failure(IllegalStateException(outcome.optString("error").ifBlank { "取链失败" }))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    // 驱动一次完整阶段：处理请求回填与定时器等待，直到脚本给出终态结果
    private suspend fun drive(initialJs: String, timeoutMs: Long, maxSteps: Int): JSONObject {
        val deadline = System.currentTimeMillis() + timeoutMs
        var js = initialJs
        var steps = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            if (steps++ > maxSteps) throw IllegalStateException("脚本回调次数过多")
            val outcome = JSONObject(evaluate(js, STEP_TIMEOUT_MS))
            when (outcome.optString("type")) {
                "request" -> {
                    if (System.currentTimeMillis() > deadline) throw IllegalStateException("取链超时")
                    dispatch(outcome)
                    js = "__lxStep()"
                }
                "wait" -> {
                    val remaining = deadline - System.currentTimeMillis()
                    if (remaining <= 0) throw IllegalStateException("取链超时")
                    val waitMs = outcome.optLong("ms", 0L).coerceIn(0L, minOf(remaining, MAX_TIMER_SLEEP_MS))
                    if (waitMs > 0) delay(waitMs)
                    evaluate("__lxFireTimers()", STEP_TIMEOUT_MS)
                    js = "__lxStep()"
                }
                else -> return outcome
            }
        }
    }

    override fun close() {
        try {
            isolate.close()
        } catch (_: Exception) {
        }
        if (!ownsSandbox) return
        try {
            sandbox.close()
        } catch (_: Exception) {
        }
    }

    private fun evaluate(js: String, timeoutMs: Long): String =
        isolate.evaluateJavaScriptAsync(js).get(timeoutMs, TimeUnit.MILLISECONDS)

    // 执行脚本挂起的请求并回填结果，回填后由调用方再拉一次 __lxStep
    private suspend fun dispatch(outcome: JSONObject) {
        val id = outcome.getInt("id")
        var responseJson = ""
        var error: String? = null
        try {
            currentCoroutineContext().ensureActive()
            responseJson = executeHttp(outcome.getString("url"), outcome.optJSONObject("options") ?: JSONObject()).toString()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "网络请求失败"
        }
        val errorArg = if (error == null) "null" else JSONObject.quote(error)
        evaluate("__lxResume($id, $errorArg, ${JSONObject.quote(responseJson)})", REQUEST_TIMEOUT_MS)
    }

    private fun executeHttp(url: String, options: JSONObject): JSONObject {
        val method = options.optString("method", "GET").uppercase().ifBlank { "GET" }
        val headers = options.optJSONObject("headers")
        val payload = buildBody(options)
        val builder = Request.Builder().url(url)
        headers?.keys()?.forEach { key ->
            val value = headers.optString(key)
            if (value.isNotEmpty()) builder.header(key, value)
        }
        val request = when {
            method == "GET" || method == "HEAD" -> builder.method(method, null).build()
            payload != null -> builder.method(method, payload.first.toRequestBody(payload.second.toMediaType())).build()
            else -> builder.method(method, ByteArray(0).toRequestBody(null)).build()
        }
        MusicHttpClient.client.newCall(request).execute().use { resp ->
            val bytes = resp.body.bytes()
            val raw = bytes.toString(Charsets.UTF_8)
            val responseHeaders = JSONObject()
            resp.headers.forEach { (name, value) -> responseHeaders.put(name.lowercase(), value) }
            return JSONObject()
                .put("statusCode", resp.code)
                .put("statusMessage", resp.message)
                .put("headers", responseHeaders)
                .put("bytes", bytes.size)
                .put("raw", raw)
                .put("body", parseJsonLoose(raw))
        }
    }

    // 对齐洛雪宿主请求语义：object 请求体转 JSON，form 转 urlencoded，字符串原样发送
    private fun buildBody(options: JSONObject): Pair<String, String>? {
        if (options.has("body") && !options.isNull("body")) {
            val body: Any = options.opt("body") ?: return null
            val contentType = contentTypeOf(options) ?: when (body) {
                is JSONObject, is JSONArray -> "application/json; charset=utf-8"
                else -> "text/plain; charset=utf-8"
            }
            val text = body.toString()
            return text to contentType
        }
        val form = options.optJSONObject("form") ?: return null
        val text = form.keys().asSequence().joinToString("&") { key ->
            "${URLEncoder.encode(key, "UTF-8")}=${URLEncoder.encode(form.optString(key), "UTF-8")}"
        }
        return text to (contentTypeOf(options) ?: "application/x-www-form-urlencoded")
    }

    private fun contentTypeOf(options: JSONObject): String? {
        val headers = options.optJSONObject("headers") ?: return null
        val key = headers.keys().asSequence().firstOrNull { it.equals("content-type", ignoreCase = true) }
        return key?.let { headers.optString(it) }?.takeIf { it.isNotBlank() }
    }

    private fun parseJsonLoose(raw: String): Any? {
        val text = raw.trim()
        if (text.isEmpty()) return raw
        return try {
            when {
                text.startsWith("{") -> JSONObject(text)
                text.startsWith("[") -> JSONArray(text)
                else -> raw
            }
        } catch (e: Exception) {
            raw
        }
    }

    private fun parseSources(sources: JSONObject?): Map<String, LxSourceDecl> {
        if (sources == null) return emptyMap()
        val out = LinkedHashMap<String, LxSourceDecl>()
        sources.keys().forEach { key ->
            val item = sources.optJSONObject(key) ?: return@forEach
            out[key] = LxSourceDecl(
                name = item.optString("name"),
                actions = item.optJSONArray("actions").toStringList(),
                qualities = item.optJSONArray("qualitys").toStringList(),
            )
        }
        return out
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { index ->
            optString(index).takeIf { it.isNotBlank() }
        }
    }

    companion object {
        private const val BOOTSTRAP_TIMEOUT_MS = 10_000L
        private const val SCRIPT_TIMEOUT_MS = 20_000L
        private const val STEP_TIMEOUT_MS = 15_000L
        private const val REQUEST_TIMEOUT_MS = 15_000L
        // 部分源初始化时会逐个探测上游连通性，给足超时预算
        private const val INIT_TIMEOUT_MS = 25_000L
        private const val RESOLVE_TIMEOUT_MS = 30_000L
        private const val SANDBOX_TIMEOUT_MS = 10_000L
        private const val MAX_RETURN_BYTES = 1024 * 1024
        private const val RAW_SCRIPT_LIMIT_CHARS = 32 * 1024
        private const val MAX_TIMER_SLEEP_MS = 500L
        private const val INIT_MAX_STEPS = 120
        private const val RESOLVE_MAX_STEPS = 200

        // 依赖设备 WebView 提供的沙箱实现，不支持时由调用方降级
        fun isSupported(context: Context): Boolean =
            runCatching { JavaScriptSandbox.isSupported() }.getOrDefault(false)

        suspend fun create(context: Context): Result<LxJsRuntime> {
            if (!isSupported(context)) {
                return Result.failure(IllegalStateException("当前设备不支持 JavaScriptEngine 沙箱"))
            }
            var sandbox: JavaScriptSandbox? = null
            return try {
                val app = context.applicationContext
                val future = withContext(Dispatchers.Main.immediate) { JavaScriptSandbox.createConnectedInstanceAsync(app) }
                val connected = withContext(Dispatchers.IO) { future.get(SANDBOX_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
                sandbox = connected
                if (!connected.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_PROMISE_RETURN)) {
                    connected.close()
                    return Result.failure(IllegalStateException("JavaScriptEngine 不支持 Promise 返回"))
                }
                Result.success(newRuntime(connected, ownsSandbox = true))
            } catch (e: CancellationException) {
                try {
                    sandbox?.close()
                } catch (_: Exception) {
                }
                throw e
            } catch (e: Exception) {
                try {
                    sandbox?.close()
                } catch (_: Exception) {
                }
                Result.failure(e)
            }
        }

        // 共享沙箱上再开一个隔离环境承载另一个脚本；系统限制每个应用只能连一个沙箱实例
        suspend fun createIsolate(sandbox: JavaScriptSandbox): Result<LxJsRuntime> {
            if (!sandbox.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_PROMISE_RETURN)) {
                return Result.failure(IllegalStateException("JavaScriptEngine 不支持 Promise 返回"))
            }
            return try {
                Result.success(newRuntime(sandbox, ownsSandbox = false))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

        private suspend fun newRuntime(sandbox: JavaScriptSandbox, ownsSandbox: Boolean): LxJsRuntime {
            val params = IsolateStartupParameters()
            // 大返回值需要设备支持免 Binder 事务上限，否则沿用默认返回大小
            if (sandbox.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_EVALUATE_WITHOUT_TRANSACTION_LIMIT)) {
                params.setMaxEvaluationReturnSizeBytes(MAX_RETURN_BYTES)
            }
            val isolate = withContext(Dispatchers.Main.immediate) { sandbox.createIsolate(params) }
            return LxJsRuntime(sandbox, isolate, ownsSandbox)
        }
    }
}
