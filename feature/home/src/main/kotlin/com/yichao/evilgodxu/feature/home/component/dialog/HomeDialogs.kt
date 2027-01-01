package com.yichao.evilgodxu.feature.home.component.dialog

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.feature.home.component.timer.homeTimerViewModel

// 首页跨形态对话框：定时关闭
@Composable
internal fun HomeDialogs(playbackState: MusicPlaybackState) {
    val viewModel = homeTimerViewModel(playbackState = playbackState)
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    TimerDialog(
        visible = uiState.dialogVisible,
        minutes = uiState.minutes,
        onMinutesChange = viewModel::onMinutesChange,
        onConfirm = viewModel::onConfirm,
        onCancel = viewModel::onDialogDismiss,
    )
}
