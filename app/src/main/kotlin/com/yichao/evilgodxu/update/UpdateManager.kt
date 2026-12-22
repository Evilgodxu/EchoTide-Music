package com.yichao.evilgodxu.update

import android.app.DownloadManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.net.toUri
import com.yichao.evilgodxu.R
import com.yichao.evilgodxu.data.music.api.MusicHttpClient
import com.yichao.evilgodxu.data.persistence.StoragePaths
import com.yichao.evilgodxu.log.CrashLogManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.Serializable
import okhttp3.Request

data class UpdateInfo(
    val latestVersion: String,
    val downloadUrl: String,
    val changelog: String,
    // 期望 SHA-256 小写十六进制；空表示不可校验
    val sha256: String = "",
    val isDownloading: Boolean = false,
    val downloadId: Long? = null
)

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

    // 选首个 APK 资源；URL 与哈希校验留给调用方
    internal fun selectApkAsset(assets: List<GitHubAsset>): GitHubAsset? =
        assets.firstOrNull { it.name.endsWith(".apk") }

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

            // 顺带清理旧安装包，只保留本次可安装的那份
            withContext(Dispatchers.IO) {
                pruneOutdatedPackages(context, keepVersion = if (offerUpdate) latest else null)
            }

            if (offerUpdate) {
                val apkAsset = selectApkAsset(release.assets)
                    ?: throw IllegalStateException("GitHub Release 未提供可用 APK")
                val downloadUrl = apkAsset.browser_download_url.takeIf { it.isNotBlank() }
                    ?: throw IllegalStateException("GitHub Release 未提供可用 APK")
                val sha256 = sha256FromDigest(apkAsset.digest)

                // 一次写入检查日与待更新，避免中间态
                store.recordCheck(
                    today = day,
                    pending = PendingUpdate(
                        version = latest,
                        url = downloadUrl,
                        changelog = release.body,
                        sha256 = sha256,
                    ),
                )

                UpdateInfo(
                    latestVersion = latest,
                    downloadUrl = downloadUrl,
                    changelog = release.body,
                    sha256 = sha256
                )
            } else {
                store.recordCheck(today = day, pending = null)
                null
            }
        } catch (e: Exception) {
            CrashLogManager.logException("UpdateManager", "检查更新失败", e)
            onError?.invoke(e)
            null
        }
    }

    // 文件名由版本号决定，下载与清理共用
    internal fun apkFileName(version: String): String = "EchoTideMusic_$version.apk"

    // 清理非当前版本的安装包；null 时全清
    private fun pruneOutdatedPackages(context: Context, keepVersion: String?) {
        val dir = java.io.File(context.getExternalFilesDir(null), StoragePaths.UPDATE_DIR_NAME)
        pruneApkFiles(dir, keepVersion?.let { apkFileName(it) })
    }

    // 只删 APK 文件，保留指定文件名，目录与非 APK 文件不动
    internal fun pruneApkFiles(dir: java.io.File, keepName: String?) {
        dir.listFiles()
            ?.filter { it.isFile && it.extension.equals("apk", ignoreCase = true) }
            ?.filterNot { it.name == keepName }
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
            val pkgInfo = context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0L))
            pkgInfo.versionName ?: "0.0.0"
        } catch (e: PackageManager.NameNotFoundException) {
            CrashLogManager.logException("UpdateManager", "获取当前版本号失败", e)
            "0.0.0"
        }
    }

    /** 下载并引导安装；已有同名包先校验；15 秒无进度判失败 */
    suspend fun downloadAndInstall(
        store: UpdateStore,
        context: Context,
        updateInfo: UpdateInfo,
        onProgress: (Float) -> Unit = {}
    ): Boolean {
        val fileName = apkFileName(updateInfo.latestVersion)
        // 放自定义 update 子目录，避免留空目录
        val updateDir = java.io.File(context.getExternalFilesDir(null), StoragePaths.UPDATE_DIR_NAME)
        val finalFile = java.io.File(updateDir, fileName)

        // 全部在 IO 线程，避免 IPC 阻塞主线程
        return withContext(Dispatchers.IO) {
            // 真下载时才建目录
            updateDir.mkdirs()
            if (finalFile.exists()) {
                if (verifyApkHash(finalFile, updateInfo.sha256)) {
                    onProgress(1f)
                    installApk(store, context, finalFile)
                    return@withContext true
                }
                finalFile.delete()
            }

            val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            // 进程被杀后系统下载可能仍在跑，先停掉旧任务并清掉残留，避免与新任务写同一目标
            cancelStaleDownloads(dm, updateInfo.downloadUrl, updateDir)
            updateDir.listFiles()?.forEach { it.delete() }

            // 每次尝试用独立目标文件，杜绝复用半截文件导致断点续传与进度口径错位
            val downloadFile = java.io.File(
                updateDir,
                "EchoTideMusic_${updateInfo.latestVersion}_${System.currentTimeMillis()}.apk"
            )
            val req = DownloadManager.Request(requireHttps(updateInfo.downloadUrl).toUri())
                .setTitle(context.getString(R.string.update_notification_title))
                .setDescription(context.getString(R.string.update_notification_downloading, updateInfo.latestVersion))
                .setDestinationUri(Uri.fromFile(downloadFile))
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                .setAllowedOverMetered(true)
                .setAllowedOverRoaming(true)

            val downloadId = dm.enqueue(req)
            var lastProgressBytes = -1L
            var stallCount = 0
            val STALL_TIMEOUT = 30  // 30 次无进度 * 500ms = 15 秒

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
                        // 与 SHA-256 比对，不符即拒绝安装
                        if (!verifyApkHash(downloadFile, updateInfo.sha256)) {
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
                            if (stallCount >= STALL_TIMEOUT) {
                                dm.remove(downloadId)
                                downloadFile.delete()
                                onProgress(-1f)
                                return@withContext false
                            }
                        } else {
                            lastProgressBytes = done
                            stallCount = 0
                        }
                        kotlinx.coroutines.delay(500)
                    }
                }
            }
            downloadFile.delete()
            onProgress(-1f)
            false
        }
    }

    // 只停本应用发起的旧更新下载：同下载地址或目标落在专属更新目录
    private fun cancelStaleDownloads(dm: DownloadManager, url: String, updateDir: java.io.File) {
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
    private fun promoteDownloadedPackage(downloadFile: java.io.File, finalFile: java.io.File): java.io.File {
        finalFile.delete()
        return if (downloadFile.renameTo(finalFile)) finalFile else downloadFile
    }

    // 安装后清掉待更新，避免重复提示
    private suspend fun installApk(store: UpdateStore, context: Context, apkFile: java.io.File) {
        val uri = androidx.core.content.FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val installIntent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
        clearPendingUpdate(store)
    }

    // 校验 SHA-256；缺失或不符判失败
    internal fun verifyApkHash(file: java.io.File, expected: String): Boolean {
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
    private fun sha256Hex(file: java.io.File): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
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
            downloadUrl = pending.url,
            changelog = pending.changelog,
            sha256 = pending.sha256,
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
