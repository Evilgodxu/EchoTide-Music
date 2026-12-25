package com.yichao.evilgodxu.screens.home.component.audioinfo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.LocalApplication
import com.yichao.evilgodxu.LocalPlaybackState
import com.yichao.evilgodxu.data.settings.PlaybackSettings

// 播放面板接线：工厂在非组合上下文执行，依赖先取出
@Composable
internal fun AudioInfoSheetHost(
    visible: Boolean,
    playbackSettings: PlaybackSettings,
    onUsbExclusiveChange: (Boolean) -> Unit,
    onScanVideosChange: (Boolean) -> Unit,
    onVolumeGainChange: (Boolean) -> Unit,
    onAutoTransitionChange: (Boolean) -> Unit,
    timerDialogVisible: Boolean,
    onTimerSwitchChange: (Boolean) -> Unit,
    onLandscapeModeChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val application = LocalApplication.current
    val playbackState = LocalPlaybackState.current
    val viewModel: AudioInfoViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                AudioInfoViewModel(PlaybackAudioInfoSource(playbackState, application))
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
        onAutoTransitionChange = onAutoTransitionChange,
        timerDialogVisible = timerDialogVisible,
        onTimerSwitchChange = onTimerSwitchChange,
        onLandscapeModeChange = onLandscapeModeChange,
        onDismiss = onDismiss,
    )
}