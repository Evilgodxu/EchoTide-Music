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
import kotlinx.coroutines.launch

/** 专辑页数据出口：曲目解析与显示曲目、拖拽写档、行内播放操作、专辑名改写的内存更新与写文件 */
internal interface AlbumPlaylistSource {
    fun snapshot(): AlbumPlaylistUiState

    fun observe(): Flow<AlbumPlaylistUiState>

    // 设为当前过滤来源并从指定曲起播；null 从首曲起
    fun play(startTrack: MusicTrack?)

    fun togglePlayPause()

    fun toggleFavorite(trackId: Long)

    // 同步播放队列顺序（与当前过滤来源一致时）并持久化专辑页曲序
    suspend fun reorder(ordered: List<MusicTrack>)

    // 先改内存态，界面立即刷新
    fun applyAlbumName(track: MusicTrack, albumName: String)

    // 再把专辑名写回音频文件标签
    suspend fun writeAlbumTag(track: MusicTrack, albumName: String)
}

/** 专辑页状态持有者：源快照加「编辑专辑名」弹窗目标，确认时先改内存再写文件 */
internal class AlbumPlaylistViewModel(
    private val source: AlbumPlaylistSource,
) : ViewModel() {

    private val editAlbumTrack = MutableStateFlow<MusicTrack?>(null)

    val uiState: StateFlow<AlbumPlaylistUiState> = combine(source.observe(), editAlbumTrack) { state, target ->
        state.copy(editAlbumTrack = target)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, source.snapshot())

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

    // 长按歌曲（权限已在界面侧确认）后弹出编辑框
    fun onEditAlbumRequest(track: MusicTrack) {
        editAlbumTrack.value = track
    }

    fun onEditAlbumConfirm(track: MusicTrack, albumName: String) {
        editAlbumTrack.value = null
        source.applyAlbumName(track, albumName)
        viewModelScope.launch { source.writeAlbumTag(track, albumName) }
    }

    fun onEditAlbumDismiss() {
        editAlbumTrack.value = null
    }
}