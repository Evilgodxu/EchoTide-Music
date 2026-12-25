package com.yichao.evilgodxu.screens.home.component.player

import android.content.Context
import android.net.Uri
import com.yichao.evilgodxu.data.music.panel.applyLocalLyrics
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.ui.component.observeSnapshot
import kotlinx.coroutines.flow.Flow

// 播放状态是 Compose 快照态，改以状态流通知，经 observeSnapshot 转成数据流供 ViewModel 消费
internal class PlaybackPortraitPlayerSource(
    private val playbackState: MusicPlaybackState,
    private val context: Context,
) : PortraitPlayerSource<Uri> {

    override fun snapshot(): PortraitPlayerUiState = PortraitPlayerUiState(
        currentTrackId = playbackState.currentTrack?.id,
    )

    override fun observe(): Flow<PortraitPlayerUiState> = observeSnapshot(playbackState.stateFlow) { snapshot() }

    override suspend fun applyLocalLyrics(trackId: Long, file: Uri): Boolean {
        // 授权返回后当前曲目可能已切走，目标不一致就不写
        val track = playbackState.currentTrack?.takeIf { it.id == trackId } ?: return false
        return applyLocalLyrics(context, playbackState, track, file)
    }
}