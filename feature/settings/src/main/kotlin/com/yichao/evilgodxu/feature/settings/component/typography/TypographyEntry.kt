package com.yichao.evilgodxu.feature.settings.component.typography

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.yichao.evilgodxu.core.ui.AppIcons
import com.yichao.evilgodxu.core.ui.GroupCard
import com.yichao.evilgodxu.feature.settings.R
import com.yichao.evilgodxu.feature.settings.component.entry.SettingsEntry

// 排版入口，自带 ViewModel 与状态
@Composable
internal fun TypographyEntry(onClick: () -> Unit) {
    GroupCard(title = stringResource(R.string.settings_section_typography)) {
        SettingsEntry(
            icon = AppIcons.TextFields,
            title = stringResource(R.string.settings_typography_title),
            subtitle = stringResource(R.string.settings_typography_desc),
            onClick = onClick,
        )
    }
}
