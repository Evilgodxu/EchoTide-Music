package com.yichao.evilgodxu.feature.home.component.progress

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.feature.home.component.player.TrackFormatInfoSection

// 音频信息条接线（横屏播放器等直接展示它的场景）：工厂在非组合上下文执行，依赖先取出
@Composable
internal fun TrackFormatInfoSectionHost(
    onRequestLosslessUpgrade: () -> Unit,
    modifier: Modifier = Modifier,
    contentColor: Color? = null,
    playbackState: MusicPlaybackState,
) {
    val viewModel: ProgressViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                ProgressViewModel(PlaybackProgressSource(playbackState))
            }
        },
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    // 点击可升级的格式条：ViewModel 发出一次性请求，向上层打开无损升级对话框
    LaunchedEffect(uiState.losslessUpgradeRequested) {
        if (uiState.losslessUpgradeRequested) {
            viewModel.onLosslessUpgradeHandled()
            onRequestLosslessUpgrade()
        }
    }
    TrackFormatInfoSection(
        format = uiState.format,
        outputDevice = uiState.outputDevice,
        formatTask = uiState.formatTask,
        upgradeFailed = uiState.losslessUpgradeFailed,
        modifier = modifier,
        contentColor = contentColor,
        onClick = viewModel::onFormatClick,
    )
}
