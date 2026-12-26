package com.yichao.evilgodxu.feature.home.component.queue

import android.content.Context
import com.yichao.evilgodxu.core.data.library.PlaylistRefresher
import com.yichao.evilgodxu.core.data.metadata.MetadataEnricher
import com.yichao.evilgodxu.core.data.playback.queue.PlaylistSortField
import com.yichao.evilgodxu.core.data.playback.queue.switchPlaylistSource
import com.yichao.evilgodxu.core.data.playback.queue.switchToPlaylistQueue
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.playback.state.playTrackAt
import com.yichao.evilgodxu.core.data.playback.state.togglePlayPause as togglePlaybackPause
import com.yichao.evilgodxu.core.data.playlist.AlbumOrderStore
import com.yichao.evilgodxu.core.data.playlist.ArtistOrderStore
import com.yichao.evilgodxu.core.data.playlist.FavoriteOrderStore
import com.yichao.evilgodxu.core.data.playlist.PlaylistSource
import com.yichao.evilgodxu.core.data.playlist.PlaylistStore
import com.yichao.evilgodxu.core.data.playlist.isViewSourceValid
import com.yichao.evilgodxu.core.data.playlist.resolveSourceTracks
import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.core.ui.observeSnapshot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

// 播放状态仍是 Compose 快照态，歌单与曲序存储已改 StateFlow，由 observeSnapshot 合并两种来源
internal class PlaybackPlaylistSheetSource(
    private val playbackState: MusicPlaybackState,
    private val context: Context,
    private val playlistStore: PlaylistStore,
    private val albumOrderStore: AlbumOrderStore,
    private val artistOrderStore: ArtistOrderStore,
    private val favoriteOrderStore: FavoriteOrderStore,
    private val metadataEnricher: MetadataEnricher,
    private val playlistRefresher: PlaylistRefresher,
) : PlaylistSheetSource {

    override fun snapshot(): PlaylistSheetUiState {
        val followsQueue = playbackState.viewedFollowsQueue
        val viewedSource = playbackState.viewedSource
        val library = playbackState.libraryTracks
        val playlists = playlistStore.playlists
        val albumOrders = albumOrderStore.orders
        val artistOrders = artistOrderStore.orders
        // 曲目：跟随队列时取队列，浏览态按来源解析，不动播放器
        val tracks = when {
            followsQueue -> playbackState.playlist
            viewedSource == null -> library
            else -> resolveSourceTracks(
                all = library,
                playlists = playlists,
                likedIds = playbackState.likedIds,
                recentPlayedIds = playbackState.recentPlayedIds,
                source = viewedSource,
                albumOrders = albumOrders,
                artistOrders = artistOrders,
                favoriteOrder = favoriteOrderStore.order,
            )
        }
        val queueFilter = playbackState.queueFilter
        return PlaylistSheetUiState(
            followsQueue = followsQueue,
            viewedSource = viewedSource,
            viewedKey = if (followsQueue) queueFilter?.key else viewedSource?.key,
            viewedName = if (followsQueue) queueFilter?.name else viewedSource?.name,
            tracks = tracks,
            library = library,
            isScanning = playbackState.isScanning,
            currentTrackId = playbackState.currentTrack?.id,
            playlistSortField = playbackState.playlistSortField,
            playlistSortDescending = playbackState.playlistSortDescending,
            queuedIds = playbackState.playNext.tracks.mapTo(HashSet()) { it.id },
            viewSourceValid = followsQueue || viewedSource == null ||
                isViewSourceValid(playlists, tracks, viewedSource),
            playlists = playlists,
            playlistStoreLoaded = playlistStore.isLoaded,
            likedIds = playbackState.likedIds,
            recentPlayedIds = playbackState.recentPlayedIds,
            albumOrders = albumOrders,
            artistOrders = artistOrders,
        )
    }

    override fun observe(): Flow<PlaylistSheetUiState> = observeSnapshot(playbackState.stateFlow, 
        playlistStore.state,
        albumOrderStore.state,
        artistOrderStore.state,
        favoriteOrderStore.state,
        playbackState.playNext.state,
        playbackState.recentPlayedStore.state,
    ) { snapshot() }

    override fun viewPlaylist(source: PlaylistSource?) {
        playbackState.viewPlaylist(source)
    }

    override fun followPlaybackQueue() {
        playbackState.followPlaybackQueue()
    }

    override fun switchSource(source: PlaylistSource?): Boolean = switchPlaylistSource(
        context = context,
        state = playbackState,
        source = source,
        playlists = playlistStore.playlists,
        albumOrders = albumOrderStore.orders,
        artistOrders = artistOrderStore.orders,
        favoriteOrder = favoriteOrderStore.order,
        metadataEnricher = metadataEnricher,
    )

    // 当前曲目排最前，其余保持列表顺序
    override fun requestMetadata(tracks: List<MusicTrack>, currentTrackId: Long?) {
        tracks
            .sortedBy { it.id != currentTrackId }
            .forEach { playbackState.requestMetadata(it) }
    }

    override fun refreshLibrary() {
        // 放播放器全局作用域：面板收起不取消；补全在刷新完成后另行启动，不阻塞合并落盘
        playbackState.playbackScope.launch {
            playlistRefresher.refresh(
                context, playbackState, restoreCurrent = true,
            ) {
                playbackState.playbackScope.launch {
                    metadataEnricher.enrichAndCleanup(context, playbackState)
                }
            }
        }
    }

    override fun setPlaylistSort(field: PlaylistSortField, descending: Boolean) {
        playbackState.setPlaylistSort(field, descending)
    }

    override fun toggleFavorite(trackId: Long) {
        playbackState.toggleFavorite(trackId)
    }

    override fun togglePlayNext(track: MusicTrack) {
        playbackState.togglePlayNext(track)
    }

    override fun togglePlayPause() {
        togglePlaybackPause(playbackState)
    }

    override suspend fun playAt(index: Int) {
        playTrackAt(context, playbackState, index)
    }

    override fun playFromView(trackId: Long) {
        val state = snapshot()
        switchToPlaylistQueue(
            context = context,
            state = playbackState,
            tracks = state.tracks,
            source = state.viewedSource,
            metadataEnricher = metadataEnricher,
            startTrackId = trackId,
            autoPlay = true,
        )
        playbackState.followPlaybackQueue()
    }

    override suspend fun deleteTrack(track: MusicTrack) {
        playbackState.deleteSongPermanently(context, track)
    }
}
