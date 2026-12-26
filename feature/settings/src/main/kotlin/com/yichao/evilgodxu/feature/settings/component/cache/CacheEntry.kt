package com.yichao.evilgodxu.feature.settings.component.cache

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.yichao.evilgodxu.core.common.formatBytes
import com.yichao.evilgodxu.core.ui.AppIcons
import com.yichao.evilgodxu.core.ui.GroupCard
import com.yichao.evilgodxu.feature.settings.R
import com.yichao.evilgodxu.feature.settings.component.entry.SettingsEntry

// 存储入口，副标题显示合计
@Composable
internal fun CacheEntry(
    totalBytes: Long,
    onClick: () -> Unit,
) {
    GroupCard(title = stringResource(R.string.settings_section_cache)) {
        SettingsEntry(
            icon = AppIcons.Storage,
            title = stringResource(R.string.settings_cache_entry_title),
            subtitle = stringResource(R.string.cache_total, formatBytes(totalBytes)),
            onClick = onClick,
        )
    }
}
