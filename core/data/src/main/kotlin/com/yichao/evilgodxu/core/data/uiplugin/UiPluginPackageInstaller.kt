package com.yichao.evilgodxu.core.data.uiplugin

import com.yichao.evilgodxu.core.data.persistence.StoragePaths
import com.yichao.evilgodxu.core.model.uiplugin.EtuiPackageCodec
import com.yichao.evilgodxu.core.model.uiplugin.EtuiLimits
import com.yichao.evilgodxu.core.model.uiplugin.EtuiReadResult
import com.yichao.evilgodxu.core.model.uiplugin.UiInstalledPlugin
import com.yichao.evilgodxu.core.model.uiplugin.UiParseResult
import com.yichao.evilgodxu.core.model.uiplugin.UiPluginDocument
import com.yichao.evilgodxu.core.model.uiplugin.UiPluginParser
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

val UI_PLUGIN_STORE: com.yichao.evilgodxu.core.data.persistence.PersistedData =
    com.yichao.evilgodxu.core.data.persistence.PersistedData(
        "ui_plugins",
        com.yichao.evilgodxu.core.data.persistence.PersistedFileKind.DATA_STORE_JSON,
    )

fun uiPluginPackagesRoot(context: android.content.Context): File =
    File(context.filesDir, StoragePaths.UI_PLUGIN_DIR_NAME)

data class UiLoadedPluginData(
    val plugin: UiInstalledPlugin,
    val document: UiPluginDocument,
    val installDir: File,
) {
    fun assetFile(relativePath: String): File? {
        if (!UiPluginParser.isSafeRelativePath(relativePath)) return null
        val root = File(installDir, "assets").canonicalFile
        val target = File(root, relativePath).canonicalFile
        if (!target.path.startsWith(root.path + File.separator)) return null
        return target.takeIf { it.isFile }
    }
}

sealed interface UiPluginInstallOutcome {
    data class Success(val plugin: UiInstalledPlugin) : UiPluginInstallOutcome
    data class Failure(val reason: String) : UiPluginInstallOutcome
}

/** URL 导入安全规则：只允许 HTTPS、不允许内嵌账号口令与回落到明文 HTTP。 */
object UiPluginUrlPolicy {
    fun isAllowedUrl(raw: String): Boolean {
        val uri = runCatching { java.net.URI(raw.trim()) }.getOrNull() ?: return false
        return uri.scheme.equals("https", ignoreCase = true) &&
            !uri.host.isNullOrBlank() &&
            uri.userInfo == null
    }

    fun resolveRedirect(currentUrl: String, location: String): String? {
        val currentUri = runCatching { java.net.URI(currentUrl) }.getOrNull() ?: return null
        val resolved = runCatching { currentUri.resolve(location.trim()).toString() }.getOrNull() ?: return null
        return resolved.takeIf { isAllowedUrl(it) }
    }
}

/**
 * .etui 包安装核心（纯 JVM 文件与哈希逻辑，便于单测）。
 * 先写临时 staging，完整解码校验与字体试解析后原子改名发布，绝不覆盖正在使用的版本目录。
 */
class UiPluginPackageInstaller(
    private val packagesRoot: File,
    private val fontValidator: (File) -> Unit = {},
) {
    private val mutex = Mutex()

    suspend fun installFromInput(
        input: InputStream,
        sourceLabel: String,
        nowMs: Long = System.currentTimeMillis(),
    ): UiPluginInstallOutcome = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (!packagesRoot.exists() && !packagesRoot.mkdirs()) {
                return@withContext UiPluginInstallOutcome.Failure("无法创建插件目录")
            }
            val staging = File(packagesRoot, ".staging-${UUID.randomUUID()}.etui")
            try {
                val hash = copyBounded(input, staging)
                val archive = when (val read = EtuiPackageCodec.readFile(staging)) {
                    is EtuiReadResult.Failure -> return@withContext UiPluginInstallOutcome.Failure(read.reason)
                    is EtuiReadResult.Success -> read.archive
                }
                val mergedJson = runCatching { EtuiPackageCodec.mergeIntoDocumentJson(archive) }
                    .getOrElse { return@withContext UiPluginInstallOutcome.Failure("包文档合并失败：${it.message ?: "格式错误"}") }
                val document = when (val parsed = UiPluginParser.parse(mergedJson)) {
                    is UiParseResult.Failure -> {
                        val detail = parsed.errors.take(3).joinToString("；") { it.toString() }
                        return@withContext UiPluginInstallOutcome.Failure("UI 声明校验未通过：$detail")
                    }
                    is UiParseResult.Success -> parsed.document
                }
                runCatching { EtuiPackageCodec.validatePackageReferences(archive, document) }
                    .getOrElse { return@withContext UiPluginInstallOutcome.Failure("包内引用缺失：${it.message}") }

                val pluginId = document.id
                val pluginRoot = File(packagesRoot, pluginId)
                val versionDirName = versionDirName(document.version, hash)
                val targetDir = safeChild(pluginRoot, versionDirName)
                val meta = UiInstalledPlugin(
                    id = pluginId,
                    name = document.name,
                    version = document.version,
                    author = document.author,
                    license = document.license,
                    contentHash = hash,
                    sizeBytes = staging.length(),
                    installedAtMs = nowMs,
                    sourceUrl = sourceLabel,
                    licenseFiles = document.licenses,
                )
                if (targetDir.isDirectory && File(targetDir, "package.etui").isFile) {
                    return@withContext UiPluginInstallOutcome.Success(meta)
                }

                val tmpDir = File(packagesRoot, ".tmp-${UUID.randomUUID()}")
                try {
                    if (!tmpDir.mkdirs()) return@withContext UiPluginInstallOutcome.Failure("无法创建解压临时目录")
                    if (!pluginRoot.exists() && !pluginRoot.mkdirs()) {
                        tmpDir.deleteRecursively()
                        return@withContext UiPluginInstallOutcome.Failure("无法创建插件目录")
                    }
                    val assetsRoot = File(tmpDir, "assets")
                    val checkedFonts = mutableSetOf<String>()
                    archive.entries.forEach { entry ->
                        when (entry.kind) {
                            EtuiPackageCodec.KIND_JSON -> Unit
                            else -> {
                                val outFile = File(assetsRoot, entry.path).canonicalFile
                                if (!outFile.path.startsWith(assetsRoot.canonicalFile.path + File.separator)) {
                                    throw IllegalArgumentException("不安全的资源路径 ${entry.path}")
                                }
                                outFile.parentFile?.mkdirs()
                                outFile.writeBytes(entry.bytes)
                                if (entry.kind == EtuiPackageCodec.KIND_FONT && checkedFonts.add(entry.path)) {
                                    fontValidator(outFile)
                                }
                            }
                        }
                    }
                    // 包原件另存一份，重载时再次走同一套容器校验
                    if (!staging.renameTo(File(tmpDir, "package.etui"))) {
                        staging.copyTo(File(tmpDir, "package.etui"), overwrite = true)
                    }
                    if (targetDir.exists()) targetDir.deleteRecursively()
                    if (!tmpDir.renameTo(targetDir)) {
                        tmpDir.copyRecursively(targetDir, overwrite = true)
                        tmpDir.deleteRecursively()
                    }
                    UiPluginInstallOutcome.Success(meta)
                } catch (t: Throwable) {
                    tmpDir.deleteRecursively()
                    throw t
                } finally {
                    if (pluginRoot.isDirectory && pluginRoot.listFiles().isNullOrEmpty()) pluginRoot.delete()
                }
            } catch (t: Throwable) {
                UiPluginInstallOutcome.Failure(t.message ?: t.javaClass.simpleName)
            } finally {
                if (staging.exists()) staging.delete()
            }
        }
    }

    suspend fun loadVerified(meta: UiInstalledPlugin): UiLoadedPluginData? = mutex.withLock {
        withContext(Dispatchers.IO) {
            val dir = installDir(meta) ?: return@withContext null
            val packageFile = File(dir, "package.etui")
            if (!packageFile.isFile || packageFile.length() > EtuiLimits.MAX_FILE_BYTES) return@withContext null
            val archive = (EtuiPackageCodec.readFile(packageFile) as? EtuiReadResult.Success)?.archive
                ?: return@withContext null
            val merged = runCatching { EtuiPackageCodec.mergeIntoDocumentJson(archive) }.getOrNull()
                ?: return@withContext null
            val doc = (UiPluginParser.parse(merged) as? UiParseResult.Success)?.document ?: return@withContext null
            runCatching { EtuiPackageCodec.validatePackageReferences(archive, doc) }.getOrElse { return@withContext null }
            UiLoadedPluginData(meta, doc, dir)
        }
    }

    suspend fun readLicenseTexts(meta: UiInstalledPlugin): Map<String, String> = withContext(Dispatchers.IO) {
        meta.licenseFiles.mapNotNull { relative ->
            val file = installDir(meta)?.let { dir ->
                val root = File(dir, "assets").canonicalFile
                val target = File(root, relative).canonicalFile
                if (target.path.startsWith(root.path + File.separator)) target else null
            }
            if (file != null && file.isFile && file.length() <= EtuiLimits.MAX_TEXT_ENTRY_BYTES) {
                relative to file.readText(Charsets.UTF_8)
            } else null
        }.toMap()
    }

    suspend fun pruneUnusedVersions(installed: List<UiInstalledPlugin>) {
        mutex.withLock {
            withContext(Dispatchers.IO) {
                val byId = installed.groupBy { it.id }
                val children = packagesRoot.listFiles() ?: return@withContext
                children.forEach { child ->
                    if (child.name.startsWith(".staging-") || child.name.startsWith(".tmp-")) {
                        if (child.isDirectory) child.deleteRecursively() else child.delete()
                        return@forEach
                    }
                    if (!child.isDirectory) return@forEach
                    val metas = byId[child.name]
                    if (metas == null) {
                        child.deleteRecursively()
                    } else {
                        val keepNames = metas.map { versionDirName(it.version, it.contentHash) }.toSet()
                        child.listFiles()?.filterIsInstance<File>()?.forEach { versionDir ->
                            if (versionDir.isDirectory && versionDir.name !in keepNames) {
                                versionDir.deleteRecursively()
                            }
                        }
                    }
                }
            }
        }
    }

    fun installDir(meta: UiInstalledPlugin): File? {
        if (!Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$").matches(meta.id)) return null
        val dir = safeChild(File(packagesRoot, meta.id), versionDirName(meta.version, meta.contentHash))
        return dir.takeIf { it.isDirectory }
    }

    private fun versionDirName(version: String, hash: String): String {
        val safeVersion = version.replace(Regex("[^A-Za-z0-9._-]"), "_").take(32).ifBlank { "0" }
        return "$safeVersion-${hash.take(16)}"
    }

    private fun safeChild(parent: File, childName: String): File {
        val p = parent.canonicalFile
        val child = File(p, childName).canonicalFile
        require(child.path.startsWith(p.path + File.separator)) { "非法目录路径" }
        return child
    }

    private fun copyBounded(input: InputStream, output: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        FileOutputStream(output).use { out ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                if (total > EtuiLimits.MAX_FILE_BYTES) throw IllegalArgumentException("插件包超过 64 MiB 上限")
                digest.update(buffer, 0, n)
                out.write(buffer, 0, n)
            }
            out.fd.sync()
        }
        if (total == 0L) throw IllegalArgumentException("插件包为空")
        return digest.digest().joinToString("") { byte -> "%02x".format(byte) }
    }
}
