package com.yichao.evilgodxu.core.ui.plugin

import com.yichao.evilgodxu.core.model.uiplugin.EtuiArchive
import com.yichao.evilgodxu.core.model.uiplugin.EtuiEntry
import com.yichao.evilgodxu.core.model.uiplugin.EtuiPackageCodec
import com.yichao.evilgodxu.core.model.uiplugin.EtuiReadResult
import com.yichao.evilgodxu.core.model.uiplugin.UiParseResult
import com.yichao.evilgodxu.core.model.uiplugin.UiPluginDocument
import com.yichao.evilgodxu.core.model.uiplugin.UiPluginParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/**
 * 统一加载主题源码目录或打包好的 .etui，返回同一套 UiPluginDocument 与 EtuiArchive。
 * 目录模式复用生产合并逻辑 EtuiPackageCodec.mergeIntoDocumentJson，避免快照解析与正式安装规则不一致。
 */
object UiThemeSnapshotLoader {
    data class Loaded(
        val document: UiPluginDocument,
        val archive: EtuiArchive,
    )

    private val json = Json { ignoreUnknownKeys = true }

    fun load(source: File): Loaded {
        val archive = when {
            source.isFile && source.name.endsWith(".etui", ignoreCase = true) -> {
                when (val read = EtuiPackageCodec.readFile(source)) {
                    is EtuiReadResult.Success -> read.archive
                    is EtuiReadResult.Failure -> throw IllegalArgumentException("读取 .etui 失败：${read.reason}")
                }
            }
            source.isDirectory -> buildArchiveFromDirectory(source)
            else -> throw IllegalArgumentException("主题路径不存在或不是目录/.etui：${source.absolutePath}")
        }
        val merged = EtuiPackageCodec.mergeIntoDocumentJson(archive)
        val document = when (val parsed = UiPluginParser.parse(merged)) {
            is UiParseResult.Success -> parsed.document
            is UiParseResult.Failure -> throw IllegalArgumentException("主题解析失败：${parsed.errors.take(3).joinToString("；") { it.toString() }}")
        }
        EtuiPackageCodec.validatePackageReferences(archive, document)
        return Loaded(document, archive)
    }

    /**
     * 主题里的 `$token:...` 在首次解析时就被替换成常量，所以 token 覆盖必须在合并 JSON 层改写后重新 parse。
     * key 用点分路径（如 `colors.bg`），兼容原本就含点的扁平键。
     */
    fun withTokenOverrides(archive: EtuiArchive, tokenOverrides: Map<String, String>): UiPluginDocument {
        val root = json.parseToJsonElement(EtuiPackageCodec.mergeIntoDocumentJson(archive)).jsonObject
        val rawTokens = (root["tokens"] as? JsonObject) ?: JsonObject(emptyMap())
        val updatedTokens = tokenOverrides.entries.fold(rawTokens) { acc, (k, v) -> putToken(acc, k.split("."), JsonPrimitive(v)) }
        val merged = JsonObject(root.toMutableMap().apply { put("tokens", updatedTokens) }).toString()
        return when (val parsed = UiPluginParser.parse(merged)) {
            is UiParseResult.Success -> parsed.document
            is UiParseResult.Failure -> throw IllegalArgumentException("覆盖 token 后主题解析失败：${parsed.errors.take(3).joinToString("；") { it.toString() }}")
        }
    }

    private fun putToken(node: JsonObject, segments: List<String>, value: JsonElement): JsonObject {
        val m = node.toMutableMap()
        val first = segments.first()
        if (segments.size == 1) {
            m[first] = value
        } else {
            val child = (m[first] as? JsonObject) ?: JsonObject(emptyMap())
            m[first] = putToken(child, segments.drop(1), value)
        }
        return JsonObject(m)
    }

    private fun buildArchiveFromDirectory(dir: File): EtuiArchive {
        val manifestFile = File(dir, "manifest.json")
        require(manifestFile.isFile) { "目录缺少 manifest.json：${dir.absolutePath}" }
        val manifestText = manifestFile.readText(Charsets.UTF_8)
        val manifest = json.parseToJsonElement(manifestText).jsonObject

        val relJsonPaths = linkedSetOf<String>()
        (manifest["shellFile"] as? JsonPrimitive)?.takeIf { it.isString }?.let { relJsonPaths += it.content }
        for (mapKey in listOf("pageFiles", "componentFiles", "sheetFiles")) {
            (manifest[mapKey] as? JsonObject)?.values?.forEach { v ->
                (v as? JsonPrimitive)?.takeIf { it.isString }?.let { relJsonPaths += it.content }
            }
        }

        val entries = mutableListOf<EtuiEntry>()
        for (rel in relJsonPaths) {
            val f = safeResolve(dir, rel)
            require(f.isFile) { "缺少 JSON 文件：$rel" }
            entries += EtuiEntry(rel, EtuiPackageCodec.KIND_JSON, compressed = false, bytes = f.readBytes())
        }

        val fontAssets = linkedSetOf<String>()
        (manifest["fonts"] as? JsonObject)?.values?.forEach { spec ->
            (spec as? JsonObject)?.get("faces")?.let { faces ->
                (faces as? kotlinx.serialization.json.JsonArray)?.forEach { face ->
                    ((face as? JsonObject)?.get("asset") as? JsonPrimitive)?.content?.let { fontAssets += it }
                }
            }
        }
        val distAssets = findAssetsInSiblingDist(dir)
        for (asset in fontAssets) {
            val local = File(dir, asset)
            val bytes = when {
                local.isFile -> local.readBytes()
                distAssets.containsKey(asset) -> distAssets.getValue(asset)
                File(System.getProperty("java.io.tmpdir"), File(asset).name).let { it.isFile && it.length() > 1024 } ->
                    File(System.getProperty("java.io.tmpdir"), File(asset).name).readBytes()
                else -> null
            }
            if (bytes != null) entries += EtuiEntry(asset, EtuiPackageCodec.KIND_FONT, compressed = false, bytes = bytes)
        }
        (manifest["licenses"] as? kotlinx.serialization.json.JsonArray)?.forEach { item ->
            val rel = (item as? JsonPrimitive)?.content ?: return@forEach
            val local = safeResolve(dir, rel)
            val bytes = if (local.isFile) local.readBytes() else distAssets[rel]
            requireNotNull(bytes) { "许可文件不存在：$rel" }
            entries += EtuiEntry(rel, EtuiPackageCodec.KIND_LICENSE, compressed = false, bytes = bytes)
        }
        return EtuiArchive(manifestJson = manifestText, entries = entries)
    }

    private fun findAssetsInSiblingDist(dir: File): Map<String, ByteArray> {
        val dist = File(dir, "dist")
        val firstEtui = dist.listFiles { f -> f.isFile && f.name.endsWith(".etui") }?.maxByOrNull { it.lastModified() } ?: return emptyMap()
        val archive = (EtuiPackageCodec.readFile(firstEtui) as? EtuiReadResult.Success)?.archive ?: return emptyMap()
        return archive.entries
            .filter { it.kind == EtuiPackageCodec.KIND_FONT || it.kind == EtuiPackageCodec.KIND_LICENSE }
            .associate { it.path to it.bytes }
    }

    private fun safeResolve(dir: File, rel: String): File {
        val target = File(dir, rel).canonicalFile
        val root = dir.canonicalFile
        require(target.path.startsWith(root.path + File.separator)) { "非法相对路径：$rel" }
        return target
    }
}
