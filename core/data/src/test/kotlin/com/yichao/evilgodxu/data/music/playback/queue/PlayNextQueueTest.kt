package com.yichao.evilgodxu.data.music.playback.queue
import com.yichao.evilgodxu.data.music.model.MusicTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 下一首播放队列：先进先出，消费后不留接续痕迹 */
class PlayNextQueueTest {

    private fun track(id: Long) = MusicTrack(
        id = id,
        path = "/music/$id.flac",
        audioUri = "file:///music/$id.flac",
        title = "曲目$id",
        artist = "歌手",
        duration = 180_000L,
        albumId = 1L,
    )

    @Test
    fun `连续插队按加入顺序出队`() {
        val queue = PlayNextQueue()
        queue.toggle(track(1L))
        queue.toggle(track(2L))

        assertEquals(listOf(1L, 2L), queue.tracks.map { it.id })
        assertEquals(1L, queue.consumeFirst()?.id)
        assertEquals(2L, queue.consumeFirst()?.id)
        assertNull(queue.consumeFirst())
    }

    @Test
    fun `再次点击取消插队后不再出队`() {
        val queue = PlayNextQueue()
        queue.toggle(track(1L))
        queue.toggle(track(2L))
        queue.toggle(track(1L))

        assertFalse(queue.isIn(1L))
        assertTrue(queue.isIn(2L))
        assertEquals(listOf(2L), queue.tracks.map { it.id })
    }

    @Test
    fun `状态流随插队与出队同步`() {
        val queue = PlayNextQueue()
        queue.toggle(track(1L))
        assertEquals(listOf(1L), queue.state.value.map { it.id })
        queue.consumeFirst()
        assertTrue(queue.state.value.isEmpty())
    }

    @Test
    fun `清空后重新插队只留新加入曲目`() {
        val queue = PlayNextQueue()
        queue.toggle(track(1L))
        queue.clear()
        queue.toggle(track(3L))

        assertEquals(listOf(3L), queue.tracks.map { it.id })
    }
}
