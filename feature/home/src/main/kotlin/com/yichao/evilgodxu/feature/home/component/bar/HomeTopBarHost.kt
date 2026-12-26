package com.yichao.evilgodxu.feature.home.component.bar

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.feature.home.LocalHomeDependencies
import com.yichao.evilgodxu.feature.home.component.player.MarqueeInfoLine

// 标题栏接线：曲目信息与收藏态取自 ViewModel；工厂在非组合上下文执行，依赖先取出
@Composable
internal fun HomeTopBarHost(
    timerRemainingMinutes: Int,
    onShowTimer: () -> Unit,
    onStopTimer: () -> Unit,
    onToggleLandscape: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    // 收起动画期间置 false，避免误触
    interactive: Boolean = true,
    windowInsets: WindowInsets = TopAppBarDefaults.windowInsets,
) {
    val playbackState = LocalHomeDependencies.current.playbackState
    val viewModel: HomeTopBarViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                HomeTopBarViewModel(PlaybackHomeTopBarSource(playbackState))
            }
        },
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    HomeTopBar(
        timerRemainingMinutes = timerRemainingMinutes,
        onShowTimer = onShowTimer,
        onStopTimer = onStopTimer,
        isLiked = uiState.isLiked,
        favoriteEnabled = uiState.favoriteEnabled,
        onToggleFavorite = viewModel::onToggleFavorite,
        onToggleLandscape = onToggleLandscape,
        onOpenSettings = onOpenSettings,
        modifier = modifier,
        interactive = interactive,
        windowInsets = windowInsets,
        // 曲名与艺术家居中，随标题栏显隐；无曲目时不占位
        centerContent = uiState.title?.let { title ->
            {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    MarqueeInfoLine(
                        text = title,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(2.dp))
                    MarqueeInfoLine(
                        text = uiState.artist,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White.copy(alpha = 0.72f),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
    )
}
