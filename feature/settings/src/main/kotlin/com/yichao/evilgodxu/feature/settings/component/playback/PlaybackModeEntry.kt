package com.yichao.evilgodxu.feature.settings.component.playback

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.yichao.evilgodxu.core.ui.AppIcons
import com.yichao.evilgodxu.core.ui.GroupCard
import com.yichao.evilgodxu.feature.settings.R
import com.yichao.evilgodxu.feature.settings.component.entry.SettingsEntry

// 播放模式入口，页内层级展开
@Composable
internal fun PlaybackModeEntry(onClick: () -> Unit) {
    GroupCard(title = stringResource(R.string.settings_section_player)) {
        SettingsEntry(
            icon = AppIcons.PlayArrow,
            title = stringResource(R.string.settings_entry_playback_mode),
            subtitle = stringResource(R.string.settings_entry_playback_mode_desc),
            onClick = onClick,
        )
    }
}
