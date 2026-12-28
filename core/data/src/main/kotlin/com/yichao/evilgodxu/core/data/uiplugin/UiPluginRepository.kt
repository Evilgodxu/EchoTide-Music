package com.yichao.evilgodxu.core.data.uiplugin

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.util.Log
import androidx.core.content.edit
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStore
import com.yichao.evilgodxu.core.common.CrashLogManager
import com.yichao.evilgodxu.core.data.api.MusicHttpClient
import com.yichao.evilgodxu.core.data.persistence.JsonSerializer
import com.yichao.evilgodxu.core.data.persistence.catchPersistenceIo
import com.yichao.evilgodxu.core.model.uiplugin.EtuiLimits
import com.yichao.evilgodxu.core.model.uiplugin.UiInstalledPlugin
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Request

private val Context.uiPluginDataStore: DataStore<UiPluginArchive> by dataStore(
    fileName = "${UI_PLUGIN_STORE.fileName}",
    serializer = JsonSerializer(UiPluginArchive.serializer(), UiPluginArchive()),
    corruptionHandler = ReplaceFileCorruptionHandler { throwable ->
        CrashLogManager.logException("UiPluginRepository", "UI 插件索引损坏，已重置为官方界面", throwable)
        UiPluginArchive()
    },
)

@Serializable
data class UiPluginArchive(
    val installed: List<UiInstalledPlugin> = emptyList(),
    val activeId: String = "",
)

/** 冷启动门控：插件栈未就绪前宿主只画启动底色，绝不先组合官方原生界面再切换。 */
enum class UiPluginBootPhase {
    /** 首帧读取或插件包/校验尚未完成。 */
    LOADING,
    /** 使用官方原生界面。 */
    OFFICIAL,
    /** 第三方插件已校验并加载完成。 */
    PLUGIN_READY,
}

private const val BOOT_PREFS = "ui_plugin_boot"
private const val BOOT_KEY_ACTIVE_ID = "activeId"
private const val BOOT_KEY_PAPER_COLOR = "paperColor"
private const val DEFAULT_BOOT_PAPER_COLOR = 0xFFECEBE6.toInt()

/**
 * 第三方 UI 插件仓库：只管包、索引和激活态；解析后的文档缓存为不可变快照。
 * 激活态写入与插件列表合并为一次 DataStore 事务，避免半截状态。
 */
class UiPluginRepository(
    context: Context,
    private val scope: CoroutineScope,
    okHttpClient: OkHttpClient = MusicHttpClient.client,
) {
    private val appContext = context.applicationContext
    // 同步镜像上次激活的插件与纸色：DataStore 首帧是异步的，冷启动必须同步知道该不该画官方界面
    private val bootPrefs = appContext.getSharedPreferences(BOOT_PREFS, Context.MODE_PRIVATE)
    private val installer = UiPluginPackageInstaller(
        packagesRoot = uiPluginPackagesRoot(appContext),
        fontValidator = { fontFile ->
            // 系统字体解析器试读，坏字体/非字体文件在发布前拒绝
            Typeface.Builder(fontFile).build()
        },
    )
    private val downloadClient: OkHttpClient = okHttpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val _installed = MutableStateFlow<List<UiInstalledPlugin>>(emptyList())
    val installed: StateFlow<List<UiInstalledPlugin>> = _installed.asStateFlow()

    private val _activeId = MutableStateFlow("")
    val activeId: StateFlow<String> = _activeId.asStateFlow()

    private val _activeError = MutableStateFlow<String?>(null)
    val activeError: StateFlow<String?> = _activeError.asStateFlow()

    private val _loadedPlugin = MutableStateFlow<UiLoadedPluginData?>(null)
    val loadedPlugin: StateFlow<UiLoadedPluginData?> = _loadedPlugin.asStateFlow()

    private val _bootPhase = MutableStateFlow(
        if (bootPrefs.getString(BOOT_KEY_ACTIVE_ID, "").orEmpty().isNotBlank()) {
            UiPluginBootPhase.LOADING
        } else {
            UiPluginBootPhase.OFFICIAL
        },
    )
    val bootPhase: StateFlow<UiPluginBootPhase> = _bootPhase.asStateFlow()

    /** 冷启动 Loading 阶段的启动底色：上次激活插件声明的 `colors.bg`，官方用户不会看到它。 */
    val bootPaperColor: Int = bootPrefs.getInt(BOOT_KEY_PAPER_COLOR, DEFAULT_BOOT_PAPER_COLOR)

    private val loaded = CompletableDeferred<Unit>()
    private var loadedKey: String? = null

    init {
        scope.launch {
            appContext.uiPluginDataStore.data
                .catchPersistenceIo("UiPluginRepository") { UiPluginArchive() }
                .collect { archive ->
                    _installed.value = archive.installed
                    _activeId.value = archive.activeId
                    val activeMeta = archive.installed.firstOrNull { it.id == archive.activeId }
                    val key = activeMeta?.let { "${it.id}:${it.contentHash}" }
                    if (key != loadedKey) {
                        loadedKey = key
                        if (activeMeta == null) {
                            _loadedPlugin.value = null
                            _activeError.value = if (archive.activeId.isNotBlank()) "第三方界面记录已失效，已回退官方界面" else null
                            writeBootMirror(activeId = "", paperColor = null)
                            _bootPhase.value = UiPluginBootPhase.OFFICIAL
                        } else {
                            _bootPhase.value = UiPluginBootPhase.LOADING
                            loadActivePackage(activeMeta)
                            _bootPhase.value = if (_loadedPlugin.value != null) UiPluginBootPhase.PLUGIN_READY else UiPluginBootPhase.OFFICIAL
                        }
                    } else if (activeMeta == null) {
                        _bootPhase.value = UiPluginBootPhase.OFFICIAL
                    } else if (_loadedPlugin.value != null) {
                        _bootPhase.value = UiPluginBootPhase.PLUGIN_READY
                    }
                    loaded.complete(Unit)
                }
        }
    }

    private fun writeBootMirror(activeId: String, paperColor: Int?) {
        bootPrefs.edit {
            putString(BOOT_KEY_ACTIVE_ID, activeId)
            if (paperColor != null) putInt(BOOT_KEY_PAPER_COLOR, paperColor)
        }
    }

    private fun parsePaperColor(loadedData: UiLoadedPluginData): Int {
        val raw = loadedData.document.tokens["colors.bg"]?.trim()?.removePrefix("#") ?: return DEFAULT_BOOT_PAPER_COLOR
        return runCatching {
            val value = raw.toLong(16)
            if (raw.length == 6) (0xFF000000L or value).toInt() else value.toInt()
        }.getOrDefault(DEFAULT_BOOT_PAPER_COLOR)
    }

    suspend fun awaitLoaded() = loaded.await()

    suspend fun importFromUri(uri: Uri, displayName: String = ""): UiPluginInstallOutcome = withContext(Dispatchers.IO) {
        val input = runCatching { appContext.contentResolver.openInputStream(uri) }.getOrNull()
            ?: return@withContext UiPluginInstallOutcome.Failure("无法读取所选文件")
        input.use { stream ->
            val label = displayName.ifBlank { uri.lastPathSegment ?: uri.toString() }
            commitInstallOutcome(installer.installFromInput(stream, label))
        }
    }

    suspend fun importFromFile(file: File): UiPluginInstallOutcome = withContext(Dispatchers.IO) {
        if (!file.isFile) return@withContext UiPluginInstallOutcome.Failure("文件不存在")
        file.inputStream().use { stream -> commitInstallOutcome(installer.installFromInput(stream, file.absolutePath)) }
    }

    suspend fun importFromUrl(url: String): UiPluginInstallOutcome = withContext(Dispatchers.IO) {
        var currentUrl = url.trim()
        val visited = mutableSetOf(currentUrl)
        if (!UiPluginUrlPolicy.isAllowedUrl(currentUrl)) {
            return@withContext UiPluginInstallOutcome.Failure("仅支持 HTTPS 链接，且链接不能包含账号口令")
        }
        repeat(4) { hop ->
            val request = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", MusicHttpClient.MUSIC_USER_AGENT)
                .build()
            val nextUrl: String? = runCatching {
                downloadClient.newCall(request).execute().use { response ->
                    when {
                        response.code in REDIRECT_CODES -> {
                            val location = response.header("Location")
                            val resolved = location?.let { UiPluginUrlPolicy.resolveRedirect(currentUrl, it) }
                            when {
                                resolved == null -> return@withContext UiPluginInstallOutcome.Failure("重定向目标不安全（仅允许 HTTPS）")
                                !visited.add(resolved) -> return@withContext UiPluginInstallOutcome.Failure("重定向形成循环")
                                hop >= 3 -> return@withContext UiPluginInstallOutcome.Failure("下载重定向次数过多")
                            }
                            resolved
                        }
                        response.code == 200 -> {
                            val body = response.body
                            val contentLength = body.contentLength()
                            if (contentLength > EtuiLimits.MAX_FILE_BYTES) {
                                return@withContext UiPluginInstallOutcome.Failure("远端文件超过 64 MiB 上限")
                            }
                            val label = currentUrl.substringBefore('?').substringAfterLast('/').ifBlank { "remote.etui" }
                            body.byteStream().use { stream ->
                                return@withContext commitInstallOutcome(installer.installFromInput(stream, label))
                            }
                        }
                        else -> return@withContext UiPluginInstallOutcome.Failure("下载失败：HTTP ${response.code}")
                    }
                }
            }.getOrElse { return@withContext UiPluginInstallOutcome.Failure("下载异常：${it.message ?: "网络错误"}") }
            currentUrl = nextUrl ?: return@withContext UiPluginInstallOutcome.Failure("下载重定向异常")
        }
        UiPluginInstallOutcome.Failure("下载重定向次数过多")
    }

    suspend fun activate(id: String): Boolean {
        if (_installed.value.none { it.id == id && !it.disabledForSafety }) return false
        appContext.uiPluginDataStore.updateData { archive -> archive.copy(activeId = id) }
        return true
    }

    suspend fun useOfficial() {
        appContext.uiPluginDataStore.updateData { archive -> archive.copy(activeId = "") }
        writeBootMirror(activeId = "", paperColor = null)
    }

    suspend fun delete(id: String) {
        var remaining: List<UiInstalledPlugin> = emptyList()
        appContext.uiPluginDataStore.updateData { archive ->
            remaining = archive.installed.filterNot { it.id == id }
            archive.copy(
                installed = remaining,
                activeId = if (archive.activeId == id) "" else archive.activeId,
            )
        }
        // 先提交状态切换，再清理磁盘文件，确保渲染器不会读到半删目录
        installer.pruneUnusedVersions(remaining)
    }

    suspend fun readLicenseTexts(pluginId: String): Map<String, String> {
        val meta = _installed.value.firstOrNull { it.id == pluginId } ?: return emptyMap()
        return installer.readLicenseTexts(meta)
    }

    fun assetFileForLoaded(relativePath: String): File? = _loadedPlugin.value?.assetFile(relativePath)

    private suspend fun loadActivePackage(meta: UiInstalledPlugin) {
        val loadedData = installer.loadVerified(meta)
        if (loadedData != null && loadedKey == "${meta.id}:${meta.contentHash}") {
            _loadedPlugin.value = loadedData
            _activeError.value = null
            writeBootMirror(activeId = meta.id, paperColor = parsePaperColor(loadedData))
        } else if (loadedKey == "${meta.id}:${meta.contentHash}") {
            _loadedPlugin.value = null
            _activeError.value = "「${meta.name}」插件包损坏或校验失败，已自动回退官方界面"
            writeBootMirror(activeId = "", paperColor = null)
            Log.w("UiPluginRepository", "Active UI plugin verification failed: ${meta.id}")
        }
    }

    private suspend fun commitInstallOutcome(outcome: UiPluginInstallOutcome): UiPluginInstallOutcome {
        if (outcome is UiPluginInstallOutcome.Success) {
            val installedMeta = outcome.plugin
            var nextInstalled: List<UiInstalledPlugin> = emptyList()
            appContext.uiPluginDataStore.updateData { archive ->
                nextInstalled = archive.installed.filterNot { it.id == installedMeta.id } + installedMeta
                archive.copy(
                    installed = nextInstalled,
                    activeId = installedMeta.id,
                )
            }
            installer.pruneUnusedVersions(nextInstalled)
            _activeError.value = null
        }
        return outcome
    }
}

private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
