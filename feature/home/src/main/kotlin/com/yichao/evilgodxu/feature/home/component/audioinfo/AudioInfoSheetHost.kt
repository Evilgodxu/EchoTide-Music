package com.yichao.evilgodxu.feature.home.component.audioinfo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.settings.PlaybackSettings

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
    playbackState: MusicPlaybackState,
    onTimerSwitchChange: (Boolean) -> Unit,
    onLandscapeModeChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val appContext = LocalContext.current.applicationContext
    val viewModel: AudioInfoViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                AudioInfoViewModel(PlaybackAudioInfoSource(playbackState, appContext))
            }
        },
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    // 面板显隐驱动音量刻度读取与外部变化订阅，离场时停止监听
    DisposableEffect(visible) {
        viewModel.onPanelVisibleChanged(visible)
        onDispose { viewModel.onPanelVisibleChanged(false) }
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
