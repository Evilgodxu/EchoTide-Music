package com.yichao.evilgodxu.screens.home.component.shell

import androidx.compose.runtime.Immutable
import com.yichao.evilgodxu.data.music.model.MusicTrack

/** 首页沉浸背景的界面快照：当前展示曲目（可被混音预览替换） */
@Immutable
internal data class HomeBackdropUiState(
    val displayTrack: MusicTrack? = null,
)