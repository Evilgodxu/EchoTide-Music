package com.yichao.evilgodxu.screens.home.component.queue

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.playback.queue.PlaylistSortField
import com.yichao.evilgodxu.data.playlist.PlaylistSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 播放列表面板的数据出口：队列/浏览来源、排序、刷新与行内操作，生产实现桥接播放状态，测试可替换为 fake */
internal interface PlaylistSheetSource {
    fun snapshot(): PlaylistSheetUiState

    fun observe(): Flow<PlaylistSheetUiState>

    // 浏览指定来源（null 为默认列表）；只改面板展示，不动播放队列
    fun viewPlaylist(source: PlaylistSource?)

    // 面板回到跟随队列
    fun followPlaybackQueue()

    // 把来源设为队列过滤；返回是否已应用（空来源不应用）
    fun switchSource(source: PlaylistSource?): Boolean

    // 后台补全元数据，当前曲目优先
    fun requestMetadata(tracks: List<MusicTrack>, currentTrackId: Long?)

    // 重新扫描曲库并补全元数据；实现方在播放器全局作用域执行，面板收起不取消
    fun refreshLibrary()

    fun setPlaylistSort(field: PlaylistSortField, descending: Boolean)

    fun toggleFavorite(trackId: Long)

    fun togglePlayNext(track: MusicTrack)

    fun togglePlayPause()

    suspend fun playAt(index: Int)

    // 浏览态起播指定曲：设为过滤来源、跟随队列并起播
    fun playFromView(trackId: Long)

    suspend fun deleteTrack(track: MusicTrack)
}

/** 播放列表面板状态持有者：快照桥接、失效回落、元数据预读与行内操作分流 */
internal class PlaylistSheetViewModel(
    private val source: PlaylistSheetSource,
) : ViewModel() {

    val uiState: StateFlow<PlaylistSheetUiState> = source.observe()
        .stateIn(viewModelScope, SharingStarted.Eagerly, source.snapshot())

    // 已发起预读的曲目 id 序列；补全回写曲目内容时 id 不变，不重复触发
    private var prefetchedTrackIds: List<Long>? = null

    init {
        viewModelScope.launch {
            source.observe().collect { state ->
                invalidateViewedSourceIfNeeded(state)
                prefetchMetadataIfNeeded(state)
            }
        }
    }

    // 歌单被删除等导致浏览来源失效时回落默认；读盘与扫描期间不算失效
    private fun invalidateViewedSourceIfNeeded(state: PlaylistSheetUiState) {
        if (state.playlistStoreLoaded && !state.isScanning && !state.followsQueue &&
            state.viewedSource != null && !state.viewSourceValid
        ) {
            source.viewPlaylist(null)
        }
    }

    private fun prefetchMetadataIfNeeded(state: PlaylistSheetUiState) {
        val ids = state.tracks.map { it.id }
        if (ids == prefetchedTrackIds) return
        prefetchedTrackIds = ids
        if (ids.isEmpty()) return
        source.requestMetadata(state.tracks, state.currentTrackId)
    }

    // 选来源即设为队列过滤：当前曲目在结果中则续播，否则从首曲起。过滤生效时面板回跟随队列；来源为空才进浏览态
    fun onSourceSwitchSelected(selected: PlaylistSource?) {
        if (source.switchSource(selected)) source.followPlaybackQueue() else source.viewPlaylist(selected)
    }

    // 扫描中忽略重复刷新，扫描态由刷新器独占
    fun onRefresh() {
        if (source.snapshot().isScanning) return
        source.refreshLibrary()
    }

    // 排序字段选中：方向保持不变
    fun onSortFieldSelected(field: PlaylistSortField) {
        source.setPlaylistSort(field, source.snapshot().playlistSortDescending)
    }

    // 方向切换即时生效
    fun onSortDirectionToggled() {
        val state = source.snapshot()
        source.setPlaylistSort(state.playlistSortField, !state.playlistSortDescending)
    }

    // 行点击：跟随队列时当前曲目切播放/暂停、其它曲目按队列位起播；浏览态当前曲目切播放/暂停、其它曲目设为过滤并起播
    fun onTrackClick(index: Int) {
        val state = source.snapshot()
        val track = state.tracks.getOrNull(index) ?: return
        val isActive = track.id == state.currentTrackId
        when {
            state.followsQueue && isActive -> source.togglePlayPause()
            state.followsQueue -> viewModelScope.launch { source.playAt(index) }
            isActive -> source.togglePlayPause()
            else -> source.playFromView(track.id)
        }
    }

    fun onFavoriteClick(trackId: Long) {
        source.toggleFavorite(trackId)
    }

    fun onPlayNextClick(track: MusicTrack) {
        source.togglePlayNext(track)
    }

    fun onDeleteTrackConfirmed(track: MusicTrack) {
        viewModelScope.launch { source.deleteTrack(track) }
    }
}