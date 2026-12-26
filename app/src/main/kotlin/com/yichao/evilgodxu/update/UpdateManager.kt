package com.yichao.evilgodxu.update

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.yichao.evilgodxu.R
import com.yichao.evilgodxu.core.common.CrashLogManager
import com.yichao.evilgodxu.core.common.selfPackageInfo
import com.yichao.evilgodxu.core.data.api.MusicHttpClient
import com.yichao.evilgodxu.core.data.persistence.StoragePaths
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Request

enum class UpdateVariant(val fileTag: String) {
    Standard("standard"),
    Full("full"),
}

data class UpdatePackage(
    val variant: UpdateVariant,
    val downloadUrl: String,
    val sha256: String,
)

data class UpdateInfo(
    val latestVersion: String,
    val changelog: String,
    val packages: List<UpdatePackage>,
) {
    init {
        require(packages.isNotEmpty()) { "至少需要一个可下载的安装包" }
    }

    fun packageFor(variant: UpdateVariant): UpdatePackage? =
        packages.firstOrNull { it.variant == variant }

    /** 首选变体缺失时（如历史单附件 Release）回退到实际存在的安装包 */
    fun resolvedVariant(preferred: UpdateVariant): UpdateVariant =
        if (packageFor(preferred) != null) preferred else packages.first().variant
}

sealed class DownloadState {
    data object Idle : DownloadState()
    data class Downloading(val progress: Float) : DownloadState()
    data object Success : DownloadState()
    data object Failed : DownloadState()
}

object UpdateManager {

    private const val TAG = "UpdateManager"

    private const val GITHUB_OWNER = "Evilgodxu"
    private const val GITHUB_REPO = "EchoTide-Music"
    const val GITHUB_REPOSITORY_URL = "https://github.com/$GITHUB_OWNER/$GITHUB_REPO"

    private val fullApkNameRegex = Regex("^EchoTideMusic-.+-full-arm64-v8a\\.apk$", RegexOption.IGNORE_CASE)
    private val standardApkNameRegex = Regex("^EchoTideMusic-.+-arm64-v8a\\.apk$", RegexOption.IGNORE_CASE)

    private val json = Json { ignoreUnknownKeys = true }

    // 仅声明所用字段，其余忽略
    @Serializable
    private data class GitHubRelease(
        val tag_name: String = "",
        val body: String = "",
        val assets: List<GitHubAsset> = emptyList()
    )

    @Serializable
    internal data class GitHubAsset(
        val name: String = "",
        val browser_download_url: String = "",
        // sha256:<hex>，可能为空
        val digest: String = ""
    )

    /**
     * 按变体精确选附件，避免两包同发时取到另一个版本。
     * Full 必须匹配带 -full 的标准命名；Standard 兼容旧 Release 里非 -full 的自定义 APK 名。
     */
    internal fun selectApkAsset(assets: List<GitHubAsset>, variant: UpdateVariant): GitHubAsset? {
        val apks = assets.filter { it.name.endsWith(".apk", ignoreCase = true) && it.browser_download_url.isNotBlank() }
        return when (variant) {
            UpdateVariant.Full -> apks.firstOrNull { fullApkNameRegex.matches(it.name) }
            UpdateVariant.Standard -> apks.firstOrNull {
                standardApkNameRegex.matches(it.name) && !fullApkNameRegex.matches(it.name)
            } ?: apks.firstOrNull { !fullApkNameRegex.matches(it.name) }
        }
    }

    internal fun collectPackages(assets: List<GitHubAsset>): List<UpdatePackage> =
        UpdateVariant.entries.mapNotNull { variant ->
            val asset = selectApkAsset(assets, variant) ?: return@mapNotNull null
            val url = asset.browser_download_url.trim()
            if (!url.startsWith("https://")) return@mapNotNull null
            UpdatePackage(variant = variant, downloadUrl = url, sha256 = sha256FromDigest(asset.digest))
        }

    // 哈希取自 digest 里的 sha256: 前缀，缺失留空，下载时拒绝安装
    internal fun sha256FromDigest(digest: String): String =
        digest.substringAfter("sha256:", "").trim().lowercase()

    // 判定是否提示更新：版本更高且不在忽略列表
    internal fun shouldOfferUpdate(latest: String, current: String, ignored: String?): Boolean =
        isNewerVersion(latest, current) && latest != ignored

    fun currentDay(): String =
        java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())

    suspend fun checkForUpdate(
        store: UpdateStore,
        context: Context,
        force: Boolean = false,
        onError: ((Exception) -> Unit)? = null
    ): UpdateInfo? {
        val day = currentDay()
        // 非强制检查每天仅一次
        if (!force && !store.shouldCheckUpdate(day)) {
            return null
        }

        return try {
            val release = withContext(Dispatchers.IO) {
                val url = "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"
                json.decodeFromString<GitHubRelease>(readJson(url))
            }

            val latest = normalizeVersion(release.tag_name)
            val current = getCurrentVersion(context)
            val ignored = store.ignoredVersion()?.let(::normalizeVersion)
            val offerUpdate = shouldOfferUpdate(latest, current, ignored)

            // 顺带清理旧版本安装包；保留目标版本下两个变体的包
            withContext(Dispatchers.IO) {
                pruneOutdatedPackages(context, keepVersion = if (offerUpdate) latest else null)
            }

            if (offerUpdate) {
                val packages = collectPackages(release.assets)
                if (packages.isEmpty()) throw IllegalStateException("GitHub Release 未提供可用 APK")
                val pending = PendingUpdate(version = latest, packages = packages, changelog = release.body)
                store.recordCheck(today = day, pending = pending)

                UpdateInfo(
                    latestVersion = latest,
                    changelog = release.body,
                    packages = packages,
                )
            } else {
                store.recordCheck(today = day, pending = null)
                null
            }
        } catch (e: Exception) {
            CrashLogManager.logException(TAG, "检查更新失败", e)
            onError?.invoke(e)
            null
        }
    }

    internal fun apkFileName(version: String, variant: UpdateVariant): String =
        "EchoTideMusic_${version}_${variant.fileTag}.apk"

    private fun versionPrefix(version: String): String = "EchoTideMusic_${version}_"

    // 清理非目标版本的安装包；keepVersion 为 null 时全清
    private fun pruneOutdatedPackages(context: Context, keepVersion: String?) {
        val dir = File(context.getExternalFilesDir(null), StoragePaths.UPDATE_DIR_NAME)
        pruneApkFiles(dir, keepVersion?.let(::versionPrefix))
    }

    // 只删非保留版本前缀的 APK 文件，目录与非 APK 文件不动
    internal fun pruneApkFiles(dir: File, keepPrefix: String?) {
        dir.listFiles()
            ?.filter { it.isFile && it.extension.equals("apk", ignoreCase = true) }
            ?.filterNot { keepPrefix != null && it.name.startsWith(keepPrefix) }
            ?.forEach { it.delete() }
    }

    private fun readJson(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("X-GitHub-Api-Version", "2026-03-10")
            .header("User-Agent", "EchoTideMusic/$GITHUB_REPO")
            .build()
        return MusicHttpClient.client.newCall(request).execute().use { resp ->
            val text = resp.body.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException("更新服务响应异常: HTTP ${resp.code}")
            text
        }
    }

    internal fun normalizeVersion(version: String): String {
        return version.trim().trimStart('v', 'V')
    }

    private fun getCurrentVersion(context: Context): String {
        return try {
            val pkgInfo = selfPackageInfo(context)
            pkgInfo.versionName ?: "0.0.0"
        } catch (e: PackageManager.NameNotFoundException) {
            CrashLogManager.logException(TAG, "获取当前版本号失败", e)
            "0.0.0"
        }
    }

    /** 下载所选变体并引导安装；已有同名包先校验；15 秒无进度判失败 */
    suspend fun downloadAndInstall(
        store: UpdateStore,
        context: Context,
        updateInfo: UpdateInfo,
        variant: UpdateVariant,
        onProgress: (Float) -> Unit = {}
    ): Boolean {
        val target = updateInfo.packageFor(variant) ?: run {
            onProgress(-1f)
            return false
        }
        val downloadUrl = requireHttps(target.downloadUrl)
        val fileName = apkFileName(updateInfo.latestVersion, variant)
        val updateDir = File(context.getExternalFilesDir(null), StoragePaths.UPDATE_DIR_NAME)
        val finalFile = File(updateDir, fileName)

        // 全部在 IO 线程，避免 IPC 阻塞主线程
        return withContext(Dispatchers.IO) {
            updateDir.mkdirs()
            if (finalFile.exists()) {
                if (verifyApkHash(finalFile, target.sha256)) {
                    onProgress(1f)
                    installApk(store, context, finalFile)
                    return@withContext true
                }
                finalFile.delete()
            }

            val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            // 进程被杀后系统下载可能仍在跑，先停掉旧任务并清掉旧版本残留，避免占用目标目录
            cancelStaleDownloads(dm, downloadUrl, updateDir)
            pruneApkFiles(updateDir, keepPrefix = null)

            // 每次尝试用独立目标文件，杜绝复用半截文件导致断点续传与进度口径错位
            val downloadFile = File(
                updateDir,
                "EchoTideMusic_${updateInfo.latestVersion}_${variant.fileTag}_${System.currentTimeMillis()}.apk"
            )
            val req = DownloadManager.Request(downloadUrl.toUri())
                .setTitle(context.getString(R.string.update_notification_title))
                .setDescription(context.getString(R.string.update_notification_downloading, updateInfo.latestVersion))
                .setDestinationUri(Uri.fromFile(downloadFile))
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                .setAllowedOverMetered(true)
                .setAllowedOverRoaming(true)

            val downloadId = dm.enqueue(req)
            var lastProgressBytes = -1L
            var stallCount = 0
            val stallTimeout = 30  // 30 次无进度 * 500ms = 15 秒

            while (true) {
                val (status, done, total) = dm.query(DownloadManager.Query().setFilterById(downloadId)).use { cursor ->
                    if (!cursor.moveToFirst()) return@use null
                    Triple(
                        cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
                        cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                        cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                    )
                } ?: break

                when (status) {
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        onProgress(1f)
                        // 与所选变体对应的期望 SHA-256 比对，不符即拒绝安装
                        if (!verifyApkHash(downloadFile, target.sha256)) {
                            downloadFile.delete()
                            onProgress(-1f)
                            return@withContext false
                        }
                        val installFile = promoteDownloadedPackage(downloadFile, finalFile)
                        installApk(store, context, installFile)
                        return@withContext true
                    }
                    DownloadManager.STATUS_FAILED -> {
                        downloadFile.delete()
                        onProgress(-1f)
                        return@withContext false
                    }
                    else -> {
                        if (total > 0) {
                            // 进度按 0..1 收口，防止异常续传口径把百分比顶过 100%
                            onProgress((done.toFloat() / total).coerceIn(0f, 1f))
                        }

                        if (done == lastProgressBytes) {
                            stallCount++
                            if (stallCount >= stallTimeout) {
                                dm.remove(downloadId)
                                downloadFile.delete()
                                onProgress(-1f)
                                return@withContext false
                            }
                        } else {
                            lastProgressBytes = done
                            stallCount = 0
                        }
                        delay(500)
                    }
                }
            }
            downloadFile.delete()
            onProgress(-1f)
            false
        }
    }

    // 只停本应用发起的旧更新下载：同下载地址或目标落在专属更新目录
    private fun cancelStaleDownloads(dm: DownloadManager, url: String, updateDir: File) {
        val dirUri = Uri.fromFile(updateDir).toString().trimEnd('/') + '/'
        try {
            val staleIds = mutableListOf<Long>()
            dm.query(DownloadManager.Query()).use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
                val uriCol = cursor.getColumnIndex(DownloadManager.COLUMN_URI)
                val localCol = cursor.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI)
                while (cursor.moveToNext()) {
                    val uri = if (uriCol >= 0) cursor.getString(uriCol) else null
                    val local = if (localCol >= 0) cursor.getString(localCol) else null
                    if (uri == url || local?.startsWith(dirUri) == true) {
                        staleIds += cursor.getLong(idCol)
                    }
                }
            }
            staleIds.forEach { dm.remove(it) }
        } catch (_: Exception) {
            // 查询失败不影响新任务用独立目标文件继续下载
        }
    }

    // 成功后归正为固定文件名，后续清理与校验共用；改名失败直接用临时名安装
    private fun promoteDownloadedPackage(downloadFile: File, finalFile: File): File {
        finalFile.delete()
        return if (downloadFile.renameTo(finalFile)) finalFile else downloadFile
    }

    // 拉起系统安装器后清除待更新提示；APK 文件留给替换完成广播后统一按一键清理规则回收
    private suspend fun installApk(store: UpdateStore, context: Context, apkFile: File) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
        clearPendingUpdate(store)
    }

    // 校验 SHA-256；缺失或不符判失败
    internal fun verifyApkHash(file: File, expected: String): Boolean {
        if (expected.isBlank()) {
            CrashLogManager.logException(TAG, "APK 缺少期望哈希，拒绝安装: ${file.name}")
            return false
        }
        val actual = runCatching { sha256Hex(file) }.getOrElse { e ->
            CrashLogManager.logException(TAG, "计算 APK 哈希失败: ${file.name}", e)
            return false
        }
        if (!actual.equals(expected, ignoreCase = true)) {
            CrashLogManager.logException(TAG, "APK 哈希不匹配（期望 $expected，实际 $actual），拒绝安装")
            return false
        }
        return true
    }

    // 流式算 SHA-256，不整包读入
    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    // 仅允许 HTTPS 地址
    internal fun requireHttps(url: String): String {
        if (!url.startsWith("https://")) {
            throw IllegalArgumentException("不安全的下载地址: $url")
        }
        return url
    }

    suspend fun clearPendingUpdate(store: UpdateStore) {
        store.clearPending()
    }

    /** 读取待更新信息；同一天重开不再自动检查 */
    suspend fun readPendingUpdate(store: UpdateStore): UpdateInfo? {
        val pending = store.readPending() ?: return null
        return UpdateInfo(
            latestVersion = pending.version,
            changelog = pending.changelog,
            packages = pending.packages,
        )
    }

    // 逐段按整数比较，避免 1.10 < 1.9
    internal fun isNewerVersion(latest: String, current: String): Boolean {
        val l = latest.split(".").mapNotNull { it.toIntOrNull() }
        val c = current.split(".").mapNotNull { it.toIntOrNull() }
        for (i in 0 until maxOf(l.size, c.size)) {
            val lv = l.getOrElse(i) { 0 }
            val cv = c.getOrElse(i) { 0 }
            if (lv > cv) return true
            if (lv < cv) return false
        }
        return false
    }
}
