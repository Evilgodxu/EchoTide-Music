package com.yichao.evilgodxu.screens.home.component.queue

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yichao.evilgodxu.data.playlist.Playlist
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 歌单归属弹窗数据出口：当前曲目在各自定义歌单中的归属，生产实现桥接歌单存储 */
internal interface TrackPlaylistSource {
    fun snapshot(): TrackPlaylistDialogUiState

    fun observe(): Flow<TrackPlaylistDialogUiState>

    // 勾选加入、取消移出，即时落盘
    suspend fun setMember(playlistId: Long, member: Boolean)
}

/** 歌单归属弹窗状态持有者：快照桥接 + 归属切换 */
internal class TrackPlaylistViewModel(
    private val source: TrackPlaylistSource,
) : ViewModel() {

    val uiState: StateFlow<TrackPlaylistDialogUiState> = source.observe()
        .stateIn(viewModelScope, SharingStarted.Eagerly, source.snapshot())

    // 行点击：已属于则移出，否则加入
    fun onMembershipClick(playlist: Playlist, isMember: Boolean) {
        viewModelScope.launch { source.setMember(playlist.id, !isMember) }
    }
}