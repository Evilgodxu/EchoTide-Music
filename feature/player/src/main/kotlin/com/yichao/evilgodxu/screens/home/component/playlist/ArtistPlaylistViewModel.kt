package com.yichao.evilgodxu.screens.home.component.playlist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yichao.evilgodxu.data.music.model.MusicTrack
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 歌手页数据出口：曲目与专辑解析、拖拽写档、行内播放操作 */
internal interface ArtistPlaylistSource {
    fun snapshot(): ArtistPlaylistUiState

    fun observe(): Flow<ArtistPlaylistUiState>

    // 设为当前过滤来源并从指定曲起播；null 从首曲起
    fun play(startTrack: MusicTrack?)

    fun togglePlayPause()

    fun toggleFavorite(trackId: Long)

    // 同步播放队列顺序（与当前过滤来源一致时）并持久化歌手页曲序
    suspend fun reorder(ordered: List<MusicTrack>)
}

/** 歌手页状态持有者：曲目/专辑/查表全在源里派生，行点击与拖拽走源 */
internal class ArtistPlaylistViewModel(
    private val source: ArtistPlaylistSource,
) : ViewModel() {

    val uiState: StateFlow<ArtistPlaylistUiState> = source.observe()
        .stateIn(viewModelScope, SharingStarted.Eagerly, source.snapshot())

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