package com.yichao.evilgodxu.data.music.proxy

import com.yichao.evilgodxu.data.music.api.MusicQuality
import com.yichao.evilgodxu.data.music.api.builtInSourceOf
import com.yichao.evilgodxu.data.music.api.mergeTranslations
import com.yichao.evilgodxu.data.music.api.MusicHttpClient
import com.yichao.evilgodxu.data.music.api.parseWordTimedLrcText
import com.yichao.evilgodxu.data.music.api.stableIdFromString
import com.yichao.evilgodxu.data.music.model.LyricLine
import com.yichao.evilgodxu.data.music.model.MusicSearchSource
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.log.CrashLogManager
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

// 代理音源执行引擎：构建请求、解析响应并映射统一模型
// 未配置或失败时返回 null，由调用方回退内置音源
internal object ProxySourceEngine {

    private const val SEARCH_COUNT = 20
    // 同一请求短时复用：同一曲目的直链/歌词/封面常打同一个详情接口
    private const val RESPONSE_CACHE_TTL_MS = 2 * 60 * 1000L
    private const val RESPONSE_CACHE_MAX_ENTRIES = 64
    private val ARTIST_NAME_KEYS = listOf("name", "artistName", "artist_name", "singer", "artist")

    private data class CachedResponse(val body: Any, val expiresAt: Long)

    private val responseCache = LinkedHashMap<String, CachedResponse>(16, 0.75f, true)
    private val responseCacheLock = Any()

    suspend fun search(
        sourceStore: ProxySourceStore,
        source: MusicSearchSource,
        keyword: String,
        page: Int = 1,
        pageSize: Int = SEARCH_COUNT,
    ): List<NeteaseSongSearchResult>? = withContext(Dispatchers.IO) {
        val action = sourceStore.platformSpec(source.key)?.search
            ?: return@withContext null
        val body = executeAction(
            action,
            mapOf("keyword" to keyword, "page" to page.toString(), "count" to pageSize.toString()),
        ) ?: return@withContext null
        val array = resolveArray(body, action.result.list) ?: return@withContext null
        List(array.length()) { index -> mapSearchResult(array.opt(index), action, source) }
            .filterNotNull()
            .distinctBy { it.id }
            .also { if (it.isEmpty()) return@withContext null }
    }

    // 按平台搜索：代理优先，失败回退内置
    // 自定义平台无内置实现，代理不可用返回空
    suspend fun searchPlatform(
        sourceStore: ProxySourceStore,
        source: MusicSearchSource,
        keyword: String,
        page: Int = 1,
        pageSize: Int = SEARCH_COUNT,
    ): List<NeteaseSongSearchResult> {
        search(sourceStore, source, keyword, page, pageSize)?.let { return it }
        return builtInSourceOf(source)?.let { builtIn ->
            runCatching { builtIn.search(keyword, page, pageSize) }.getOrDefault(emptyList())
        }.orEmpty()
    }

    // 解析播放直链，同时用于播放与缓存下载
    suspend fun resolveUrl(
        sourceStore: ProxySourceStore,
        target: NeteaseSongSearchResult,
        quality: MusicQuality,
    ): String? = withContext(Dispatchers.IO) {
        val action = sourceStore.platformSpec(target.source.key)?.url
            ?: return@withContext null
        val qualityValue = action.qualities[quality]
        // qualities 未声明时任意音质都执行，适配固定直链
        if (qualityValue == null && action.qualities.isNotEmpty()) return@withContext null
        val paths = resolveUrlPaths(action.result, quality) ?: return@withContext null
        val body = executeAction(
            action,
            placeholders(target) + ("quality" to (qualityValue ?: "")),
        ) ?: return@withContext null
        resolveUrlOutput(body, paths) ?: return@withContext null
    }

    suspend fun lyricLines(
        sourceStore: ProxySourceStore,
        target: NeteaseSongSearchResult,
    ): List<LyricLine>? = withContext(Dispatchers.IO) {
        val action = sourceStore.platformSpec(target.source.key)?.lyric
            ?: return@withContext null
        val body = executeAction(action, placeholders(target)) ?: return@withContext null
        val lrc = resolveString(body, action.result.lyric) ?: return@withContext null
        val tlyric = resolveString(body, action.result.tlyric).orEmpty()
        // 音源可返回 LRC 或增强 LRC，后者直接给出逐字
        mergeTranslations(parseWordTimedLrcText(lrc), parseWordTimedLrcText(tlyric))
    }

    // 取封面：优先 coverUrl，缺则走 pic
    suspend fun coverUrl(sourceStore: ProxySourceStore, target: NeteaseSongSearchResult): String? =
        withContext(Dispatchers.IO) {
            target.coverUrl?.takeIf { it.isNotBlank() }?.let { return@withContext it }
            val coverId = target.coverId?.takeIf { it.isNotBlank() } ?: return@withContext null
            val action = sourceStore.platformSpec(target.source.key)?.pic
                ?: return@withContext null
            val body = executeAction(action, placeholders(target)) ?: return@withContext null
            // 响应体即图片直链时 result.url 可省略
            val paths = action.result.url.ifEmpty { listOf("$") }
            resolveUrlOutput(body, paths) ?: return@withContext null
        }

    // 下载封面字节：供在线播放时落盘缓存封面
    suspend fun coverBytes(sourceStore: ProxySourceStore, target: NeteaseSongSearchResult): ByteArray? =
        withContext(Dispatchers.IO) {
            val url = coverUrl(sourceStore, target) ?: return@withContext null
            try {
                MusicHttpClient.client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    if (resp.isSuccessful) resp.body.bytes() else null
                }
            } catch (e: Exception) {
                CrashLogManager.logException("ProxySource", "下载代理封面失败", e)
                null
            }
        }

    // 列表路径缺省时响应体本身为数组；多条候选路径取首个非空数组
    internal fun resolveArray(body: Any, paths: List<String>): JSONArray? {
        if (paths.isEmpty()) return (body as? JSONArray)?.takeIf { it.length() > 0 }
        for (path in paths) {
            val array = ProxyJsonPath.resolve(body, path) as? JSONArray ?: continue
            if (array.length() > 0) return array
        }
        return null
    }

    // 按音质取结果路径：音质映射优先，其次通用 url 候选，都未配置时响应体即直链
    internal fun resolveUrlPaths(result: ProxyResultSpec, quality: MusicQuality): List<String>? {
        result.urlByQuality[quality]?.takeIf { it.isNotEmpty() }?.let { return it }
        if (result.url.isNotEmpty()) return result.url
        return if (result.urlByQuality.isNotEmpty()) null else listOf("$")
    }

    // 直链路径按候选顺序取首个非空；路径 "$" 兼容响应体为纯文本直链
    internal fun resolveUrlOutput(body: Any, paths: List<String>): String? = resolveString(body, paths)

    internal fun mapSearchResult(
        item: Any?,
        action: ProxyActionSpec,
        source: MusicSearchSource,
    ): NeteaseSongSearchResult? {
        if (item !is JSONObject) return null
        val result = action.result
        val title = resolveString(item, result.title) ?: return null
        val idLong = resolveLong(item, result.id)
        val sourceId = resolveString(item, result.sourceId) ?: idLong?.toString()
        val id = idLong ?: sourceId?.let { stableIdFromString(it) } ?: return null
        return NeteaseSongSearchResult(
            id = id,
            title = title,
            artist = resolveJoinString(item, result.artist).orEmpty(),
            coverUrl = resolveString(item, result.coverUrl),
            duration = resolveDurationMs(item, result.duration) ?: 0L,
            source = source,
            sourceId = sourceId,
            coverId = resolveString(item, result.coverId),
            album = resolveString(item, result.album),
            releaseDate = resolveString(item, result.date),
            trackNumber = resolveLong(item, result.trackNo)?.toInt(),
            discNumber = resolveLong(item, result.discNo)?.toInt(),
            replayGainTrackGainDb = resolveDouble(item, result.rgTrackGain),
            replayGainTrackPeak = resolveDouble(item, result.rgTrackPeak),
            proxyExtras = result.extras.mapNotNull { (key, paths) ->
                resolveString(item, paths)?.let { key to it }
            }.toMap(),
        )
    }

    internal fun placeholders(target: NeteaseSongSearchResult): Map<String, String> {
        val id = target.id.toString()
        val base = mapOf(
            "id" to id,
            "sourceId" to (target.sourceId ?: id),
            "coverId" to target.coverId.orEmpty(),
            "title" to target.title,
            "artist" to target.artist,
            "album" to target.album.orEmpty(),
            "duration" to target.duration.toString(),
        )
        // 附加字段不得覆盖内置占位符
        return base + target.proxyExtras.filterKeys { it.isNotBlank() && it !in base }
    }

    internal fun responseCacheGet(key: String, now: Long = System.currentTimeMillis()): Any? {
        synchronized(responseCacheLock) {
            val entry = responseCache[key] ?: return null
            if (entry.expiresAt <= now) {
                responseCache.remove(key)
                return null
            }
            return entry.body
        }
    }

    internal fun responseCachePut(key: String, body: Any, now: Long = System.currentTimeMillis()) {
        synchronized(responseCacheLock) {
            responseCache[key] = CachedResponse(body, now + RESPONSE_CACHE_TTL_MS)
            while (responseCache.size > RESPONSE_CACHE_MAX_ENTRIES) {
                val eldestKey = responseCache.keys.firstOrNull() ?: break
                responseCache.remove(eldestKey)
            }
        }
    }

    internal fun clearResponseCache() {
        synchronized(responseCacheLock) { responseCache.clear() }
    }

    private suspend fun executeAction(
        action: ProxyActionSpec,
        values: Map<String, String>,
    ): Any? = withContext(Dispatchers.IO) {
        try {
            val url = buildUrl(action, values)
            val renderedHeaders = action.headers.mapValues { (_, value) -> render(value, values) }
                .filterValues { it.isNotEmpty() }
            val bodyText = when {
                !action.isPost -> null
                action.jsonBody != null -> renderJsonTemplate(action.jsonBody, values)
                else -> action.params.entries.joinToString("&") { (key, value) ->
                    "${encode(key)}=${encode(render(value, values))}"
                }
            }
            val cacheKey = buildCacheKey(action.method, url, renderedHeaders, bodyText)
            responseCacheGet(cacheKey)?.let { return@withContext it }
            val builder = Request.Builder().url(url)
            renderedHeaders.forEach { (key, value) -> builder.header(key, value) }
            val request = when {
                !action.isPost -> builder.get().build()
                action.jsonBody != null -> builder
                    .post(bodyText.orEmpty().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                else -> builder
                    .post(bodyText.orEmpty().toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                    .build()
            }
            MusicHttpClient.client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    null
                } else {
                    val raw = resp.body.string()
                    val parsed = when {
                        raw.isBlank() -> null
                        // 响应体即纯文本直链，原样返回避免截断查询参数
                        raw.trimStart().startsWith("http://", ignoreCase = true) ||
                            raw.trimStart().startsWith("https://", ignoreCase = true) -> raw.trim()
                        else -> JSONTokener(raw).nextValue()
                    }
                    if (parsed != null) responseCachePut(cacheKey, parsed)
                    parsed
                }
            }
        } catch (e: Exception) {
            CrashLogManager.logException("ProxySource", "代理音源请求失败: ${action.url}", e)
            null
        }
    }

    private fun buildCacheKey(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String?,
    ): String = buildString {
        append(method.uppercase()).append('|').append(url).append('|')
        headers.toSortedMap().forEach { (key, value) -> append(key).append('=').append(value).append(';') }
        append('|').append(body.orEmpty())
    }

    // JSON 请求体递归渲染字符串占位符，其余类型原样保留
    internal fun renderJsonTemplate(template: String, values: Map<String, String>): String {
        val root = JSONObject(template)
        return renderJsonValue(root, values).toString()
    }

    private fun renderJsonValue(value: Any?, values: Map<String, String>): Any? = when (value) {
        is JSONObject -> JSONObject().also { out ->
            value.keys().forEach { key -> out.put(key, renderJsonValue(value.opt(key), values)) }
        }
        is JSONArray -> JSONArray().also { out ->
            for (index in 0 until value.length()) out.put(renderJsonValue(value.opt(index), values))
        }
        is String -> render(value, values)
        else -> value
    }

    internal fun buildUrl(action: ProxyActionSpec, values: Map<String, String>): String {
        // 动态值按 URL 组件编码，&/# 不得改变请求结构
        val base = renderUrlTemplate(action.url, values)
        val queryValues = if (action.isPost) action.query else action.params
        if (queryValues.isEmpty()) return base
        val query = queryValues.entries.joinToString("&") { (key, value) ->
            "${encode(key)}=${encode(render(value, values))}"
        }
        val separator = when {
            base.endsWith("?") || base.endsWith("&") -> ""
            base.contains("?") -> "&"
            else -> "?"
        }
        return base + separator + query
    }

    // 占位符按 URI 组件编码，避免拆成额外参数/片段
    private fun renderUrlTemplate(template: String, values: Map<String, String>): String {
        var result = template
        values.forEach { (key, value) ->
            // 空格编码的 + 在 URL 中换回 %20
            result = result.replace("{$key}", URLEncoder.encode(value, "UTF-8").replace("+", "%20"))
        }
        return result
    }

    private fun render(template: String, values: Map<String, String>): String {
        var result = template
        values.forEach { (key, value) -> result = result.replace("{$key}", value) }
        return result
    }

    // 每条路径独立校验，空值继续尝试下一候选
    private fun resolveString(root: Any, paths: List<String>): String? {
        for (path in paths) {
            val text = resolveStringAt(root, path) ?: continue
            if (text.isNotBlank()) return text
        }
        return null
    }

    private fun resolveStringAt(root: Any, path: String): String? {
        val value = ProxyJsonPath.resolve(root, path) ?: return null
        return when (value) {
            is String -> value
            is JSONObject, is JSONArray -> null
            else -> value.toString()
        }
    }

    // 歌手数组按 " / " 拼接，单字符串原样返回；对象数组取常见名称字段
    private fun resolveJoinString(root: Any, paths: List<String>): String? {
        for (path in paths) {
            val value = ProxyJsonPath.resolve(root, path) ?: continue
            val joined = when (value) {
                is JSONArray -> (0 until value.length()).mapNotNull { index ->
                    when (val item = value.opt(index)) {
                        is String -> item.takeIf { it.isNotBlank() }
                        is JSONObject -> artistNameFromObject(item)
                        else -> null
                    }
                }.joinToString(" / ")
                is String -> value
                else -> null
            }?.takeIf { it.isNotBlank() }
            if (joined != null) return joined
        }
        return null
    }

    private fun artistNameFromObject(obj: JSONObject): String? {
        for (key in ARTIST_NAME_KEYS) {
            val value = obj.opt(key)
            if (value is String && value.isNotBlank()) return value
        }
        return null
    }

    private fun resolveLong(root: Any, paths: List<String>): Long? {
        for (path in paths) {
            val value = ProxyJsonPath.resolve(root, path) ?: continue
            val parsed = when (value) {
                is Long -> value
                is Int -> value.toLong()
                is Double -> value.toLong()
                is String -> value.toLongOrNull()
                else -> null
            }
            if (parsed != null) return parsed
        }
        return null
    }

    // 响度按浮点取，避免 -7.6 被读成 -7
    private fun resolveDouble(root: Any, paths: List<String>): Double? {
        for (path in paths) {
            val value = ProxyJsonPath.resolve(root, path) ?: continue
            val parsed = when (value) {
                is Number -> value.toDouble()
                is String -> value.trim().removeSuffix("dB").trim().toDoubleOrNull()
                else -> null
            }?.takeIf { it.isFinite() }
            if (parsed != null) return parsed
        }
        return null
    }

    private fun resolveDurationMs(root: Any, paths: List<String>): Long? {
        for (path in paths) {
            val value = ProxyJsonPath.resolve(root, path) ?: continue
            parseDurationValue(value)?.let { return it }
        }
        return null
    }

    // 纯数字小于 10000 按秒（秒级返回值），否则按毫秒；带冒号按分秒解析
    private fun parseDurationValue(value: Any?): Long? {
        val numeric = when (value) {
            is Number -> value.toDouble()
            is String -> value.trim().toDoubleOrNull()
            else -> null
        }
        if (numeric != null) {
            if (!numeric.isFinite() || numeric <= 0) return null
            val ms = if (numeric < 10_000) numeric * 1000 else numeric
            return ms.toLong().takeIf { it > 0 }
        }
        return parseProxyDurationMs(value)
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")
}