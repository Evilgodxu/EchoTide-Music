package com.yichao.evilgodxu.service

import android.content.Intent
import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RemoteMediaKeyTest {
    @Test
    fun `媒体键只在按下沿触发且播放态决定播放暂停切换`() {
        val down = KeyEvent.ACTION_DOWN
        assertEquals(RemoteMediaKey.PAUSE, remoteMediaKeyOf(KeyEvent.KEYCODE_HEADSETHOOK, down, true))
        assertEquals(RemoteMediaKey.PLAY, remoteMediaKeyOf(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, down, false))
        assertEquals(RemoteMediaKey.NONE, remoteMediaKeyOf(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.ACTION_UP, true))
        assertEquals(RemoteMediaKey.NONE, remoteMediaKeyOf(KeyEvent.KEYCODE_HEADSETHOOK, down, true, 1))
        assertEquals(RemoteMediaKey.PLAY, remoteMediaKeyOf(KeyEvent.KEYCODE_MEDIA_PLAY, down, true))
        assertEquals(RemoteMediaKey.PAUSE, remoteMediaKeyOf(KeyEvent.KEYCODE_MEDIA_PAUSE, down, true))
        assertEquals(RemoteMediaKey.STOP, remoteMediaKeyOf(KeyEvent.KEYCODE_MEDIA_STOP, down, true))
        assertEquals(RemoteMediaKey.NEXT, remoteMediaKeyOf(KeyEvent.KEYCODE_MEDIA_NEXT, down, true))
        assertEquals(RemoteMediaKey.PREVIOUS, remoteMediaKeyOf(KeyEvent.KEYCODE_MEDIA_PREVIOUS, down, true))
        assertEquals(RemoteMediaKey.SEEK_FORWARD, remoteMediaKeyOf(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, down, true))
        assertEquals(RemoteMediaKey.SEEK_BACKWARD, remoteMediaKeyOf(KeyEvent.KEYCODE_MEDIA_REWIND, down, true))
        assertEquals(RemoteMediaKey.NONE, remoteMediaKeyOf(KeyEvent.KEYCODE_VOLUME_UP, down, true))
    }

    @Test
    fun `只有带媒体动作的Intent才交给会话，外部组件在其他调用层过滤`() {
        val incomplete = Intent(Intent.ACTION_MEDIA_BUTTON)
        assertNull(remoteMediaKeyIntentOf(incomplete, null))
        assertNull(remoteMediaKeyIntentOf(Intent(Intent.ACTION_VIEW), "com.yichao.evilgodxu"))
        assertNull(remoteMediaKeyIntentOf(null, "com.yichao.evilgodxu"))
    }
}
