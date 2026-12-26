package com.yichao.evilgodxu.core.data

import com.yichao.evilgodxu.core.data.playback.queue.PlaybackMetadata
import com.yichao.evilgodxu.core.data.playback.queue.PlaybackQueueItem
import com.yichao.evilgodxu.core.data.playback.state.canReorderQueueInPlace
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 进出随机播放时的就地重排判定：只认条目身份，不因元数据或顺序变化重开当前条目 */
class QueueReorderTest {

    private fun item(id: String, uri: String = "file:///music/$id.flac") =
        PlaybackQueueItem(
            mediaId = id,
            uri = uri,
            metadata = PlaybackMetadata(title = "曲目$id", artist = "歌手"),
        )

    @Test
    fun `同批条目换序且当前项身份未变时可就地重排`() {
        val loaded = listOf(item("1"), item("2"), item("3"))
        val reordered = listOf(item("1"), item("3"), item("2"))

        assertTrue(
            canReorderQueueInPlace(
                loadedItems = loaded,
                loadedIndex = 0,
                items = reordered,
                targetIndex = 0,
            )
        )
    }

    @Test
    fun `元数据不同不影响条目身份`() {
        val loaded = listOf(item("1"), item("2"))
        val reordered = listOf(
            PlaybackQueueItem(
                mediaId = "2",
                uri = "file:///music/2.flac",
                metadata = PlaybackMetadata(title = "新标题", artist = "新歌手"),
            ),
            item("1"),
        )

        assertTrue(
            canReorderQueueInPlace(
                loadedItems = loaded,
                loadedIndex = 1,
                items = reordered,
                targetIndex = 0,
            )
        )
    }

    @Test
    fun `当前项来源变化时不就地重排`() {
        val loaded = listOf(item("1"), item("2"))
        val reordered = listOf(item("2"), item("1", uri = "file:///music/1-lossless.flac"))

        assertFalse(
            canReorderQueueInPlace(
                loadedItems = loaded,
                loadedIndex = 0,
                items = reordered,
                targetIndex = 1,
            )
        )
    }

    @Test
    fun `条目增删时不就地重排`() {
        val loaded = listOf(item("1"), item("2"))
        val added = listOf(item("1"), item("2"), item("3"))

        assertFalse(canReorderQueueInPlace(loaded, 0, added, 0))
    }

    @Test
    fun `当前项落点不是原条目时不就地重排`() {
        val loaded = listOf(item("1"), item("2"), item("3"))
        val reordered = listOf(item("3"), item("2"), item("1"))

        assertFalse(
            canReorderQueueInPlace(
                loadedItems = loaded,
                loadedIndex = 0,
                items = reordered,
                targetIndex = 1,
            )
        )
    }

    @Test
    fun `未装载队列时不就地重排`() {
        val items = listOf(item("1"), item("2"))

        assertFalse(canReorderQueueInPlace(emptyList(), -1, items, 0))
    }
}