package com.yichao.evilgodxu.feature.home.component.player.landscape

import androidx.compose.runtime.Immutable
import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.core.model.TrackSwitchKind

/** 横屏播放页的界面快照：左栏封面与 3D 轮播所需数据 */
@Immutable
internal data class LandscapePlayerUiState(
    // 展示曲目，用于封面切换动画
    val displayTrack: MusicTrack? = null,
    val displayTrackSwitchKind: TrackSwitchKind = TrackSwitchKind.Select,
    // 3D 轮播的数据源与起始位置
    val playlist: List<MusicTrack> = emptyList(),
    val currentIndex: Int = 0,
)
