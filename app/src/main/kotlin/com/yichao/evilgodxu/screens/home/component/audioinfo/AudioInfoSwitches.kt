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
import com.yichao.evilgodxu.R
import com.yichao.evilgodxu.data.settings.PlaybackSettings
import com.yichao.evilgodxu.theme.AppShape
import com.yichao.evilgodxu.theme.AppSpacing
import com.yichao.evilgodxu.ui.component.AppSwitch

// 快捷开关：两列四格，整格可点
@Composable
internal fun AudioInfoSwitchGrid(
    settings: PlaybackSettings,
    onUsbExclusiveChange: (Boolean) -> Unit,
    onScanVideosChange: (Boolean) -> Unit,
    onVolumeGainChange: (Boolean) -> Unit,
    onSwipeToChangeTrackChange: (Boolean) -> Unit,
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
                label = stringResource(R.string.audio_info_switch_scan),
                checked = settings.scanVideos,
                onCheckedChange = onScanVideosChange,
                modifier = Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.Gap)) {
            AudioInfoSwitchTile(
                label = stringResource(R.string.settings_volume_gain_title),
                checked = settings.volumeGain,
                onCheckedChange = onVolumeGainChange,
                modifier = Modifier.weight(1f),
            )
            AudioInfoSwitchTile(
                label = stringResource(R.string.settings_swipe_track_title),
                checked = settings.swipeToChangeTrack,
                onCheckedChange = onSwipeToChangeTrackChange,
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
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, AppShape.Option)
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
        )
    }
}
