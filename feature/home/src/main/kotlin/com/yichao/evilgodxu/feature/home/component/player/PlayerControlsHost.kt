package com.yichao.evilgodxu.feature.home.component.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.feature.home.LocalHomeDependencies

// 底部控制栏接线：工厂在非组合上下文执行，依赖先取出
@Composable
internal fun PlayerControlsHost(
    // 音量手势状态由宿主持有，浮层画在播放器左侧
    volumeSwipe: VolumeSwipeState,
    // 模式展开态；展开时中间按钮换成模式选项
    modeSelectorExpanded: Boolean,
    onModeSelectorExpandedChange: (Boolean) -> Unit,
    onPlaylistClick: () -> Unit,
    onPlaylistLongClick: () -> Unit = {},
    // 上滑唤出播放面板；null 时只响应点击与横向音量
    onPlayPauseSwipeUp: (() -> Unit)? = null,
    // 上滑打开播放列表；null 时只响应点击
    onPlaylistSwipeUp: (() -> Unit)? = null,
    // 音量调节中，宿主据此暂停自动收起
    onVolumeAdjustingChange: (Boolean) -> Unit = {},
) {
    val playbackState = LocalHomeDependencies.current.playbackState
    val context = LocalContext.current
    val viewModel: PlayerControlsViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                PlayerControlsViewModel(PlaybackPlayerControlsSource(playbackState, context))
            }
        },
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    PlayerControls(
        uiState = uiState,
        volumeSwipe = volumeSwipe,
        modeSelectorExpanded = modeSelectorExpanded,
        onModeSelectorExpandedChange = onModeSelectorExpandedChange,
        onPlayPauseClick = viewModel::onPlayPauseClick,
        onPreviousClick = viewModel::onPreviousClick,
        onNextClick = viewModel::onNextClick,
        onPlayModeSelect = viewModel::onPlayModeSelect,
        onPlaylistClick = onPlaylistClick,
        onPlaylistLongClick = onPlaylistLongClick,
        onPlayPauseSwipeUp = onPlayPauseSwipeUp,
        onPlaylistSwipeUp = onPlaylistSwipeUp,
        onVolumeAdjustingChange = onVolumeAdjustingChange,
    )
}
