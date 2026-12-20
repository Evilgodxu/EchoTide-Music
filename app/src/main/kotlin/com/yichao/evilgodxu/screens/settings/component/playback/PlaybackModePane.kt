package com.yichao.evilgodxu.screens.settings.component.playback

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.yichao.evilgodxu.R
import com.yichao.evilgodxu.data.music.analysis.GainBatchState
import com.yichao.evilgodxu.screens.settings.component.SettingsScrollColumn
import com.yichao.evilgodxu.screens.settings.component.entry.SettingsActionRow
import com.yichao.evilgodxu.screens.settings.component.entry.SettingsSwitchRow
import com.yichao.evilgodxu.ui.component.section.GroupCard

/** 播放模式页：交互、曲库与输出三组开关 */
@Composable
internal fun PlaybackModePane(
    miniPlayerEnabled: Boolean,
    syncPlaybackEnabled: Boolean,
    swipeToChangeTrack: Boolean,
    scanVideos: Boolean,
    usbExclusiveOutput: Boolean,
    volumeGain: Boolean,
    gainBatch: GainBatchState,
    innerPadding: PaddingValues,
    onMiniPlayerEnabledChange: (Boolean) -> Unit,
    onSyncPlaybackEnabledChange: (Boolean) -> Unit,
    onSwipeToChangeTrackChange: (Boolean) -> Unit,
    onScanVideosChange: (Boolean) -> Unit,
    onUsbExclusiveOutputChange: (Boolean) -> Unit,
    onVolumeGainChange: (Boolean) -> Unit,
    onGainBatchClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsScrollColumn(innerPadding = innerPadding, modifier = modifier) {
        GroupCard(title = stringResource(R.string.settings_section_interaction)) {
            SettingsSwitchRow(
                title = stringResource(R.string.settings_mini_player_title),
                description = stringResource(R.string.settings_mini_player_desc),
                checked = miniPlayerEnabled,
                onCheckedChange = onMiniPlayerEnabledChange,
            )
            SettingsSwitchRow(
                title = stringResource(R.string.settings_sync_playback_title),
                description = stringResource(R.string.settings_sync_playback_desc),
                checked = syncPlaybackEnabled,
                onCheckedChange = onSyncPlaybackEnabledChange,
            )
            SettingsSwitchRow(
                title = stringResource(R.string.settings_swipe_track_title),
                description = stringResource(R.string.settings_swipe_track_desc),
                checked = swipeToChangeTrack,
                onCheckedChange = onSwipeToChangeTrackChange,
            )
        }
        GroupCard(title = stringResource(R.string.settings_section_library)) {
            SettingsSwitchRow(
                title = stringResource(R.string.settings_scan_videos_title),
                description = stringResource(R.string.settings_scan_videos_desc),
                checked = scanVideos,
                onCheckedChange = onScanVideosChange,
            )
        }
        GroupCard(title = stringResource(R.string.settings_section_output)) {
            SettingsSwitchRow(
                title = stringResource(R.string.settings_volume_gain_title),
                description = stringResource(R.string.settings_volume_gain_desc),
                checked = volumeGain,
                onCheckedChange = onVolumeGainChange,
            )
            // 收起对话框后任务继续，入口直接显示进度
            SettingsActionRow(
                title = stringResource(R.string.settings_gain_batch_title),
                description = if (gainBatch.running) {
                    stringResource(
                        R.string.settings_gain_batch_desc_running,
                        (gainBatch.done + 1).coerceAtMost(gainBatch.total),
                        gainBatch.total,
                    )
                } else {
                    stringResource(R.string.settings_gain_batch_desc)
                },
                onClick = onGainBatchClick,
            )
            SettingsSwitchRow(
                title = stringResource(R.string.settings_usb_exclusive_title),
                description = stringResource(R.string.settings_usb_exclusive_desc),
                checked = usbExclusiveOutput,
                onCheckedChange = onUsbExclusiveOutputChange,
            )
        }
    }
}