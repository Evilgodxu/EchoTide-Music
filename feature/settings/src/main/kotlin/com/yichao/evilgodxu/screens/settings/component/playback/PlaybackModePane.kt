package com.yichao.evilgodxu.screens.settings.component.playback

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.yichao.evilgodxu.feature.settings.R
import com.yichao.evilgodxu.core.components.R as ComponentsR
import com.yichao.evilgodxu.data.music.analysis.BatchTaskState
import com.yichao.evilgodxu.data.music.analysis.GainBatchState
import com.yichao.evilgodxu.screens.settings.component.SettingsScrollColumn
import com.yichao.evilgodxu.screens.settings.component.entry.SettingsActionRow
import com.yichao.evilgodxu.screens.settings.component.entry.SettingsSwitchRow
import com.yichao.evilgodxu.ui.component.section.GroupCard

/** 播放模式页：交互、曲库与输出三组开关 */
@Composable
internal fun PlaybackModePane(
    miniPlayerEnabled: Boolean,
    swipeToChangeTrack: Boolean,
    autoTransition: Boolean,
    scanVideos: Boolean,
    usbExclusiveOutput: Boolean,
    volumeGain: Boolean,
    gainBatch: GainBatchState,
    mixProfileBatch: BatchTaskState,
    innerPadding: PaddingValues,
    onMiniPlayerEnabledChange: (Boolean) -> Unit,
    onSwipeToChangeTrackChange: (Boolean) -> Unit,
    onAutoTransitionChange: (Boolean) -> Unit,
    onScanVideosChange: (Boolean) -> Unit,
    onUsbExclusiveOutputChange: (Boolean) -> Unit,
    onVolumeGainChange: (Boolean) -> Unit,
    onGainBatchClick: () -> Unit,
    onMixProfileBatchClick: () -> Unit,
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
                title = stringResource(R.string.settings_swipe_track_title),
                description = stringResource(R.string.settings_swipe_track_desc),
                checked = swipeToChangeTrack,
                onCheckedChange = onSwipeToChangeTrackChange,
            )
        }
        GroupCard(title = stringResource(R.string.settings_section_library)) {
            SettingsSwitchRow(
                title = stringResource(ComponentsR.string.audio_info_switch_scan),
                description = stringResource(R.string.settings_scan_videos_desc),
                checked = scanVideos,
                onCheckedChange = onScanVideosChange,
            )
        }
        GroupCard(title = stringResource(R.string.settings_section_output)) {
            SettingsSwitchRow(
                title = stringResource(R.string.settings_auto_mix_title),
                description = stringResource(R.string.settings_auto_mix_desc),
                checked = autoTransition,
                onCheckedChange = onAutoTransitionChange,
            )
            // 混音特征预分析：提前算好曲库节拍、调性与人声锚点，播放与排序直接复用
            SettingsActionRow(
                title = stringResource(R.string.settings_mix_profile_batch_title),
                description = if (mixProfileBatch.running) {
                    stringResource(
                        R.string.settings_mix_profile_batch_desc_running,
                        (mixProfileBatch.done + 1).coerceAtMost(mixProfileBatch.total),
                        mixProfileBatch.total,
                    )
                } else {
                    stringResource(R.string.settings_mix_profile_batch_desc)
                },
                onClick = onMixProfileBatchClick,
            )
            SettingsSwitchRow(
                title = stringResource(ComponentsR.string.settings_volume_gain_title),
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