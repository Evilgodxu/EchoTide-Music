package com.yichao.evilgodxu.feature.home.component.player

import android.content.Context
import com.yichao.evilgodxu.core.data.metadata.MusicMetadataWriter
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.core.ui.observeSnapshot
import kotlinx.coroutines.flow.Flow

// 播放状态里的曲目是 Compose 快照态，混音预览曲目已改 StateFlow，由 observeSnapshot 合并两种来源
internal class PlaybackPortraitTrackInfoSource(
    private val playbackState: MusicPlaybackState,
    private val context: Context,
) : PortraitTrackInfoSource {

    override fun snapshot(): PortraitTrackInfoUiState = PortraitTrackInfoUiState(
        displayTrack = playbackState.displayTrack,
        currentTrack = playbackState.currentTrack,
    )

    override fun observe(): Flow<PortraitTrackInfoUiState> =
        observeSnapshot(playbackState.stateFlow, playbackState.autoMixTrackPreview.state) { snapshot() }

    override fun renameTrack(updated: MusicTrack) {
        playbackState.renameTrackMetadata(updated)
    }

    override suspend fun writeTitleArtist(original: MusicTrack, title: String, artist: String) {
        MusicMetadataWriter.writeTitleArtist(context, original, title, artist)
    }
}
