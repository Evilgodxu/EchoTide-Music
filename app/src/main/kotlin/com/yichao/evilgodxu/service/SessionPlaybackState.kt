package com.yichao.evilgodxu.service

import com.yichao.evilgodxu.data.music.playback.engine.EnginePlaybackState

/**
 * 系统媒体会话对外呈现的播放状态。
 * 从自研引擎状态与是否真正出声折算，平台枚举的映射留在会话适配层。
 */
internal enum class SessionPlaybackState {
    NONE,
    PAUSED,
    PLAYING,
    BUFFERING,
}

/** 曲末与暂停都按暂停呈现：系统给出播放键，按下后由引擎决定重播或续播 */
internal fun sessionPlaybackStateOf(
    engineState: EnginePlaybackState,
    isPlaying: Boolean,
): SessionPlaybackState = when (engineState) {
    EnginePlaybackState.IDLE -> SessionPlaybackState.NONE
    EnginePlaybackState.BUFFERING -> SessionPlaybackState.BUFFERING
    EnginePlaybackState.READY -> if (isPlaying) SessionPlaybackState.PLAYING else SessionPlaybackState.PAUSED
    EnginePlaybackState.ENDED -> SessionPlaybackState.PAUSED
}