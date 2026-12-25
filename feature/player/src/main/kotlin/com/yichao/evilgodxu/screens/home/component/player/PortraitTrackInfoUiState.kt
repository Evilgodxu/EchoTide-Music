package com.yichao.evilgodxu.screens.home.component.player

import androidx.compose.runtime.Immutable
import com.yichao.evilgodxu.data.music.model.MusicTrack

/** 竖屏歌曲信息区的界面快照：展示曲目、长按菜单与重命名表单 */
@Immutable
internal data class PortraitTrackInfoUiState(
    // 展示曲目可被混音预览替换，用于标题与艺术家显示
    val displayTrack: MusicTrack? = null,
    // 当前曲目，长按菜单与重命名以其为准
    val currentTrack: MusicTrack? = null,
    val menuVisible: Boolean = false,
    val menuText: String = "",
    val menuIsTitle: Boolean = true,
    val renameVisible: Boolean = false,
    val renameIsTitle: Boolean = true,
    val renameInitialValue: String = "",
)