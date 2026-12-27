package com.yichao.evilgodxu.core.model.uiplugin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream

object EtuiLimits {
    const val MAX_FILE_BYTES: Long = 64L * 1024 * 1024
    const val MAX_MANIFEST_BYTES: Int = 2 * 1024 * 1024
    const val MAX_ENTRY_COUNT: Int = 128
    const val MAX_TOTAL_PLAIN_BYTES: Long = 128L * 1024 * 1024
    const val MAX_FONT_BYTES: Long = 48L * 1024 * 1024
    const val MAX_FONT_TOTAL_BYTES: Long = 96L * 1024 * 1024
    const val MAX_ASSET_BYTES: Long = 4L * 1024 * 1024
    const val MAX_TEXT_ENTRY_BYTES: Long = 2L * 1024 * 1024
}

data class EtuiEntryInput(
    val path: String,
    val kind: Int,
    val bytes: ByteArray,
    val compress: Boolean = true,
)

data class EtuiEntry(
    val path: String,
    val kind: Int,
    val compressed: Boolean,
    val bytes: ByteArray,
)

data class EtuiArchive(
    val manifestJson: String,
    val entries: List<EtuiEntry>,
) {
    fun entryMap(): Map<String, EtuiEntry> = entries.associateBy { it.path }
}

sealed interface EtuiReadResult {
    data class Success(val archive: EtuiArchive) : EtuiReadResult
    data class Failure(val reason: String) : EtuiReadResult
}

/**
 * .etui 二进制容器：固定头 + manifest JSON + 顺序记录 + 整包 SHA-256。
 * 只使用 JDK 标准库，记录解压前后均有字节与哈希双重校验。
 */
object EtuiPackageCodec {
    const val KIND_JSON: Int = 1
    const val KIND_FONT: Int = 2
    const val KIND_IMAGE: Int = 3
    const val KIND_LICENSE: Int = 4

    const val COMPRESS_STORE: Int = 0
    const val COMPRESS_DEFLATE: Int = 1

    private val magic = byteArrayOf('E'.code.toByte(), 'T'.code.toByte(), 'U'.code.toByte(), 'I'.code.toByte())
    private val json = Json { ignoreUnknownKeys = true }

    fun write(output: OutputStream, manifestJson: String, entries: List<EtuiEntryInput>) {
        require(entries.size <= EtuiLimits.MAX_ENTRY_COUNT) { "条目数超过 ${EtuiLimits.MAX_ENTRY_COUNT}" }
        val manifestBytes = manifestJson.toByteArray(Charsets.UTF_8)
        require(manifestBytes.size <= EtuiLimits.MAX_MANIFEST_BYTES) { "manifest 过大" }
        val seen = mutableSetOf<String>()
        var totalPlain = 0L
        val prepared = entries.map { e ->
            validateEntryPathAndKind(e.path, e.kind)
            require(seen.add(e.path)) { "重复条目路径 ${e.path}" }
            require(e.bytes.size.toLong() <= maxPlainForKind(e.kind)) { "条目 ${e.path} 超出大小上限" }
            totalPlain += e.bytes.size
            val stored = if (e.compress && e.bytes.isNotEmpty()) deflate(e.bytes) else e.bytes
            e to stored
        }
        require(totalPlain <= EtuiLimits.MAX_TOTAL_PLAIN_BYTES) { "解压总字节超过上限" }

        val counting = CountingOutputStream(output)
        val digest = MessageDigest.getInstance("SHA-256")
        val digestOut = DigestOutputStream(counting, digest)
        val dataOut = DataOutputStream(digestOut)
        dataOut.write(magic)
        dataOut.writeShort(1)
        dataOut.writeShort(0)
        dataOut.writeInt(manifestBytes.size)
        dataOut.writeInt(prepared.size)
        dataOut.writeLong(totalPlain)
        dataOut.write(manifestBytes)
        for ((entry, stored) in prepared) {
            val pathBytes = entry.path.toByteArray(Charsets.UTF_8)
            dataOut.writeShort(pathBytes.size)
            dataOut.write(pathBytes)
            dataOut.writeByte(entry.kind)
            dataOut.writeByte(if (stored !== entry.bytes) COMPRESS_DEFLATE else COMPRESS_STORE)
            dataOut.writeLong(entry.bytes.size.toLong())
            dataOut.writeLong(stored.size.toLong())
            dataOut.write(sha256(entry.bytes))
            dataOut.write(stored)
        }
        dataOut.flush()
        val fileDigest = digest.digest()
        // 尾部摘要不计入自身哈希
        output.write(fileDigest)
        output.flush()
        require(counting.count <= EtuiLimits.MAX_FILE_BYTES) { ".etui 文件超过 64 MiB 上限" }
    }

    fun toByteArray(manifestJson: String, entries: List<EtuiEntryInput>): ByteArray {
        val out = ByteArrayOutputStream()
        write(out, manifestJson, entries)
        return out.toByteArray()
    }

    fun read(input: InputStream): EtuiReadResult = try {
        val counting = CountingInputStream(input)
        val digest = MessageDigest.getInstance("SHA-256")
        val dataIn = DataInputStream(DigestInputStream(counting, digest))

        val gotMagic = ByteArray(4).also(dataIn::readFully)
        if (!gotMagic.contentEquals(magic)) return EtuiReadResult.Failure("不是有效的 .etui 包（magic 不匹配）")
        val version = dataIn.readUnsignedShort()
        if (version != 1) return EtuiReadResult.Failure("不支持的 .etui 格式版本 $version")
        val flags = dataIn.readUnsignedShort()
        if (flags != 0) return EtuiReadResult.Failure("未知的 .etui 标志位")
        val manifestLen = dataIn.readInt()
        if (manifestLen <= 0 || manifestLen > EtuiLimits.MAX_MANIFEST_BYTES) {
            return EtuiReadResult.Failure("manifest 长度非法")
        }
        val entryCount = dataIn.readInt()
        if (entryCount !in 1..EtuiLimits.MAX_ENTRY_COUNT) {
            return EtuiReadResult.Failure("条目数超出范围（1–${EtuiLimits.MAX_ENTRY_COUNT}）")
        }
        val declaredTotalPlain = dataIn.readLong()
        if (declaredTotalPlain < 0 || declaredTotalPlain > EtuiLimits.MAX_TOTAL_PLAIN_BYTES) {
            return EtuiReadResult.Failure("声明的解压总字节超出预算")
        }

        val manifestBytes = ByteArray(manifestLen).also(dataIn::readFully)
        val manifest = manifestBytes.toString(Charsets.UTF_8)
        val seen = mutableSetOf<String>()
        val entries = ArrayList<EtuiEntry>(entryCount)
        var sumPlain = 0L
        var fontBytes = 0L
        for (index in 0 until entryCount) {
            val pathLen = dataIn.readUnsignedShort()
            if (pathLen !in 1..720) return EtuiReadResult.Failure("条目路径长度非法")
            val path = ByteArray(pathLen).also(dataIn::readFully).toString(Charsets.UTF_8)
            val kind = dataIn.readUnsignedByte()
            val compression = dataIn.readUnsignedByte()
            if (compression !in COMPRESS_STORE..COMPRESS_DEFLATE) {
                return EtuiReadResult.Failure("条目 $path 使用了未知压缩方式")
            }
            val plainLength = dataIn.readLong()
            val storedLength = dataIn.readLong()
            val expectedSha = ByteArray(32).also(dataIn::readFully)
            if (plainLength < 0 || plainLength > maxPlainForKind(kind)) {
                return EtuiReadResult.Failure("条目 $path 声明长度超出类型上限")
            }
            if (storedLength < 0 || storedLength > EtuiLimits.MAX_FILE_BYTES) {
                return EtuiReadResult.Failure("条目 $path 存储长度非法")
            }
            sumPlain += plainLength
            if (sumPlain > EtuiLimits.MAX_TOTAL_PLAIN_BYTES || sumPlain > declaredTotalPlain) {
                return EtuiReadResult.Failure("累计解压字节超过预算")
            }
            validateEntryPathAndKind(path, kind)
            if (!seen.add(path)) return EtuiReadResult.Failure("重复条目路径 $path")
            if (kind == KIND_FONT) {
                fontBytes += plainLength
                if (fontBytes > EtuiLimits.MAX_FONT_TOTAL_BYTES) return EtuiReadResult.Failure("字体总字节超过预算")
            }
            if (counting.count + storedLength > EtuiLimits.MAX_FILE_BYTES) {
                return EtuiReadResult.Failure("包文件超过 64 MiB 上限")
            }
            val stored = ByteArray(storedLength.toInt()).also(dataIn::readFully)
            val plain = if (compression == COMPRESS_DEFLATE) inflateBounded(stored, plainLength.toInt()) else {
                if (stored.size.toLong() != plainLength) return EtuiReadResult.Failure("未压缩条目 $path 长度不一致")
                stored
            }
            if (!MessageDigest.isEqual(sha256(plain), expectedSha)) {
                return EtuiReadResult.Failure("条目 $path 哈希校验失败")
            }
            entries.add(EtuiEntry(path, kind, compression == COMPRESS_DEFLATE, plain))
        }

        if (sumPlain != declaredTotalPlain) return EtuiReadResult.Failure("解压总字节与头部声明不符")
        val computedDigest = digest.digest()
        val trailer = ByteArray(32).also { buf ->
            var read = 0
            while (read < 32) {
                val n = input.read(buf, read, 32 - read)
                if (n < 0) return EtuiReadResult.Failure("包尾哈希缺失（文件被截断）")
                read += n
            }
        }
        if (input.read() != -1) return EtuiReadResult.Failure("包尾后存在多余数据")
        if (counting.count > EtuiLimits.MAX_FILE_BYTES) return EtuiReadResult.Failure("包文件超过 64 MiB 上限")
        if (!MessageDigest.isEqual(computedDigest, trailer)) {
            return EtuiReadResult.Failure("整包哈希校验失败（文件可能被篡改或损坏）")
        }
        EtuiReadResult.Success(EtuiArchive(manifest, entries))
    } catch (e: Exception) {
        EtuiReadResult.Failure("读取 .etui 失败：${e.message.orEmpty().ifBlank { e.javaClass.simpleName }}")
    }

    fun readFile(file: File): EtuiReadResult {
        if (!file.isFile || file.length() > EtuiLimits.MAX_FILE_BYTES) {
            return EtuiReadResult.Failure("插件包不存在或超过 64 MiB 大小上限")
        }
        return file.inputStream().use(::read)
    }

    /** 将 manifest 中的 pageFiles/componentFiles/sheetFiles/shellFile 合并为统一文档 JSON 文本 */
    fun mergeIntoDocumentJson(archive: EtuiArchive): String {
        val manifest = json.parseToJsonElement(archive.manifestJson) as? JsonObject
            ?: throw IllegalArgumentException("manifest 不是 JSON 对象")
        val entryMap = archive.entryMap()

        fun readJsonEntry(path: String): JsonObject {
            val entry = entryMap[path] ?: throw IllegalArgumentException("缺少包内文件 $path")
            if (entry.kind != KIND_JSON) throw IllegalArgumentException("页面引用不是 JSON 条目：$path")
            return json.parseToJsonElement(entry.bytes.toString(Charsets.UTF_8)) as? JsonObject
                ?: throw IllegalArgumentException("包内 JSON 根不是对象：$path")
        }

        fun mergeFileMap(existingKey: String, filesKey: String): JsonObject {
            val out = linkedMapOf<String, kotlinx.serialization.json.JsonElement>()
            (manifest[existingKey] as? JsonObject)?.forEach { (k, v) -> out[k] = v }
            (manifest[filesKey] as? JsonObject)?.forEach { (k, v) ->
                val path = (v as? JsonPrimitive)?.takeIf { it.isString }?.content
                    ?: throw IllegalArgumentException("页面文件映射 '$k' 必须是路径字符串")
                if (!UiPluginParser.isSafeRelativePath(path)) throw IllegalArgumentException("不安全的页面路径 $path")
                out[k] = readJsonEntry(path)
            }
            return JsonObject(out)
        }

        val routes = mergeFileMap("pages", "pageFiles")
        val components = mergeFileMap("components", "componentFiles")
        val sheets = mergeFileMap("sheets", "sheetFiles")
        val shellPath = (manifest["shellFile"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return buildJsonObject {
            manifest.forEach { (k, v) ->
                if (k !in setOf("pageFiles", "componentFiles", "sheetFiles", "shellFile", "pages", "components", "sheets", "shell")) put(k, v)
            }
            put("routes", routes)
            if (components.isNotEmpty()) put("components", components)
            if (sheets.isNotEmpty()) put("sheets", sheets)
            if (shellPath != null) put("shell", readJsonEntry(shellPath)) else manifest["shell"]?.let { put("shell", it) }
        }.toString()
    }

    fun validatePackageReferences(archive: EtuiArchive, document: UiPluginDocument) {
        val entryMap = archive.entryMap()
        document.fonts.values.forEach { font ->
            font.faces.forEach { face ->
                val entry = entryMap[face.asset] ?: throw IllegalArgumentException("字体文件不存在：${face.asset}")
                if (entry.kind != KIND_FONT) throw IllegalArgumentException("引用不是字体文件：${face.asset}")
            }
        }
        document.licenses.forEach { path ->
            val entry = entryMap[path] ?: throw IllegalArgumentException("许可文件不存在：$path")
            if (entry.kind != KIND_LICENSE) throw IllegalArgumentException("许可路径类型错误：$path")
        }
    }

    private fun maxPlainForKind(kind: Int): Long = when (kind) {
        KIND_JSON -> 2L * 1024 * 1024
        KIND_FONT -> EtuiLimits.MAX_FONT_BYTES
        KIND_IMAGE -> EtuiLimits.MAX_ASSET_BYTES
        KIND_LICENSE -> EtuiLimits.MAX_TEXT_ENTRY_BYTES
        else -> 0L
    }

    private fun validateEntryPathAndKind(path: String, kind: Int) {
        require(kind in KIND_JSON..KIND_LICENSE) { "未知条目类型 $kind" }
        require(UiPluginParser.isSafeRelativePath(path)) { "不安全的路径 $path" }
        val lower = path.lowercase()
        val fileName = lower.substringAfterLast('/')
        val ok = when (kind) {
            KIND_JSON -> lower.endsWith(".json")
            KIND_FONT -> lower.endsWith(".ttf") || lower.endsWith(".otf")
            KIND_IMAGE -> lower.endsWith(".png") || lower.endsWith(".webp")
            KIND_LICENSE -> lower.endsWith(".txt") || lower.endsWith(".md") || fileName == "license" || fileName == "notice"
            else -> false
        }
        require(ok) { "条目扩展名与类型不符或包含可执行文件：$path" }
    }

    private fun deflate(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        DeflaterOutputStream(out).use { it.write(bytes) }
        return out.toByteArray()
    }

    private fun inflateBounded(stored: ByteArray, expectedSize: Int): ByteArray {
        if (expectedSize < 0) throw IllegalArgumentException("负的解压大小")
        val out = ByteArrayOutputStream(minOf(expectedSize, 1024 * 1024).coerceAtLeast(64))
        InflaterInputStream(ByteArrayInputStream(stored)).use { input ->
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                if (total > expectedSize) throw IllegalArgumentException("条目解压后超过声明字节数")
                out.write(buffer, 0, n)
            }
            if (total != expectedSize.toLong()) throw IllegalArgumentException("条目解压字节数少于声明值")
        }
        return out.toByteArray()
    }

    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    private class CountingOutputStream(out: OutputStream) : OutputStream() {
        private val delegate = out
        var count: Long = 0
            private set

        override fun write(b: Int) {
            if (count >= EtuiLimits.MAX_FILE_BYTES) throw IllegalArgumentException("包文件超过 64 MiB 上限")
            delegate.write(b)
            count++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (count + len > EtuiLimits.MAX_FILE_BYTES) throw IllegalArgumentException("包文件超过 64 MiB 上限")
            delegate.write(b, off, len)
            count += len
        }

        override fun flush() = delegate.flush()
        override fun close() = delegate.close()
    }

    private class CountingInputStream(input: InputStream) : FilterInputStream(input) {
        var count: Long = 0
            private set

        override fun read(): Int {
            val r = super.read()
            if (r >= 0) count++
            return r
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n > 0) count += n
            return n
        }
    }
}
