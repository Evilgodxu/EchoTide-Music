package com.yichao.evilgodxu.screens.home.component.playlist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yichao.evilgodxu.data.music.model.MusicTrack
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 自定义歌单页数据出口：曲目解析、增删、排序落盘与行内播放操作 */
internal interface PlaylistTracksSource {
    fun snapshot(): PlaylistTracksUiState

    fun observe(): Flow<PlaylistTracksUiState>

    suspend fun addTracks(ids: List<Long>)

    suspend fun removeTrack(trackId: Long)

    // 同步播放队列顺序（与当前过滤来源一致时）并持久化歌单曲序
    suspend fun reorder(ordered: List<MusicTrack>)

    // 设为当前过滤来源并从指定曲起播；null 从首曲起
    fun play(startTrack: MusicTrack?)

    fun togglePlayPause()

    fun toggleFavorite(trackId: Long)
}

/** 自定义歌单页状态持有者：源快照加弹窗交互态，行点击分流与增删排序走源 */
internal class PlaylistTracksViewModel(
    private val source: PlaylistTracksSource,
) : ViewModel() {

    // 纯界面交互态：加歌弹窗与移除确认框
    private data class LocalState(
        val pickerVisible: Boolean = false,
        val removeTarget: MusicTrack? = null,
    )

    private val local = MutableStateFlow(LocalState())

    val uiState: StateFlow<PlaylistTracksUiState> = combine(source.observe(), local) { state, local ->
        state.copy(pickerVisible = local.pickerVisible, removeTarget = local.removeTarget)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, source.snapshot())

    fun onAddSongsClick() {
        local.update { it.copy(pickerVisible = true) }
    }

    fun onPickerConfirm(ids: List<Long>) {
        local.update { it.copy(pickerVisible = false) }
        if (ids.isEmpty()) return
        viewModelScope.launch { source.addTracks(ids) }
    }

    fun onPickerDismiss() {
        local.update { it.copy(pickerVisible = false) }
    }

    fun onTrackLongClick(track: MusicTrack) {
        local.update { it.copy(removeTarget = track) }
    }

    fun onRemoveConfirm(track: MusicTrack) {
        local.update { it.copy(removeTarget = null) }
        viewModelScope.launch { source.removeTrack(track.id) }
    }

    fun onRemoveDismiss() {
        local.update { it.copy(removeTarget = null) }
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
        viewModelScope.launch { source.reorder(ordered) }
    }
}