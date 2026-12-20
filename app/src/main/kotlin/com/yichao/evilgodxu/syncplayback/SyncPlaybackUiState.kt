package com.yichao.evilgodxu.syncplayback

import androidx.compose.ui.graphics.ImageBitmap

// 悬浮播放器跟随态展示的外部曲目信息
data class SyncExternalTrackUi(
    val trackKey: String,
    val title: String,
    val artist: String,
    val cover: ImageBitmap?,
    val durationMs: Long,
    val isPlaying: Boolean,
    val positionMs: Long,
    val canSeek: Boolean,
    val canSkipNext: Boolean,
    val canSkipPrevious: Boolean,
    val canTogglePlay: Boolean,
    // 从外部媒体会话/通知读到的当前歌词行，没有则为空
    val lyricLine: String? = null,
)

// 悬浮播放器读取的同步播放状态
data class SyncPlaybackUiState(
    val enabled: Boolean = false,
    val phase: SyncPlaybackPhase = SyncPlaybackPhase.WAITING,
    val external: SyncExternalTrackUi? = null,
)