package com.yichao.evilgodxu.feature.home.component.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.ui.ImmersiveBackdropState
import com.yichao.evilgodxu.core.ui.LocalImmersiveBackdrop
import com.yichao.evilgodxu.core.ui.LocalScreenActive
import com.yichao.evilgodxu.feature.home.component.SongImmersiveBackground
import com.yichao.evilgodxu.feature.home.component.panel.HomePanelState

// 共享骨架：沉浸背景 + 透明 Scaffold，不承载手势
@Composable
internal fun HomeShell(
    panelState: HomePanelState,
    modifier: Modifier = Modifier,
    // 上层另有自绘背景时置 true：本层背景被完全盖住，不必再推帧
    backgroundSuppressed: Boolean = false,
    playbackState: MusicPlaybackState,
    topBar: @Composable () -> Unit = {},
    content: @Composable BoxScope.(topInset: Dp) -> Unit,
) {
    val backdropViewModel = homeBackdropViewModel(playbackState = playbackState)
    val backdropState by backdropViewModel.uiState.collectAsStateWithLifecycle()
    Box(modifier = modifier.fillMaxSize()) {
        // 首页在场即代算背景帧，补后台时组合停摆，重复调用无副作用
        LaunchedEffect(Unit) { backdropViewModel.onStart() }
        // 弹窗复用本页正在渲染的背景帧
        val backdrop = remember { ImmersiveBackdropState() }
        // 搜索页与歌单页的内容透出背景，三页都推进相位
        // 只有整层自绘背景把本层完全盖住时才停摆
        val ownerActive = LocalScreenActive.current
        CompositionLocalProvider(LocalImmersiveBackdrop provides backdrop) {
            CompositionLocalProvider(
                LocalScreenActive provides (ownerActive && !backgroundSuppressed),
            ) {
                SongImmersiveBackground(
                    track = backdropState.displayTrack,
                    onBackgroundColor = { panelState.backgroundColor = it },
                    onExtractedColors = backdropViewModel::onExtractedColors,
                    backdrop = backdrop,
                )
            }
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                containerColor = Color.Transparent,
                topBar = topBar,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .consumeWindowInsets(innerPadding)
                        .clipToBounds(),
                ) {
                    content(innerPadding.calculateTopPadding())
                }
            }
        }
    }
}
