package com.yichao.evilgodxu.core.data.analysis

import com.yichao.evilgodxu.core.model.GainBatchStage
import com.yichao.evilgodxu.core.model.GainBatchState
import com.yichao.evilgodxu.core.model.MusicTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// 批量增益的取材规则：能解码、不重复
class ReplayGainBatchTest {

    private fun track(id: Long, path: String, uri: String = "content://media/$id") = MusicTrack(
        id = id,
        path = path,
        audioUri = uri,
        title = "曲目$id",
        artist = "歌手",
        duration = 1000L,
        albumId = 1L,
    )

    @Test
    fun `没有本地路径的曲目不参与`() {
        val targets = ReplayGainBatch.targets(
            listOf(
                track(1L, "/sdcard/Music/a.flac"),
                track(2L, ""),
                track(3L, "/sdcard/Music/b.mp3"),
            ),
        )

        assertEquals(listOf(1L, 3L), targets.map { it.id })
    }

    @Test
    fun `同一曲目在队列与曲库各出现一次只算一遍`() {
        val targets = ReplayGainBatch.targets(
            listOf(
                track(1L, "/sdcard/Music/a.flac"),
                track(1L, "/sdcard/Music/a.flac"),
                track(2L, "/sdcard/Music/b.flac"),
            ),
        )

        assertEquals(listOf(1L, 2L), targets.map { it.id })
    }

    @Test
    fun `空曲库得到空目标`() {
        assertEquals(emptyList<MusicTrack>(), ReplayGainBatch.targets(emptyList()))
    }

    @Test
    fun `筛选已计算曲目时进度按不确定态显示`() {
        val state = GainBatchState(
            visible = true,
            stage = GainBatchStage.RUNNING,
            total = 3,
            skipComputed = true,
            filtering = true,
        )

        assertTrue(state.skipComputed)
        assertNull(state.fraction)
    }
}