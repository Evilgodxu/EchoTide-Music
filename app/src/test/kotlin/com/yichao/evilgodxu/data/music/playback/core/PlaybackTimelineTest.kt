package com.yichao.evilgodxu.data.music.playback.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 播放时间线：只推导下标与循环规则 */
class PlaybackTimelineTest {

    private fun entry(id: String, source: String = "file:///music/$id.flac") =
        TimelineEntry(mediaId = id, sourceKey = source)

    private fun timeline(
        repeatMode: TimelineRepeatMode = TimelineRepeatMode.OFF,
        vararg ids: String,
    ) = PlaybackTimeline(ids.map { entry(it) }, currentIndex = 0, repeatMode = repeatMode)

    @Test
    fun `顺序列表自然播完逐项后进到头结束`() {
        val timeline = timeline(TimelineRepeatMode.OFF, "a", "b")
        assertEquals(NaturalAdvance.To(1), timeline.naturalAdvance())
        assertEquals(NaturalAdvance.End, timeline.select(1).naturalAdvance())
    }

    @Test
    fun `单曲循环始终留在当前项`() {
        val timeline = timeline(TimelineRepeatMode.ONE, "a", "b")
        assertEquals(NaturalAdvance.Stay(0), timeline.naturalAdvance())
        assertEquals(NaturalAdvance.Stay(1), timeline.select(1).naturalAdvance())
    }

    @Test
    fun `列表循环末尾回卷到首项`() {
        val timeline = timeline(TimelineRepeatMode.ALL, "a", "b")
        assertEquals(NaturalAdvance.To(0), timeline.select(1).naturalAdvance())
        assertEquals(0, timeline.select(1).nextIndex())
        assertEquals(1, timeline.previousIndex())
        assertEquals(1, timeline.select(0).previousIndex())
    }

    @Test
    fun `不循环时手动上一首下一首到边界为止`() {
        val timeline = timeline(TimelineRepeatMode.OFF, "a", "b")
        assertNull(timeline.previousIndex())
        assertEquals(1, timeline.nextIndex())
        assertNull(timeline.select(1).nextIndex())
        assertEquals(0, timeline.select(1).previousIndex())
    }

    @Test
    fun `空时间线没有当前项也没有推进目标`() {
        val timeline = PlaybackTimeline(emptyList(), currentIndex = 0, repeatMode = TimelineRepeatMode.ALL)
        assertNull(timeline.current)
        assertNull(timeline.nextIndex())
        assertNull(timeline.previousIndex())
        assertEquals(NaturalAdvance.End, timeline.naturalAdvance())
    }

    @Test
    fun `替换队列优先跟随原当前项的身份`() {
        val before = PlaybackTimeline(listOf(entry("a"), entry("b"), entry("c")), currentIndex = 2)
        val replaced = before.withEntries(listOf(entry("c"), entry("a"), entry("b")))
        assertEquals("c", replaced.current?.mediaId)
        assertEquals(0, replaced.currentIndex)
    }

    @Test
    fun `替换队列丢失当前项时按原下标钳制`() {
        val before = PlaybackTimeline(listOf(entry("a"), entry("b"), entry("c")), currentIndex = 2)
        val replaced = before.withEntries(listOf(entry("x")))
        assertEquals(0, replaced.currentIndex)
        assertEquals("x", replaced.current?.mediaId)
    }

    @Test
    fun `同曲换源或改裁剪区间得到不同条目键`() {
        val plain = entry("a")
        val otherSource = TimelineEntry("a", "file:///music/a.flac?lossless=1")
        val clipped = TimelineEntry("a", "file:///music/a.flac", clipStartMs = 1000L, clipEndMs = 5000L)
        assertEquals(plain.entryKey, entry("a").entryKey)
        org.junit.Assert.assertNotEquals(plain.entryKey, otherSource.entryKey)
        org.junit.Assert.assertNotEquals(plain.entryKey, clipped.entryKey)
    }
}