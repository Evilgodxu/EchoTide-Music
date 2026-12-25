package com.yichao.evilgodxu.screens.home.component.cover

import androidx.compose.runtime.Immutable
import com.yichao.evilgodxu.data.music.model.MusicSearchSource
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.data.music.model.RecentCover
import com.yichao.evilgodxu.data.music.playback.TrackSwitchKind

// 保存封面到相册的成功提示，界面消费后清空
internal enum class CoverSaveToast { Saved, NoEmbeddedCover }

/** 竖屏封面区的界面快照：展示曲目、长按菜单与三个封面对话框 */
@Immutable
internal data class PortraitCoverUiState(
    // 展示曲目可被混音预览替换，与 currentTrack 分开
    val displayTrack: MusicTrack? = null,
    val displayTrackSwitchKind: TrackSwitchKind = TrackSwitchKind.Select,
    // 当前曲目，各对话框的操作对象
    val currentTrack: MusicTrack? = null,
    val menuVisible: Boolean = false,
    val refreshVisible: Boolean = false,
    val localVisible: Boolean = false,
    val replaceVisible: Boolean = false,
    // 在线封面候选
    val source: MusicSearchSource = MusicSearchSource.NETEASE,
    val searching: Boolean = false,
    val candidates: List<NeteaseSongSearchResult> = emptyList(),
    val selectedCandidate: NeteaseSongSearchResult? = null,
    // 本地相册候选
    val localCandidates: List<RecentCover> = emptyList(),
    val selectedLocalCover: RecentCover? = null,
    val saving: Boolean = false,
    // 保存失败横幅
    val saveFailed: Boolean = false,
    val toast: CoverSaveToast? = null,
)