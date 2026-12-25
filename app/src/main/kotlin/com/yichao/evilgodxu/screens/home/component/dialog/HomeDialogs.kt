package com.yichao.evilgodxu.screens.home.component.dialog

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yichao.evilgodxu.screens.home.component.timer.homeTimerViewModel
import com.yichao.evilgodxu.ui.component.dialog.TimerDialog

// 首页跨形态对话框：定时关闭
@Composable
internal fun HomeDialogs() {
    val viewModel = homeTimerViewModel()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    TimerDialog(
        visible = uiState.dialogVisible,
        minutes = uiState.minutes,
        onMinutesChange = viewModel::onMinutesChange,
        onConfirm = viewModel::onConfirm,
        onCancel = viewModel::onDialogDismiss,
    )
}