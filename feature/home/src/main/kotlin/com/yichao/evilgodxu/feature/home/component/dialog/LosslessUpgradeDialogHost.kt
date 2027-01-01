package com.yichao.evilgodxu.feature.home.component.dialog

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.proxy.ProxySourceStore

// 无损升级对话框接线：工厂在非组合上下文执行，依赖先取出
@Composable
internal fun LosslessUpgradeDialogHost(
    visible: Boolean,
    playbackState: MusicPlaybackState,
    proxySourceStore: ProxySourceStore,
    onDismiss: () -> Unit,
) {
    val appContext = LocalContext.current.applicationContext
    val viewModel: LosslessUpgradeViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                LosslessUpgradeViewModel(PlaybackLosslessUpgradeSource(playbackState, appContext))
            }
        },
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    // 打开且曲目/来源变化时自动搜索；关闭即取消在途搜索
    LaunchedEffect(visible, uiState.trackId, uiState.source) {
        viewModel.onSearchTriggered(visible && uiState.trackId != null)
    }
    // 升级成功或用户关闭：ViewModel 发出一次性请求，向上层收掉对话框
    LaunchedEffect(uiState.dismissRequested) {
        if (uiState.dismissRequested) {
            viewModel.onDismissHandled()
            onDismiss()
        }
    }
    LosslessUpgradeDialog(
        visible = visible,
        uiState = uiState,
        onSourceSelect = viewModel::onSourceSelect,
        onRefresh = viewModel::onRefresh,
        onCandidateSelect = viewModel::onCandidateSelect,
        onConfirm = viewModel::onConfirm,
        onDismiss = viewModel::onDismissRequest,
        proxySourceStore = proxySourceStore,
    )
}
