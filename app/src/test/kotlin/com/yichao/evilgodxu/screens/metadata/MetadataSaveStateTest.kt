package com.yichao.evilgodxu.screens.metadata

import com.yichao.evilgodxu.data.music.metadata.CoverUpdate
import com.yichao.evilgodxu.data.music.metadata.MusicMetadataCache
import com.yichao.evilgodxu.data.music.metadata.TagField
import com.yichao.evilgodxu.data.music.metadata.TrackTagFields
import com.yichao.evilgodxu.data.music.model.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 元数据待写状态机：合并、在写冲突、失败回退与封面三态 */
class MetadataSaveStateTest {

    private fun snapshot(vararg pairs: Pair<TagField, String>): TrackTagFields =
        TrackTagFields.build { pairs.forEach { (field, value) -> put(field, value) } }

    @Test
    fun `字段改动去空白后进入待写`() {
        val state = MetadataSaveState()
        state.setSnapshot(snapshot(TagField.TITLE to "旧标题"))

        state.onFieldChanged(TagField.TITLE, "  新标题 ")

        assertTrue(state.hasPending)
        val batch = state.nextBatch()
        assertEquals(mapOf(TagField.TITLE to "新标题"), batch?.fields)
        assertEquals(CoverUpdate.Keep, batch?.cover)
    }

    @Test
    fun `改回原值后移出待写`() {
        val state = MetadataSaveState()
        state.setSnapshot(snapshot(TagField.TITLE to "旧标题"))

        state.onFieldChanged(TagField.TITLE, " 旧标题 ")

        assertFalse(state.hasPending)
        assertNull(state.nextBatch())
    }

    @Test
    fun `多个字段只保留各自最后一次改动`() {
        val state = MetadataSaveState()

        state.onFieldChanged(TagField.TITLE, "第一版")
        state.onFieldChanged(TagField.ARTIST, "歌手")
        state.onFieldChanged(TagField.TITLE, "第二版")

        assertEquals(
            mapOf(TagField.TITLE to "第二版", TagField.ARTIST to "歌手"),
            state.nextBatch()?.fields,
        )
    }

    @Test
    fun `在写期间改回原值会在下批补写`() {
        val state = MetadataSaveState()
        state.setSnapshot(snapshot(TagField.TITLE to "旧标题"))
        state.onFieldChanged(TagField.TITLE, "新标题")
        val first = state.nextBatch()

        state.onFieldChanged(TagField.TITLE, "旧标题")
        state.onBatchSucceeded(snapshot(TagField.TITLE to "新标题"), first!!)

        assertTrue(state.hasPending)
        assertEquals(mapOf(TagField.TITLE to "旧标题"), state.nextBatch()?.fields)
    }

    @Test
    fun `在写期间连续改动只保留最后一次`() {
        val state = MetadataSaveState()
        state.setSnapshot(snapshot(TagField.TITLE to "旧标题"))
        state.onFieldChanged(TagField.TITLE, "第一版")
        val first = state.nextBatch()

        state.onFieldChanged(TagField.TITLE, "第二版")
        state.onFieldChanged(TagField.TITLE, "第三版")
        state.onBatchSucceeded(snapshot(TagField.TITLE to "第一版"), first!!)

        assertEquals(mapOf(TagField.TITLE to "第三版"), state.nextBatch()?.fields)
    }

    @Test
    fun `写入失败回退本批且不覆盖期间的新改动`() {
        val state = MetadataSaveState()
        state.onFieldChanged(TagField.TITLE, "标题")
        val batch = state.nextBatch()

        state.onFieldChanged(TagField.ARTIST, "歌手")
        state.onBatchFailed(batch!!)

        assertTrue(state.hasPending)
        val retry = state.nextBatch()
        assertEquals(mapOf(TagField.TITLE to "标题", TagField.ARTIST to "歌手"), retry?.fields)
    }

    @Test
    fun `封面选择与删除作为待写提交`() {
        val state = MetadataSaveState()

        state.onCoverSelected(byteArrayOf(1, 2, 3))
        val selected = checkNotNull(state.nextBatch())
        assertEquals(3, (selected.cover as CoverUpdate.Set).bytes.size)
        assertNull(selected.fields)
        state.onBatchSucceeded(TrackTagFields.EMPTY, selected)
        assertFalse(state.hasPending)

        state.onCoverRemoved()
        val removed = state.nextBatch()
        assertEquals(CoverUpdate.Remove, removed?.cover)
    }

    @Test
    fun `封面写入失败后保留待写状态`() {
        val state = MetadataSaveState()
        state.onCoverRemoved()
        val batch = state.nextBatch()

        state.onBatchFailed(batch!!)

        assertTrue(state.hasPending)
        assertEquals(CoverUpdate.Remove, state.nextBatch()?.cover)
    }

    @Test
    fun `清掉待写封面不影响字段改动`() {
        val state = MetadataSaveState()
        state.onFieldChanged(TagField.TITLE, "标题")
        state.onCoverSelected(byteArrayOf(1))

        state.clearPendingCover()

        val batch = state.nextBatch()
        assertEquals(mapOf(TagField.TITLE to "标题"), batch?.fields)
        assertEquals(CoverUpdate.Keep, batch?.cover)
    }

    @Test
    fun `歌词去空白后与原词一致则不进入待写`() {
        val state = MetadataSaveState()
        val original = listOf(LyricLine(timeMs = 0L, text = "你好"))
        state.setSnapshot(snapshot(TagField.LYRICS to MusicMetadataCache.encodeLyrics(original)))

        state.onLyricsChanged(listOf(LyricLine(timeMs = 0L, text = "你好", translation = "   ")))

        assertFalse(state.hasPending)
        assertNull(state.nextBatch())
    }

    @Test
    fun `歌词改动按规范化文本写入待写`() {
        val state = MetadataSaveState()
        val lines = listOf(LyricLine(timeMs = 0L, text = "你好", translation = " 世界 "))

        state.onLyricsChanged(lines)

        val expected = MusicMetadataCache.encodeLyrics(
            listOf(LyricLine(timeMs = 0L, text = "你好", translation = "世界")),
        )
        assertEquals(mapOf(TagField.LYRICS to expected), state.nextBatch()?.fields)
    }

    @Test
    fun `重置清空待写字段封面与快照`() {
        val state = MetadataSaveState()
        state.setSnapshot(snapshot(TagField.TITLE to "旧标题"))
        state.onFieldChanged(TagField.TITLE, "新标题")
        state.onCoverRemoved()

        state.reset()

        assertFalse(state.hasPending)
        assertNull(state.nextBatch())
        assertNull(state.snapshot[TagField.TITLE])
    }
}
