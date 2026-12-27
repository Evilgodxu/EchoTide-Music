package com.yichao.evilgodxu.feature.settings

import com.yichao.evilgodxu.core.data.proxy.ProxySourceSpec
import com.yichao.evilgodxu.core.data.settings.PlaybackSettings
import com.yichao.evilgodxu.core.data.settings.ThemeMode
import com.yichao.evilgodxu.core.model.GainBatchState
import com.yichao.evilgodxu.core.model.uiplugin.UiInstalledPlugin

/** 设置页内层级：换层级只换标题与内容 */
internal enum class SettingsPage {
    ROOT,
    APPEARANCE,
    PLAYBACK_MODE,
    TYPOGRAPHY,
    PROXY_SOURCE,
    UI_PLUGIN,
    STORAGE,
}

internal data class SettingsUiState(
    // 当前层级：返回先退层，根页再交导航栈
    val page: SettingsPage = SettingsPage.ROOT,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    // 播放设置整组入状态
    val playback: PlaybackSettings = PlaybackSettings(),
    // 等待用户从悬浮窗授权页返回
    val overlayPermissionPending: Boolean = false,
    val version: String = "",
    val proxySources: List<ProxySourceSpec> = emptyList(),
    // 导入提示，显示后自动清空
    val proxyImportMessage: String? = null,
    // 导入是否失败，决定提示颜色
    val proxyImportFailed: Boolean = false,
    // 缓存合计，供入口显示
    val cacheTotalBytes: Long = 0L,
    // 批量增益计算进度，任务本身在应用作用域
    val gainBatch: GainBatchState = GainBatchState(),
    val uiPlugins: List<UiInstalledPlugin> = emptyList(),
    val activeUiPluginId: String = "",
    val uiPluginActiveError: String? = null,
    val uiPluginBusy: Boolean = false,
    val uiPluginMessage: String? = null,
    val uiPluginMessageFailed: Boolean = false,
    val uiPluginMessageSuccess: Boolean = false,
    val uiPluginLicenseTitle: String? = null,
    val uiPluginLicenseTexts: Map<String, String> = emptyMap(),
)
