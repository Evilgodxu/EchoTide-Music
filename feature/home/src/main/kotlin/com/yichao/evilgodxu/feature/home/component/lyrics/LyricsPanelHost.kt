package com.yichao.evilgodxu.feature.home.component.lyrics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.core.data.settings.LyricAlignment
import com.yichao.evilgodxu.core.data.settings.LyricLayoutDefaults
import com.yichao.evilgodxu.feature.home.LocalHomeDependencies
import com.yichao.evilgodxu.feature.home.component.player.DEFAULT_VISIBLE_LINES
import com.yichao.evilgodxu.feature.home.component.player.LyricsPanel

// 横屏等直接使用歌词面板的场景：唯一接线处，工厂在非组合上下文执行，依赖先取出
@Composable
internal fun LyricsPanelHost(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    fontSize: TextUnit = 12.sp,
    contentColor: Color? = null,
    visibleLines: Int = DEFAULT_VISIBLE_LINES,
    lineSpacing: Dp = LyricLayoutDefaults.LINE_SPACING_DEFAULT_DP.dp,
    alignment: LyricAlignment = LyricAlignment.CENTER,
    fadeLines: Float = LyricLayoutDefaults.FADE_LINES_DEFAULT,
    fadeInsetLines: Float = LyricLayoutDefaults.FADE_INSET_LINES_DEFAULT,
    onVerticalFling: ((next: Boolean) -> Unit)? = null,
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
    LyricsPanel(
        trackId = uiState.displayTrackId,
        lines = uiState.lines,
        lyricCachePath = uiState.lyricCachePath,
        lyricFailed = uiState.lyricFailed,
        isPlaying = uiState.isPlaying,
        seedLyricPosition = viewModel::seedLyricPosition,
        livePositionMs = viewModel::displayLyricPositionMs,
        onLyricPositionSampled = viewModel::onLyricPositionSampled,
        onRequestMetadata = viewModel::onRequestMetadata,
        onSeekToLyricTime = viewModel::onSeekToLyricTime,
        modifier = modifier,
        onClick = onClick,
        onLongClick = onLongClick,
        fontSize = fontSize,
        contentColor = contentColor,
        visibleLines = visibleLines,
        lineSpacing = lineSpacing,
        alignment = alignment,
        fadeLines = fadeLines,
        fadeInsetLines = fadeInsetLines,
        onVerticalFling = onVerticalFling,
    )
}
