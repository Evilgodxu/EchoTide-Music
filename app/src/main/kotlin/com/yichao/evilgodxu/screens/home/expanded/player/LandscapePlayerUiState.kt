package com.yichao.evilgodxu.screens.home.expanded.player

import androidx.compose.runtime.Immutable
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.playback.TrackSwitchKind

/** 横屏播放页的界面快照：左栏封面与 3D 轮播所需数据 */
@Immutable
internal data class LandscapePlayerUiState(
    // 展示曲目可被混音预览替换
    val displayTrack: MusicTrack? = null,
    val displayTrackSwitchKind: TrackSwitchKind = TrackSwitchKind.Select,
    // 3D 轮播的数据源与起始位置
    val playlist: List<MusicTrack> = emptyList(),
    val currentIndex: Int = 0,
)