package com.yichao.evilgodxu.floatingwindow.miniplayer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yichao.evilgodxu.R
import com.yichao.evilgodxu.core.data.repository.SettingsRepository
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.settings.ThemeMode
import com.yichao.evilgodxu.core.ui.AppIcons
import com.yichao.evilgodxu.core.ui.DiscArt
import com.yichao.evilgodxu.core.ui.theme.DarkColorScheme
import com.yichao.evilgodxu.core.ui.theme.LightColorScheme
import com.yichao.evilgodxu.floatingwindow.HorizontalEdge

@Composable
internal fun MiniPlayerOverlay(
    settingsRepository: SettingsRepository,
    playbackState: MusicPlaybackState,
    barHeightPx: Int,
    contentWidthPx: Int,
    playlistExpanded: Boolean,
    expansionUp: Boolean,
    dockedEdge: HorizontalEdge?,
    isDragging: Boolean,
    onTogglePlaylist: () -> Unit,
    onOpenApp: () -> Unit,
    onDismissRequest: () -> Unit,
    onDockToEdge: () -> Unit,
    onRestoreFromDock: () -> Unit,
    onDragStart: () -> Unit,
    onDragMove: () -> Unit,
    onDragEnd: () -> Unit,
) {
    val density = LocalDensity.current
    val barHeight = with(density) { barHeightPx.toDp() }
    val contentWidth = with(density) { contentWidthPx.toDp() }

    // 跟随应用主题：设置项优先，其次系统深色模式
    val settings by settingsRepository.settings.collectAsStateWithLifecycle(initialValue = null)
    val isSystemDark = isSystemInDarkTheme()
    val isDarkTheme = when (settings?.themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        else -> isSystemDark
    }
    val colorScheme = if (isDarkTheme) DarkColorScheme else LightColorScheme
    val cardBackground = Color(if (isDarkTheme) 0xFF161B22 else 0xFFF5F5F7)
        .copy(alpha = if (isDarkTheme) 0.55f else 0.60f)
    val containerShape = if (dockedEdge != null) CircleShape else RoundedCornerShape(16.dp)

    MaterialTheme(colorScheme = colorScheme) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopStart) {
            // 条身固定在窗口内容原点，位置移动只走 WindowManager 窗口坐标
            Column(
                modifier = Modifier
                    .width(contentWidth)
                    .fillMaxHeight()
                    .clip(containerShape)
                    .background(cardBackground)
                    .then(
                        if (isDragging) {
                            Modifier.border(
                                BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.8f)),
                                containerShape,
                            )
                        } else {
                            Modifier
                        },
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { /* 消费窗口内空白处点击 */ },
                    ),
                verticalArrangement = Arrangement.Top,
            ) {
                if (dockedEdge != null) {
                    MiniPlayerDockHandle(
                        rawPlaybackState = playbackState,
                        edge = dockedEdge,
                        onRestore = onRestoreFromDock,
                        onDragStart = onDragStart,
                        onDragMove = onDragMove,
                        onDragEnd = onDragEnd,
                    )
                } else {
                    if (playlistExpanded && expansionUp) {
                        MiniPlayerPlaylist(
                            rawPlaybackState = playbackState,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        )
                    }
                    MiniPlayerBar(
                        rawPlaybackState = playbackState,
                        barHeight = barHeight,
                        playlistExpanded = playlistExpanded,
                        onTogglePlaylist = onTogglePlaylist,
                        onOpenApp = onOpenApp,
                        onDismissRequest = onDismissRequest,
                        onDockToEdge = onDockToEdge,
                        onDragStart = onDragStart,
                        onDragMove = onDragMove,
                        onDragEnd = onDragEnd,
                    )
                    if (playlistExpanded && !expansionUp) {
                        MiniPlayerPlaylist(
                            rawPlaybackState = playbackState,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MiniPlayerDockHandle(
    rawPlaybackState: MusicPlaybackState,
    edge: HorizontalEdge,
    onRestore: () -> Unit,
    onDragStart: () -> Unit,
    onDragMove: () -> Unit,
    onDragEnd: () -> Unit,
) {
    // 播放状态改由修订流通知：收集修订号作为重组依据，字段照旧直接读当前值
    val playbackRevision by rawPlaybackState.stateFlow.collectAsState()
    val playbackState = remember(rawPlaybackState, playbackRevision) { rawPlaybackState }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = { onDragStart() },
                    onDragEnd = onDragEnd,
                    onDragCancel = onDragEnd,
                    onVerticalDrag = { change, _ ->
                        change.consume()
                        onDragMove()
                    },
                )
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onRestore,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            DiscArt(
                track = playbackState.currentTrack,
                isPlaying = playbackState.isPlaying,
                discSize = 20.dp,
            )
            Icon(
                imageVector = if (edge == HorizontalEdge.LEFT) {
                    AppIcons.ArrowForward
                } else {
                    AppIcons.ArrowBack
                },
                contentDescription = stringResource(R.string.mini_player_restore),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(12.dp),
            )
        }
    }
}
