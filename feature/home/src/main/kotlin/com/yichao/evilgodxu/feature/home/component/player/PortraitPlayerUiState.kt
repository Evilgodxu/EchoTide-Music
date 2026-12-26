package com.yichao.evilgodxu.feature.home.component.player

import androidx.compose.runtime.Immutable

/** 竖屏播放页状态快照：歌词长按菜单与本地歌词导入 */
@Immutable
internal data class PortraitPlayerUiState(
    // 当前曲目 id；长按菜单与本地歌词导入都以它为目标
    val currentTrackId: Long? = null,
    val lyricsMenuVisible: Boolean = false,
    // 本地歌词导入失败横幅
    val lyricsImportFailed: Boolean = false,
)
