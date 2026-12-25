package com.yichao.evilgodxu.screens.settings

import com.yichao.evilgodxu.data.music.analysis.BatchTaskState
import com.yichao.evilgodxu.data.music.analysis.GainBatchState
import com.yichao.evilgodxu.data.music.proxy.ProxySourceSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// 内存版平台能力，记录调用不触系统
class FakeSettingsEnvironment(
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

    // 混音画像批量预分析：同样只记录触发，状态由测试推进
    private val mixProfileBatchState = MutableStateFlow(BatchTaskState())

    override val mixProfileBatch: StateFlow<BatchTaskState> = mixProfileBatchState.asStateFlow()

    var mixProfileBatchOpened = false
    var mixProfileBatchStarted = false
    var mixProfileBatchSkipToggled = false
    var mixProfileBatchDismissed = false

    fun setMixProfileBatch(value: BatchTaskState) {
        mixProfileBatchState.value = value
    }

    override fun openMixProfileBatch() {
        mixProfileBatchOpened = true
        mixProfileBatchState.value = BatchTaskState(visible = true, total = 3)
    }

    override fun startMixProfileBatch() {
        mixProfileBatchStarted = true
    }

    override fun toggleMixProfileBatchSkipComputed() {
        mixProfileBatchSkipToggled = true
        mixProfileBatchState.value = mixProfileBatchState.value.copy(
            skipComputed = !mixProfileBatchState.value.skipComputed,
        )
    }

    override fun dismissMixProfileBatch() {
        mixProfileBatchDismissed = true
        mixProfileBatchState.value = BatchTaskState()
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