package com.yichao.evilgodxu.core.data.proxy

import com.yichao.evilgodxu.core.data.api.MusicQuality
import org.json.JSONArray
import org.json.JSONObject

// 代理音源数据模型
data class ProxySourceSpec(
    val name: String,
    val version: String,
    val author: String,
    val homepage: String,
    val description: String,
    val platforms: Map<String, ProxyPlatformSpec>,
    // 原始 JSON，持久化与转发展示使用；洛雪源存原始 JS 脚本
    val rawJson: String,
    // 停用的音源不参与任何平台解析
    val enabled: Boolean = true,
    // 洛雪 JS 音源：不参与声明式搜索/直链模板，仅由沙箱运行时取链
    val lxScript: Boolean = false,
)

// 动作可缺省（自定义 search 除外），缺省回退内置
data class ProxyPlatformSpec(
    // 平台名仅自定义平台持有，内置平台取字符串资源
    val name: String? = null,
    val search: ProxyActionSpec? = null,
    val url: ProxyActionSpec? = null,
    val lyric: ProxyActionSpec? = null,
    val pic: ProxyActionSpec? = null,
) {
    val hasAnyAction: Boolean
        get() = search != null || url != null || lyric != null || pic != null
}

// 动作：请求模板、音质映射与结果映射
data class ProxyActionSpec(
    val method: String,
    val url: String,
    val params: Map<String, String>,
    // POST 场景追加到 URL 的查询参数
    val query: Map<String, String>,
    val headers: Map<String, String>,
    val qualities: Map<MusicQuality, String>,
    val result: ProxyResultSpec,
    // POST JSON 请求体模板（原始 JSON 文本），存在时优先于 params 表单
    val jsonBody: String? = null,
) {
    val isPost: Boolean
        get() = method.equals("POST", ignoreCase = true)
}

// 结果映射：每个字段可配置多条候选路径，按顺序取首个非空；未配置为空列表，由调用方回退
data class ProxyResultSpec(
    val list: List<String> = emptyList(),
    val id: List<String> = emptyList(),
    val title: List<String> = emptyList(),
    val artist: List<String> = emptyList(),
    val coverUrl: List<String> = emptyList(),
    val coverId: List<String> = emptyList(),
    val sourceId: List<String> = emptyList(),
    val duration: List<String> = emptyList(),
    // url 通用候选路径，适用于所有音质
    val url: List<String> = emptyList(),
    // 同一响应带多档直链时按音质分别映射；未声明的音质回退 url 候选，两者都无则不可用
    val urlByQuality: Map<MusicQuality, List<String>> = emptyMap(),
    val lyric: List<String> = emptyList(),
    val tlyric: List<String> = emptyList(),
    // 标签字段仅 search 使用，缺省即缓存落地时为空
    val album: List<String> = emptyList(),
    val date: List<String> = emptyList(),
    val trackNo: List<String> = emptyList(),
    val discNo: List<String> = emptyList(),
    // 平台响度，缓存落地写成 ReplayGain
    val rgTrackGain: List<String> = emptyList(),
    val rgTrackPeak: List<String> = emptyList(),
    // 搜索项附加字段，提取后作为后续动作的自定义占位符
    val extras: Map<String, List<String>> = emptyMap(),
)

// JSONPath 子集：支持 $、.字段、[下标] 与 ["带点或空格的键"]
object ProxyJsonPath {

    private sealed interface Step {
        data class Field(val name: String) : Step
        data class Index(val index: Int) : Step
    }

    fun resolve(root: Any?, rawPath: String?): Any? {
        if (rawPath.isNullOrBlank()) return null
        var current: Any? = root
        val trimmed = rawPath.trim()
        val path = if (trimmed.startsWith("$")) trimmed.substring(1) else trimmed
        val steps = parseSteps(path) ?: return null
        for (step in steps) {
            current = when (step) {
                is Step.Field -> (current as? JSONObject)?.opt(step.name)
                is Step.Index -> (current as? JSONArray)?.let { array ->
                    if (step.index in 0 until array.length()) array.get(step.index) else null
                }
            }
            if (current == null || current == JSONObject.NULL) return null
        }
        return current?.takeIf { it != JSONObject.NULL }
    }

    private fun parseSteps(path: String): List<Step>? {
        val steps = mutableListOf<Step>()
        var index = 0
        while (index < path.length) {
            when (path[index]) {
                '.' -> index++
                '[' -> {
                    val parsed = parseBracket(path, index) ?: return null
                    steps += parsed.step
                    index = parsed.nextIndex
                }
                else -> {
                    val start = index
                    while (index < path.length && path[index] != '.' && path[index] != '[') index++
                    val field = path.substring(start, index)
                    if (field.isNotEmpty()) steps += Step.Field(field)
                }
            }
        }
        return steps
    }

    private data class BracketResult(val step: Step, val nextIndex: Int)

    private fun parseBracket(path: String, start: Int): BracketResult? {
        var index = start + 1
        if (index >= path.length) return null
        val first = path[index]
        if (first == '"' || first == '\'') {
            val quote = first
            index++
            val field = StringBuilder()
            var closed = false
            while (index < path.length) {
                val char = path[index]
                if (char == '\\' && index + 1 < path.length) {
                    field.append(path[index + 1])
                    index += 2
                    continue
                }
                if (char == quote) {
                    closed = true
                    index++
                    break
                }
                field.append(char)
                index++
            }
            if (!closed || index >= path.length || path[index] != ']') return null
            return BracketResult(Step.Field(field.toString()), index + 1)
        }
        val close = path.indexOf(']', index)
        if (close < 0) return null
        val itemIndex = path.substring(index, close).trim().toIntOrNull() ?: return null
        if (itemIndex < 0) return null
        return BracketResult(Step.Index(itemIndex), close + 1)
    }
}