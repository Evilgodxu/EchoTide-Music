package com.yichao.evilgodxu.core.data.proxy

import com.yichao.evilgodxu.core.data.api.MusicQuality
import com.yichao.evilgodxu.core.data.proxy.lx.parseLxScriptMeta
import com.yichao.evilgodxu.core.model.MusicSearchSource
import org.json.JSONArray
import org.json.JSONObject

// Failure.reason 直接面向用户展示
sealed interface ProxyParseResult {
    data class Success(val spec: ProxySourceSpec) : ProxyParseResult
    data class Failure(val reason: String) : ProxyParseResult
}

// 解析校验音源：严格校验必填，宽松处理可选动作
object ProxySourceParser {

    // 缺省为 GET：参数拼查询串，兼容只读查询参数的接口
    private const val DEFAULT_METHOD = "GET"

    private val QUALITY_KEYS = mapOf(
        "standard" to MusicQuality.STANDARD,
        "high" to MusicQuality.HIGH,
        "lossless" to MusicQuality.LOSSLESS,
        "hires" to MusicQuality.HI_RES,
    )

    fun parse(raw: String): ProxyParseResult {
        val trimmed = raw.trim()
        // 洛雪自定义源是 JS 脚本，按脚本头与 lx 宿主引用识别
        if (!trimmed.startsWith("{") && looksLikeLxScript(trimmed)) {
            return ProxyParseResult.Success(parseLxScript(trimmed))
        }
        val root = try {
            JSONObject(raw)
        } catch (e: Exception) {
            return ProxyParseResult.Failure("JSON 解析失败")
        }
        val name = root.optString("name").trim()
        if (name.isEmpty()) return ProxyParseResult.Failure("缺少必填字段 name")

        val platformsObj = root.optJSONObject("platforms")
            ?: return ProxyParseResult.Failure("缺少必填字段 platforms")
        val platforms = mutableMapOf<String, ProxyPlatformSpec>()
        val keys = platformsObj.keys()
        while (keys.hasNext()) {
            val rawKey = keys.next()
            val key = rawKey.trim()
            if (key.isEmpty() || platforms.containsKey(key)) continue
            val platformObj = platformsObj.optJSONObject(rawKey) ?: continue
            val builtIn = key in MusicSearchSource.builtInKeys
            val name = platformObj.optString("name").trim()
            if (!builtIn) {
                // 自定义平台无内置搜索与名称，缺任一项不可用
                if (name.isEmpty()) return ProxyParseResult.Failure("自定义平台 $key 缺少必填字段 name")
                if (!platformObj.has("search")) return ProxyParseResult.Failure("自定义平台 $key 缺少必填动作 search")
            }
            val spec = parsePlatform(platformObj, name.takeIf { !builtIn && name.isNotEmpty() })
            if (!builtIn && spec?.search == null) {
                return ProxyParseResult.Failure("自定义平台 $key 的 search 动作缺少必填字段 url")
            }
            if (spec != null) platforms[key] = spec
        }
        if (platforms.isEmpty()) {
            val builtIn = MusicSearchSource.BUILT_IN.joinToString("/") { it.key }
            return ProxyParseResult.Failure("未定义可用平台（内置平台 $builtIn，自定义平台需声明 name 与 search）")
        }

        return ProxyParseResult.Success(
            ProxySourceSpec(
                name = name,
                version = root.optString("version", "").trim(),
                author = root.optString("author", "").trim(),
                homepage = root.optString("homepage", "").trim(),
                description = root.optString("description", "").trim(),
                platforms = platforms,
                rawJson = raw,
            )
        )
    }

    // 洛雪源在运行前不声明具体平台，导入阶段统一登记内置平台，取链时以脚本 inited 声明为准
    private fun parseLxScript(script: String): ProxySourceSpec {
        val meta = parseLxScriptMeta(script)
        val platforms = MusicSearchSource.BUILT_IN.associate { source ->
            source.key to ProxyPlatformSpec()
        }
        return ProxySourceSpec(
            name = meta.name.ifBlank { "洛雪音源" },
            version = meta.version,
            author = meta.author,
            homepage = meta.homepage,
            description = meta.description,
            platforms = platforms,
            rawJson = script,
            lxScript = true,
        )
    }

    // 混淆脚本不会以明文出现 lx 标识，头部 @name 注释是最稳的识别特征
    private fun looksLikeLxScript(text: String): Boolean {
        if (LX_MARKERS.any { text.contains(it) }) return true
        val header = text.take(LX_HEADER_PROBE_CHARS)
        return header.contains("@name") && LX_HEADER_KEYS.any { header.contains(it) }
    }

    private val LX_MARKERS = listOf("globalThis.lx", "lx.request", "lx.send(", "lx.on(", "EVENT_NAMES", "lx-music/")
    private val LX_HEADER_KEYS = listOf("@version", "@description", "@author")
    private const val LX_HEADER_PROBE_CHARS = 1024

    private fun parsePlatform(platform: JSONObject, name: String?): ProxyPlatformSpec? {
        return ProxyPlatformSpec(
            name = name?.takeIf { it.isNotBlank() },
            search = if (platform.has("search")) parseAction(platform.optJSONObject("search")) else null,
            url = if (platform.has("url")) parseAction(platform.optJSONObject("url")) else null,
            lyric = if (platform.has("lyric")) parseAction(platform.optJSONObject("lyric")) else null,
            pic = if (platform.has("pic")) parseAction(platform.optJSONObject("pic")) else null,
        ).takeIf { it.hasAnyAction }
    }

    private fun parseAction(actionObj: JSONObject?): ProxyActionSpec? {
        if (actionObj == null) return null
        val url = actionObj.optString("url").trim()
        if (url.isEmpty()) return null
        val jsonBody = actionObj.optJSONObject("json")?.toString()
        // 提供 json 请求体且省略 method 时按 POST 处理
        val defaultMethod = if (jsonBody != null) "POST" else DEFAULT_METHOD
        return ProxyActionSpec(
            method = actionObj.optString("method", defaultMethod).trim().ifEmpty { defaultMethod },
            url = url,
            params = parseStringMap(actionObj.optJSONObject("params")),
            query = parseStringMap(actionObj.optJSONObject("query")),
            headers = parseStringMap(actionObj.optJSONObject("headers")),
            qualities = parseQualities(actionObj.optJSONObject("qualities")),
            result = parseResult(actionObj.optJSONObject("result")),
            jsonBody = jsonBody,
        )
    }

    private fun parseStringMap(obj: JSONObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        val map = mutableMapOf<String, String>()
        obj.keys().forEach { key ->
            val value = obj.opt(key)
            if (value != null && value != JSONObject.NULL) {
                map[key] = value.toString()
            }
        }
        return map
    }

    private fun parseQualities(obj: JSONObject?): Map<MusicQuality, String> {
        if (obj == null) return emptyMap()
        val map = mutableMapOf<MusicQuality, String>()
        QUALITY_KEYS.forEach { (key, quality) ->
            if (obj.has(key)) {
                val value = obj.opt(key)
                if (value != null && value != JSONObject.NULL) {
                    map[quality] = value.toString()
                }
            }
        }
        return map
    }

    private fun parseResult(obj: JSONObject?): ProxyResultSpec {
        if (obj == null) return ProxyResultSpec()
        val (urlPaths, urlByQuality) = parseUrlResult(obj.opt("url"))
        return ProxyResultSpec(
            list = parsePaths(obj.opt("list")),
            id = parsePaths(obj.opt("id")),
            title = parsePaths(obj.opt("title")),
            artist = parsePaths(obj.opt("artist")),
            coverUrl = parsePaths(obj.opt("coverUrl")),
            coverId = parsePaths(obj.opt("coverId")),
            sourceId = parsePaths(obj.opt("sourceId")),
            duration = parsePaths(obj.opt("duration")),
            url = urlPaths,
            urlByQuality = urlByQuality,
            lyric = parsePaths(obj.opt("lyric")),
            tlyric = parsePaths(obj.opt("tlyric")),
            album = parsePaths(obj.opt("album")),
            date = parsePaths(obj.opt("date")),
            trackNo = parsePaths(obj.opt("trackNo")),
            discNo = parsePaths(obj.opt("discNo")),
            rgTrackGain = parsePaths(obj.opt("rgTrackGain")),
            rgTrackPeak = parsePaths(obj.opt("rgTrackPeak")),
            extras = parseExtras(obj.optJSONObject("extras")),
        )
    }

    // 路径值支持单个字符串或多条候选路径数组
    private fun parsePaths(value: Any?): List<String> = when (value) {
        is String -> listOf(value.trim()).filter { it.isNotEmpty() }
        is JSONArray -> (0 until value.length()).mapNotNull { index ->
            (value.opt(index) as? String)?.trim()?.takeIf { it.isNotEmpty() }
        }
        else -> emptyList()
    }

    // url 字段可为路径/候选路径，或按音质映射的对象
    private fun parseUrlResult(value: Any?): Pair<List<String>, Map<MusicQuality, List<String>>> {
        if (value !is JSONObject) return parsePaths(value) to emptyMap()
        val map = mutableMapOf<MusicQuality, List<String>>()
        QUALITY_KEYS.forEach { (key, quality) ->
            val paths = parsePaths(value.opt(key))
            if (paths.isNotEmpty()) map[quality] = paths
        }
        return emptyList<String>() to map
    }

    private fun parseExtras(obj: JSONObject?): Map<String, List<String>> {
        if (obj == null) return emptyMap()
        val map = mutableMapOf<String, List<String>>()
        obj.keys().forEach { rawKey ->
            val key = rawKey.trim()
            val paths = parsePaths(obj.opt(rawKey))
            if (key.isNotEmpty() && paths.isNotEmpty()) map[key] = paths
        }
        return map
    }
}