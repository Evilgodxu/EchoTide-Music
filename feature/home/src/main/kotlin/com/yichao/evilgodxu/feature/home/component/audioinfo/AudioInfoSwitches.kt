package com.yichao.evilgodxu.feature.home.component.audioinfo

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.core.data.settings.PlaybackSettings
import com.yichao.evilgodxu.core.ui.AppSwitch
import com.yichao.evilgodxu.core.ui.R as UiR
import com.yichao.evilgodxu.core.ui.immersiveRaisedColor
import com.yichao.evilgodxu.core.ui.theme.AppAlpha
import com.yichao.evilgodxu.core.ui.theme.AppShape
import com.yichao.evilgodxu.core.ui.theme.AppSpacing
import com.yichao.evilgodxu.feature.home.R

// 快捷开关分页数：首页常用开关，次页显示与切歌开关
private const val SWITCH_PAGE_COUNT = 2
private val PAGE_DOT_SIZE = 5.dp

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

// 快捷开关：两列排布，整格可点；横向分页，次页放显示与切歌开关
@Composable
internal fun AudioInfoSwitchGrid(
    settings: PlaybackSettings,
    onUsbExclusiveChange: (Boolean) -> Unit,
    onScanVideosChange: (Boolean) -> Unit,
    onVolumeGainChange: (Boolean) -> Unit,
    onSwipeToChangeTrackChange: (Boolean) -> Unit,
    timerChecked: Boolean,
    onTimerChange: (Boolean) -> Unit,
    landscapeChecked: Boolean,
    onLandscapeChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val pagerState = rememberPagerState(pageCount = { SWITCH_PAGE_COUNT })
    // 首层高度作为分页下限，切到条目较少的一页时高度不塌陷
    var firstPageHeightPx by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AppSpacing.Gap),
    ) {
        HorizontalPager(
            state = pagerState,
            pageSpacing = AppSpacing.Gap,
            // 次页条目较少，顶对齐避免在首层高度下限内垂直居中悬浮
            verticalAlignment = Alignment.Top,
            modifier = if (firstPageHeightPx > 0) {
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = with(density) { firstPageHeightPx.toDp() })
            } else {
                Modifier.fillMaxWidth()
            },
        ) { page ->
            when (page) {
                0 -> Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .onSizeChanged { firstPageHeightPx = it.height },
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
                            label = stringResource(UiR.string.audio_info_switch_scan),
                            checked = settings.scanVideos,
                            onCheckedChange = onScanVideosChange,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.Gap)) {
                        AudioInfoSwitchTile(
                            label = stringResource(UiR.string.settings_volume_gain_title),
                            checked = settings.volumeGain,
                            onCheckedChange = onVolumeGainChange,
                            modifier = Modifier.weight(1f),
                        )
                        AudioInfoSwitchTile(
                            label = stringResource(R.string.music_panel_timer_title),
                            checked = timerChecked,
                            onCheckedChange = onTimerChange,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                else -> Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.Gap),
                ) {
                    AudioInfoSwitchTile(
                        label = stringResource(R.string.home_landscape_mode),
                        checked = landscapeChecked,
                        onCheckedChange = onLandscapeChange,
                        modifier = Modifier.weight(1f),
                    )
                    AudioInfoSwitchTile(
                        label = stringResource(R.string.audio_info_switch_swipe_track),
                        checked = settings.swipeToChangeTrack,
                        onCheckedChange = onSwipeToChangeTrackChange,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(SWITCH_PAGE_COUNT) { index ->
                val active = pagerState.currentPage == index
                Box(
                    modifier = Modifier
                        .size(PAGE_DOT_SIZE)
                        .clip(CircleShape)
                        .background(
                            if (active) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = AppAlpha.Disabled)
                            },
                        ),
                )
            }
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
