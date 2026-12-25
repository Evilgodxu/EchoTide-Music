package com.yichao.evilgodxu.screens.home.component.player

import androidx.compose.runtime.Immutable
import com.yichao.evilgodxu.data.music.model.PlayMode

/** 底部控制栏界面快照：播放模式、播放态与列表是否可用，按钮动作一律经回调下发 */
@Immutable
internal data class PlayerControlsUiState(
    val playMode: PlayMode = PlayMode.RepeatAll,
    val isPlaying: Boolean = false,
    // 播放列表非空才允许切歌与播放
    val hasPlaylist: Boolean = false,
)