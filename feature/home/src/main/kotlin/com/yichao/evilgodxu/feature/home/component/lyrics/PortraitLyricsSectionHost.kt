package com.yichao.evilgodxu.feature.home.component.lyrics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.feature.home.LocalHomeDependencies
import com.yichao.evilgodxu.feature.home.compact.player.PortraitLyricsSection

// 竖屏歌词区接线：工厂在非组合上下文执行，依赖先取出
@Composable
internal fun PortraitLyricsSectionHost(
    // 授权状态，用于区分空态文案
    mediaAudioGranted: Boolean,
    onVerticalFling: ((next: Boolean) -> Unit)?,
    onLongPress: (Long) -> Unit,
    modifier: Modifier = Modifier,
    // 菜单须挂在本区域，Popup 以调用处为锚点
    menuContent: @Composable () -> Unit = {},
) {
    val playbackState = LocalHomeDependencies.current.playbackState
    val viewModel: LyricsViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                LyricsViewModel(PlaybackLyricsSource(playbackState))
            }
        },
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    PortraitLyricsSection(
        uiState = uiState,
        mediaAudioGranted = mediaAudioGranted,
        onVerticalFling = onVerticalFling,
        onLongPress = onLongPress,
        seedLyricPosition = viewModel::seedLyricPosition,
        livePositionMs = viewModel::displayLyricPositionMs,
        lyricPositionMs = viewModel::lyricPositionMs,
        onLyricPositionSampled = viewModel::onLyricPositionSampled,
        onRequestMetadata = viewModel::onRequestMetadata,
        onSeekToLyricTime = viewModel::onSeekToLyricTime,
        onAdjustLyricsOffset = viewModel::onAdjustLyricsOffset,
        modifier = modifier,
        menuContent = menuContent,
    )
}
