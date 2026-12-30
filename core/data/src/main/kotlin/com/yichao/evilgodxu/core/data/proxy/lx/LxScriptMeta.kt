package com.yichao.evilgodxu.core.data.proxy.lx

// 洛雪音源脚本头部注释元数据
data class LxScriptMeta(
    val name: String,
    val description: String,
    val version: String,
    val author: String,
    val homepage: String,
)

private val HEADER_COMMENT = Regex("/\\*[\\s\\S]*?\\*/")

private fun pickField(header: String, key: String): String =
    Regex("@$key\\s+([^\\r\\n*]+)").find(header)?.groupValues?.get(1)?.trim().orEmpty()

// 只读文件首个注释块，字段缺失时留空
fun parseLxScriptMeta(script: String): LxScriptMeta {
    val header = HEADER_COMMENT.find(script)?.value.orEmpty()
    return LxScriptMeta(
        name = pickField(header, "name"),
        description = pickField(header, "description"),
        version = pickField(header, "version"),
        author = pickField(header, "author"),
        homepage = pickField(header, "homepage"),
    )
}
