package com.yichao.evilgodxu.feature.settings

import android.content.Context
import android.provider.Settings
import com.yichao.evilgodxu.core.audio.analysis.MixProfileBatchController
import com.yichao.evilgodxu.core.common.CrashLogManager
import com.yichao.evilgodxu.core.common.selfPackageInfo
import com.yichao.evilgodxu.core.data.analysis.ReplayGainBatchController
import com.yichao.evilgodxu.core.data.api.MusicHttpClient
import com.yichao.evilgodxu.core.data.cache.CacheInventory
import com.yichao.evilgodxu.core.data.proxy.ProxyParseResult
import com.yichao.evilgodxu.core.data.proxy.ProxySourceSpec
import com.yichao.evilgodxu.core.data.proxy.ProxySourceStore
import com.yichao.evilgodxu.core.model.BatchTaskState
import com.yichao.evilgodxu.core.model.GainBatchState
import com.yichao.evilgodxu.core.permission.OverlayGrantMonitor
import com.yichao.evilgodxu.core.permission.bringAppToFront
import com.yichao.evilgodxu.core.ui.R as UiR
import com.yichao.evilgodxu.feature.settings.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import okhttp3.Request

/** 导入结果：文案已拼好，ViewModel 只放状态 */
internal data class ProxyImportMessage(val text: String?, val failed: Boolean)

/** 平台能力出口，ViewModel 不持 Context */
internal interface SettingsEnvironment {

    val appVersion: String

    // 音源状态流，外部与页内共用
    val proxySources: StateFlow<List<ProxySourceSpec>>

    suspend fun importProxySource(content: String): ProxyImportMessage

    suspend fun setProxySourceEnabled(name: String, enabled: Boolean)

    suspend fun removeProxySource(name: String)

    suspend fun sampleCacheBytes(): Long

    // 批量增益计算：状态流与触发口，任务本身在应用作用域
    val gainBatch: StateFlow<GainBatchState>

    fun openGainBatch()

    fun startGainBatch()

    fun toggleGainBatchSkipComputed()

    fun dismissGainBatch()

    // 混音画像批量预分析：状态流与触发口，任务本身在应用作用域
    val mixProfileBatch: StateFlow<BatchTaskState>

    fun openMixProfileBatch()

    fun startMixProfileBatch()

    fun toggleMixProfileBatchSkipComputed()

    fun dismissMixProfileBatch()

    fun canDrawOverlays(): Boolean

    fun startOverlayGrantMonitor()

    fun stopOverlayGrantMonitor()

    // 扫描范围变化后重建曲库，任务放应用作用域不随页面销毁取消
    fun refreshLibrary()
}

// Android 实现，逐项委托
internal class AndroidSettingsEnvironment(
    private val context: Context,
    private val proxySourceStore: ProxySourceStore,
    private val gainBatchController: ReplayGainBatchController,
    private val mixProfileBatchController: MixProfileBatchController,
    // 重建曲库属应用级容器能力，由宿主传入
    private val onRefreshLibrary: () -> Unit,
) : SettingsEnvironment {

    override val appVersion: String
        get() = selfPackageInfo(context).versionName.orEmpty()

    override val proxySources: StateFlow<List<ProxySourceSpec>>
        get() = proxySourceStore.sources

    // 链接先拉取，文本直接解析
    override suspend fun importProxySource(content: String): ProxyImportMessage =
        withContext(Dispatchers.IO) {
            val raw = if (content.startsWith("http://") || content.startsWith("https://")) {
                fetchText(content)
            } else {
                content
            }
            when {
                raw.isNullOrBlank() -> ProxyImportMessage(
                    text = context.getString(
                        UiR.string.settings_proxy_source_import_failed,
                        context.getString(R.string.settings_proxy_source_link_error),
                    ),
                    failed = true,
                )
                else -> when (val result = proxySourceStore.import(raw)) {
                    is ProxyParseResult.Success -> ProxyImportMessage(text = null, failed = false)
                    is ProxyParseResult.Failure -> ProxyImportMessage(
                        text = context.getString(UiR.string.settings_proxy_source_import_failed, result.reason),
                        failed = true,
                    )
                }
            }
        }

    override suspend fun setProxySourceEnabled(name: String, enabled: Boolean) {
        withContext(Dispatchers.IO) { proxySourceStore.setEnabled(name, enabled) }
    }

    override suspend fun removeProxySource(name: String) {
        withContext(Dispatchers.IO) { proxySourceStore.remove(name) }
    }

    override suspend fun sampleCacheBytes(): Long = withContext(Dispatchers.IO) {
        CacheInventory.sample(context).sumOf { it.sizeBytes }
    }

    override val gainBatch: StateFlow<GainBatchState>
        get() = gainBatchController.state

    override fun openGainBatch() = gainBatchController.open()

    override fun startGainBatch() = gainBatchController.start()

    override fun toggleGainBatchSkipComputed() = gainBatchController.toggleSkipComputed()

    override fun dismissGainBatch() = gainBatchController.dismiss()

    override val mixProfileBatch: StateFlow<BatchTaskState>
        get() = mixProfileBatchController.state

    override fun openMixProfileBatch() = mixProfileBatchController.open()

    override fun startMixProfileBatch() = mixProfileBatchController.start()

    override fun toggleMixProfileBatchSkipComputed() = mixProfileBatchController.toggleSkipComputed()

    override fun dismissMixProfileBatch() = mixProfileBatchController.dismiss()

    override fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    // 授权后自动带回前台，手动返回也会对账
    override fun startOverlayGrantMonitor() {
        OverlayGrantMonitor.start(context) { appContext -> bringAppToFront(appContext) }
    }

    override fun stopOverlayGrantMonitor() = OverlayGrantMonitor.stop()

    override fun refreshLibrary() = onRefreshLibrary()

    private fun fetchText(url: String): String? {
        return try {
            MusicHttpClient.client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (resp.isSuccessful) resp.body.string().trim() else null
            }
        } catch (e: Exception) {
            CrashLogManager.logException("SettingsEnvironment", "拉取代理音源链接失败: $url", e)
            null
        }
    }
}
