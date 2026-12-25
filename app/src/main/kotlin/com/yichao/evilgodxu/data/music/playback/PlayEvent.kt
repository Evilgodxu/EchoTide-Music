package com.yichao.evilgodxu.data.music.playback

// 单次播放记录：曲目 ID + 时间戳（毫秒）
data class PlayEvent(
    val trackId: Long,
    val timestamp: Long,
)