package com.yichao.evilgodxu.screens.home.component.lyrics

import androidx.compose.runtime.Immutable
import com.yichao.evilgodxu.data.music.model.LyricLine

/** 歌词区界面快照：面板渲染与竖屏歌词区空态、微调按钮共用一份数据出口 */
@Immutable
internal data class LyricsUiState(
    // 展示曲目（混音预览优先于当前曲）标识
    val displayTrackId: Long? = null,
    // 有无展示曲目；无曲目时竖屏歌词区显示空态提示
    val hasDisplayTrack: Boolean = false,
    val lines: List<LyricLine> = emptyList(),
    val lyricCachePath: String? = null,
    // 在线歌词已尝试且失败，避免重复请求
    val lyricFailed: Boolean = false,
    val isPlaying: Boolean = false,
    // 曲库扫描中，空态文案据此区分
    val isScanning: Boolean = false,
    // 当前真实曲目标识；为空时长按歌词不弹菜单
    val currentTrackId: Long? = null,
    // 当前曲目已有歌词，才显示微调按钮
    val canTuneLyrics: Boolean = false,
)