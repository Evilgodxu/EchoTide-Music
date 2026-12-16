package com.yichao.evilgodxu.data.music.playback

/** 播放队列项的展示元数据，供队列刷新与系统媒体会话读取 */
internal data class PlaybackMetadata(
    val title: String,
    val artist: String,
    val albumTitle: String? = null,
    val durationMs: Long? = null,
)

/**
 * 播放队列项：引擎时间线的应用侧镜像。
 *
 * 身份为 [mediaId]；[uri] 与裁剪区间决定条目是否重开，[metadata] 变更只刷新镜像。
 */
internal data class PlaybackQueueItem(
    val mediaId: String,
    val uri: String,
    val metadata: PlaybackMetadata,
    val clipStartMs: Long = 0L,
    val clipEndMs: Long? = null,
)