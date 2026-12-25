package com.yichao.evilgodxu.screens.home.component.queue

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.LocalPlaybackState
import com.yichao.evilgodxu.LocalPlaylistStore
import com.yichao.evilgodxu.data.music.model.MusicTrack

// 歌单归属弹窗接线：工厂在非组合上下文执行，依赖先取出；按曲目分开实例
@Composable
internal fun TrackPlaylistDialogHost(
    track: MusicTrack?,
    onDismiss: () -> Unit,
) {
    if (track == null) {
        TrackPlaylistDialog(track = null, uiState = TrackPlaylistDialogUiState(), onMembershipClick = { _, _ -> }, onDismiss = onDismiss)
        return
    }
    val playbackState = LocalPlaybackState.current
    val playlistStore = LocalPlaylistStore.current
    val viewModel: TrackPlaylistViewModel = viewModel(
        key = "track-playlist-${track.id}",
        factory = viewModelFactory {
            initializer {
                TrackPlaylistViewModel(PlaybackTrackPlaylistSource(playbackState, playlistStore, track))
            }
        },
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    TrackPlaylistDialog(
        track = track,
        uiState = uiState,
        onMembershipClick = viewModel::onMembershipClick,
        onDismiss = onDismiss,
    )
}