package com.yichao.evilgodxu.floatingwindow.miniplayer

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yichao.evilgodxu.data.music.playback.MusicPlaybackState
import com.yichao.evilgodxu.data.settings.ThemeMode
import com.yichao.evilgodxu.syncplayback.SyncPlaybackController
import com.yichao.evilgodxu.LocalSettingsRepository
import com.yichao.evilgodxu.theme.DarkColorScheme
import com.yichao.evilgodxu.theme.LightColorScheme

@Composable
internal fun MiniPlayerOverlay(
    playbackState: MusicPlaybackState,
    syncController: SyncPlaybackController,
    barHeightPx: Int,
    barWidthPx: Int,
    playlistExpanded: Boolean,
    onTogglePlaylist: () -> Unit,
    onOpenApp: () -> Unit,
    onSwipeDismiss: () -> Unit,
) {
    val density = LocalDensity.current
    val barHeight = with(density) { barHeightPx.toDp() }
    val barWidth = with(density) { barWidthPx.toDp() }
    val syncState by syncController.uiState.collectAsStateWithLifecycle()

    // 拖动时跟随手指，抬手回弹
    var swipeOffset by remember { mutableFloatStateOf(0f) }
    val swipeTranslate by animateFloatAsState(
        targetValue = swipeOffset,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "mini_player_swipe_offset"
    )

    // 跟随应用主题：设置项优先，其次系统深色模式
    val settings by LocalSettingsRepository.current.settings.collectAsStateWithLifecycle(initialValue = null)
    val isSystemDark = isSystemInDarkTheme()
    val isDarkTheme = when (settings?.themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        else -> isSystemDark
    }
    val colorScheme = if (isDarkTheme) DarkColorScheme else LightColorScheme
    val cardBackground = Color(if (isDarkTheme) 0xFF161B22 else 0xFFF5F5F7)
        .copy(alpha = if (isDarkTheme) 0.55f else 0.60f)

    MaterialTheme(colorScheme = colorScheme) {
        // 内容铺满窗口；紧凑条在顶，列表占据其余高度
        Column(
            modifier = Modifier
                .width(barWidth)
                .fillMaxHeight()
                .graphicsLayer { translationX = swipeTranslate }
                // 圆角 16dp，展开后呈圆角面板
                .background(cardBackground, RoundedCornerShape(16.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { /* 阻止点击穿透到状态栏区域 */ }
                )
        ) {
            MiniPlayerBar(
                playbackState = playbackState,
                barHeight = barHeight,
                playlistExpanded = playlistExpanded,
                syncState = syncState,
                onTogglePlaylist = onTogglePlaylist,
                onSyncClick = syncController::onSyncButtonClick,
                onExternalTogglePlayPause = syncController::toggleExternalPlayPause,
                onExternalSkipPrevious = syncController::skipExternalPrevious,
                onExternalSkipNext = syncController::skipExternalNext,
                onOpenApp = onOpenApp,
                swipeTrackThreshold = barWidthPx / 2f,
                onSwipeOffsetChange = { swipeOffset = it },
                onSwipeCancel = { swipeOffset = 0f },
                onSwipeDown = onSwipeDismiss,
            )
            if (playlistExpanded && !syncState.enabled) {
                MiniPlayerPlaylist(
                    playbackState = playbackState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                )
            }
        }
    }
}