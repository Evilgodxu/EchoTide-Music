package com.yichao.evilgodxu.service

import com.yichao.evilgodxu.data.music.playback.engine.EnginePlaybackState
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionPlaybackStateTest {

    @Test
    fun `空闲与缓冲直接对应会话状态`() {
        assertEquals(SessionPlaybackState.NONE, sessionPlaybackStateOf(EnginePlaybackState.IDLE, false))
        assertEquals(SessionPlaybackState.BUFFERING, sessionPlaybackStateOf(EnginePlaybackState.BUFFERING, false))
        assertEquals(SessionPlaybackState.BUFFERING, sessionPlaybackStateOf(EnginePlaybackState.BUFFERING, true))
    }

    @Test
    fun `就绪时按是否出声区分播放与暂停`() {
        assertEquals(SessionPlaybackState.PLAYING, sessionPlaybackStateOf(EnginePlaybackState.READY, true))
        assertEquals(SessionPlaybackState.PAUSED, sessionPlaybackStateOf(EnginePlaybackState.READY, false))
    }

    @Test
    fun `曲末按暂停呈现`() {
        assertEquals(SessionPlaybackState.PAUSED, sessionPlaybackStateOf(EnginePlaybackState.ENDED, false))
        assertEquals(SessionPlaybackState.PAUSED, sessionPlaybackStateOf(EnginePlaybackState.ENDED, true))
    }
}