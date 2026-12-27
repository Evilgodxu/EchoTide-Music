package com.yichao.evilgodxu.feature.settings

import com.yichao.evilgodxu.core.data.proxy.ProxySourceSpec
import com.yichao.evilgodxu.core.model.GainBatchState
import com.yichao.evilgodxu.core.model.uiplugin.UiInstalledPlugin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// 内存版平台能力，记录调用不触系统
internal class FakeSettingsEnvironment(
    override val appVersion: String = "6.2.3",
    var overlayGranted: Boolean = true,
    var cacheBytes: Long = 0L,
    var importResult: ProxyImportMessage = ProxyImportMessage(text = null, failed = false),
) : SettingsEnvironment {

    var overlayMonitorStarted = false
    var overlayMonitorStopped = false
    var libraryRefreshRequested = false
    val proxySourceEnabledChanges = mutableListOf<Pair<String, Boolean>>()
    val proxySourceRemovals = mutableListOf<String>()

    private val sourcesState = MutableStateFlow<List<ProxySourceSpec>>(emptyList())

    override val proxySources: StateFlow<List<ProxySourceSpec>> = sourcesState.asStateFlow()

    // 批量增益：只记录触发，任务模拟由测试自行推进状态
    private val gainBatchState = MutableStateFlow(GainBatchState())

    override val gainBatch: StateFlow<GainBatchState> = gainBatchState.asStateFlow()

    var gainBatchOpened = false
    var gainBatchStarted = false
    var gainBatchSkipToggled = false
    var gainBatchDismissed = false

    fun setGainBatch(value: GainBatchState) {
        gainBatchState.value = value
    }

    override fun openGainBatch() {
        gainBatchOpened = true
        gainBatchState.value = GainBatchState(visible = true, total = 3)
    }

    override fun startGainBatch() {
        gainBatchStarted = true
    }

    override fun toggleGainBatchSkipComputed() {
        gainBatchSkipToggled = true
        gainBatchState.value = gainBatchState.value.copy(
            skipComputed = !gainBatchState.value.skipComputed,
        )
    }

    override fun dismissGainBatch() {
        gainBatchDismissed = true
        gainBatchState.value = GainBatchState()
    }

    fun setSources(value: List<ProxySourceSpec>) {
        sourcesState.value = value
    }

    override suspend fun importProxySource(content: String): ProxyImportMessage = importResult

    override suspend fun setProxySourceEnabled(name: String, enabled: Boolean) {
        proxySourceEnabledChanges += name to enabled
    }

    override suspend fun removeProxySource(name: String) {
        proxySourceRemovals += name
    }

    private val uiPluginListState = MutableStateFlow<List<UiInstalledPlugin>>(emptyList())
    override val uiPlugins: StateFlow<List<UiInstalledPlugin>> = uiPluginListState.asStateFlow()

    private val activeUiPluginState = MutableStateFlow("")
    override val activeUiPluginId: StateFlow<String> = activeUiPluginState.asStateFlow()

    private val uiPluginErrorState = MutableStateFlow<String?>(null)
    override val uiPluginActiveError: StateFlow<String?> = uiPluginErrorState.asStateFlow()

    var uiPluginImportError: String? = null
    val uiPluginUriImports = mutableListOf<String>()
    val uiPluginUrlImports = mutableListOf<String>()
    val uiPluginActivations = mutableListOf<String>()
    val uiPluginRemovals = mutableListOf<String>()
    var licenseTextsResult: Map<String, String> = emptyMap()

    fun setUiPlugins(list: List<UiInstalledPlugin>, activeId: String = uiPluginListState.value.firstOrNull()?.id.orEmpty()) {
        uiPluginListState.value = list
        activeUiPluginState.value = activeId
    }

    override suspend fun importUiPluginUri(uriString: String): String? {
        uiPluginUriImports += uriString
        return uiPluginImportError
    }

    override suspend fun importUiPluginUrl(url: String): String? {
        uiPluginUrlImports += url
        return uiPluginImportError
    }

    override suspend fun activateUiPlugin(id: String) {
        uiPluginActivations += id
        activeUiPluginState.value = id
    }

    override suspend fun removeUiPlugin(id: String) {
        uiPluginRemovals += id
        uiPluginListState.value = uiPluginListState.value.filterNot { it.id == id }
        if (activeUiPluginState.value == id) activeUiPluginState.value = ""
    }

    override suspend fun uiPluginLicenseTexts(id: String): Map<String, String> = licenseTextsResult

    override suspend fun sampleCacheBytes(): Long = cacheBytes

    override fun canDrawOverlays(): Boolean = overlayGranted

    override fun startOverlayGrantMonitor() {
        overlayMonitorStarted = true
    }

    override fun stopOverlayGrantMonitor() {
        overlayMonitorStopped = true
    }

    override fun refreshLibrary() {
        libraryRefreshRequested = true
    }
}