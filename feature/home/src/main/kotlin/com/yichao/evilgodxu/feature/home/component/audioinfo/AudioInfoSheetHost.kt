package com.yichao.evilgodxu.feature.home.component.audioinfo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.core.data.settings.PlaybackSettings
import com.yichao.evilgodxu.feature.home.LocalHomeDependencies

// 播放面板接线：工厂在非组合上下文执行，依赖先取出
@Composable
internal fun AudioInfoSheetHost(
    visible: Boolean,
    playbackSettings: PlaybackSettings,
    onUsbExclusiveChange: (Boolean) -> Unit,
    onScanVideosChange: (Boolean) -> Unit,
    onVolumeGainChange: (Boolean) -> Unit,
    onSwipeToChangeTrackChange: (Boolean) -> Unit,
    timerDialogVisible: Boolean,
    onTimerSwitchChange: (Boolean) -> Unit,
    onLandscapeModeChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val appContext = LocalContext.current.applicationContext
    val playbackState = LocalHomeDependencies.current.playbackState
    val viewModel: AudioInfoViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                AudioInfoViewModel(PlaybackAudioInfoSource(playbackState, appContext))
            }
        },
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    // 重新打开面板或独占刚接管后按当前链路重读刻度
    LaunchedEffect(visible, uiState.usbExclusiveClaimed) {
        if (visible) viewModel.refreshVolume()
    }
    AudioInfoSheet(
        visible = visible,
        uiState = uiState,
        playbackSettings = playbackSettings,
        onVolumeLevelChange = viewModel::onVolumeLevelChange,
        onUsbExclusiveChange = onUsbExclusiveChange,
        onScanVideosChange = onScanVideosChange,
        onVolumeGainChange = onVolumeGainChange,
        onSwipeToChangeTrackChange = onSwipeToChangeTrackChange,
        timerDialogVisible = timerDialogVisible,
        onTimerSwitchChange = onTimerSwitchChange,
        onLandscapeModeChange = onLandscapeModeChange,
        onDismiss = onDismiss,
    )
}
