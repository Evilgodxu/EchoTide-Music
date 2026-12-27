package com.yichao.evilgodxu.feature.settings.component

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.yichao.evilgodxu.feature.settings.SettingsPage
import com.yichao.evilgodxu.feature.settings.SettingsUiState
import com.yichao.evilgodxu.feature.settings.component.appearance.AppearanceEntry
import com.yichao.evilgodxu.feature.settings.component.cache.CacheEntry
import com.yichao.evilgodxu.feature.settings.component.info.AppInfo
import com.yichao.evilgodxu.feature.settings.component.playback.PlaybackModeEntry
import com.yichao.evilgodxu.feature.settings.component.proxy.ProxySourceEntry
import com.yichao.evilgodxu.feature.settings.component.typography.TypographyEntry
import com.yichao.evilgodxu.feature.settings.component.uip.UiPluginEntry

/** 设置根页：五个入口 + 品牌与版本 */
@Composable
internal fun SettingsPane(
    uiState: SettingsUiState,
    innerPadding: PaddingValues,
    onOpenPage: (SettingsPage) -> Unit,
    onVersionClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsScrollColumn(innerPadding = innerPadding, modifier = modifier) {
        AppearanceEntry(onClick = { onOpenPage(SettingsPage.APPEARANCE) })
        PlaybackModeEntry(onClick = { onOpenPage(SettingsPage.PLAYBACK_MODE) })
        TypographyEntry(onClick = { onOpenPage(SettingsPage.TYPOGRAPHY) })
        ProxySourceEntry(
            sourceCount = uiState.proxySources.size,
            onClick = { onOpenPage(SettingsPage.PROXY_SOURCE) },
        )
        UiPluginEntry(
            installedCount = uiState.uiPlugins.size,
            activeName = uiState.uiPlugins.firstOrNull { it.id == uiState.activeUiPluginId && uiState.uiPluginActiveError == null }?.name,
            onClick = { onOpenPage(SettingsPage.UI_PLUGIN) },
        )
        CacheEntry(
            totalBytes = uiState.cacheTotalBytes,
            onClick = { onOpenPage(SettingsPage.STORAGE) },
        )
        AppInfo(uiState.version, onVersionClick)
    }
}
