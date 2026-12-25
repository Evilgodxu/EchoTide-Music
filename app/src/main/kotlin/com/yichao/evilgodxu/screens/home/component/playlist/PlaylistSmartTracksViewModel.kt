package com.yichao.evilgodxu.screens.home.component.playlist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.playlist.SmartPlaylistType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 系统歌单曲目页数据出口：曲目解析、收藏排序落盘、常听移除与行内播放操作 */
internal interface PlaylistSmartTracksSource {
    fun snapshot(): PlaylistSmartTracksUiState

    fun observe(): Flow<PlaylistSmartTracksUiState>

    // 收藏可拖拽并落盘；常听跟随时间线，不可拖拽
    suspend fun reorder(ordered: List<MusicTrack>)

    // 常听歌单长按移除该曲目
    fun removeFromRecent(trackId: Long)

    // 设为当前过滤来源并从指定曲起播；null 从首曲起
    fun play(startTrack: MusicTrack?)

    fun togglePlayPause()

    fun toggleFavorite(trackId: Long)
}

/** 系统歌单曲目页状态持有者：只有常听移除确认框是交互态，其余走源 */
internal class PlaylistSmartTracksViewModel(
    private val source: PlaylistSmartTracksSource,
) : ViewModel() {

    private val removeTarget = MutableStateFlow<MusicTrack?>(null)

    val uiState: StateFlow<PlaylistSmartTracksUiState> = combine(source.observe(), removeTarget) { state, target ->
        state.copy(removeTarget = target)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, source.snapshot())

    // 只有常听歌单长按才弹移除确认，收藏长按不响应
    fun onTrackLongClick(track: MusicTrack) {
        if (source.snapshot().type == SmartPlaylistType.RECENT) removeTarget.value = track
    }

    fun onRemoveConfirm(track: MusicTrack) {
        removeTarget.value = null
        source.removeFromRecent(track.id)
    }

    fun onRemoveDismiss() {
        removeTarget.value = null
    }

    fun onPlayAll() {
        source.play(null)
    }

    // 当前曲目切播放暂停，其它曲目设为过滤来源并从该曲起播
    fun onTrackClick(track: MusicTrack) {
        if (track.id == source.snapshot().trackList.activeTrackId) {
            source.togglePlayPause()
        } else {
            source.play(track)
        }
    }

    fun onFavoriteClick(trackId: Long) {
        source.toggleFavorite(trackId)
    }

    fun onReorder(ordered: List<MusicTrack>) {
        if (source.snapshot().type != SmartPlaylistType.FAVORITE) return
        viewModelScope.launch { source.reorder(ordered) }
    }
}