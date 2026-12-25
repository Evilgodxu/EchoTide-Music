package com.yichao.evilgodxu.screens.home.component.audioinfo

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.core.components.R as ComponentsR
import com.yichao.evilgodxu.feature.player.R
import com.yichao.evilgodxu.data.settings.PlaybackSettings
import com.yichao.evilgodxu.theme.AppAlpha
import com.yichao.evilgodxu.theme.AppShape
import com.yichao.evilgodxu.theme.AppSpacing
import com.yichao.evilgodxu.ui.common.AppSwitch
import com.yichao.evilgodxu.ui.common.immersiveRaisedColor
// 定时关闭开关的一次切换效果：开启弹配置对话框，关闭直接重置倒计时并收起对话框
internal data class TimerSwitchEffect(
    val showDialog: Boolean,
    val stopTimer: Boolean,
)

// 倒计时进行中或正在配置对话框，开关均呈开启态（取消配置后自然回落到关闭）
internal fun timerSwitchChecked(timerRemainingMinutes: Int, dialogVisible: Boolean): Boolean =
    timerRemainingMinutes > 0 || dialogVisible

internal fun timerSwitchEffect(enabled: Boolean): TimerSwitchEffect =
    if (enabled) {
        TimerSwitchEffect(showDialog = true, stopTimer = false)
    } else {
        TimerSwitchEffect(showDialog = false, stopTimer = true)
    }

// 快捷开关：两列排布，整格可点
@Composable
internal fun AudioInfoSwitchGrid(
    settings: PlaybackSettings,
    onUsbExclusiveChange: (Boolean) -> Unit,
    onScanVideosChange: (Boolean) -> Unit,
    onVolumeGainChange: (Boolean) -> Unit,
    onAutoTransitionChange: (Boolean) -> Unit,
    timerChecked: Boolean,
    onTimerChange: (Boolean) -> Unit,
    landscapeChecked: Boolean,
    onLandscapeChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.Gap),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.Gap)) {
            AudioInfoSwitchTile(
                label = stringResource(R.string.audio_info_switch_exclusive),
                checked = settings.usbExclusiveOutput,
                onCheckedChange = onUsbExclusiveChange,
                modifier = Modifier.weight(1f),
            )
            AudioInfoSwitchTile(
                label = stringResource(ComponentsR.string.audio_info_switch_scan),
                checked = settings.scanVideos,
                onCheckedChange = onScanVideosChange,
                modifier = Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.Gap)) {
            AudioInfoSwitchTile(
                label = stringResource(ComponentsR.string.settings_volume_gain_title),
                checked = settings.volumeGain,
                onCheckedChange = onVolumeGainChange,
                modifier = Modifier.weight(1f),
            )
            AudioInfoSwitchTile(
                label = stringResource(R.string.audio_info_switch_auto_transition),
                checked = settings.autoTransition,
                onCheckedChange = onAutoTransitionChange,
                modifier = Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.Gap)) {
            AudioInfoSwitchTile(
                label = stringResource(R.string.music_panel_timer_title),
                checked = timerChecked,
                onCheckedChange = onTimerChange,
                modifier = Modifier.weight(1f),
            )
            AudioInfoSwitchTile(
                label = stringResource(R.string.home_landscape_mode),
                checked = landscapeChecked,
                onCheckedChange = onLandscapeChange,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun AudioInfoSwitchTile(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(AppShape.Option)
            .background(immersiveRaisedColor(), AppShape.Option)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(4.dp))
        AppSwitch(
            checked = checked,
            onCheckedChange = null,
            uncheckedTrackColor = MaterialTheme.colorScheme.primary.copy(alpha = AppAlpha.SwitchUncheckedTrack),
            uncheckedThumbColor = MaterialTheme.colorScheme.primary.copy(alpha = AppAlpha.SwitchUncheckedThumb),
        )
    }
}
