package com.yichao.evilgodxu.feature.home.component.progress

import com.yichao.evilgodxu.core.data.playback.state.TrackDownloadProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 音频信息条任务进度归属：只展示当前曲目的升级或缓存进度，升级优先 */
class ResolveTrackFormatTaskTest {

    @Test
    fun `无当前曲目时不展示任务进度`() {
        val task = resolveTrackFormatTask(
            trackId = null,
            losslessUpgrade = TrackDownloadProgress(trackId = 1L, progress = 0.5f),
            onlineCache = mapOf(1L to 0.3f),
        )
        assertNull(task)
    }

    @Test
    fun `当前曲目升级中时展示升级进度含未知总量`() {
        assertEquals(
            TrackFormatTaskProgress(TrackFormatTaskKind.LosslessUpgrade, 0.5f),
            resolveTrackFormatTask(1L, TrackDownloadProgress(1L, 0.5f), emptyMap()),
        )
        assertEquals(
            TrackFormatTaskProgress(TrackFormatTaskKind.LosslessUpgrade, null),
            resolveTrackFormatTask(1L, TrackDownloadProgress(1L, null), mapOf(1L to 0.3f)),
        )
    }

    @Test
    fun `当前曲目仅在缓存中时展示缓存进度含未知总量`() {
        assertEquals(
            TrackFormatTaskProgress(TrackFormatTaskKind.OnlineCache, 0.4f),
            resolveTrackFormatTask(1L, null, mapOf(1L to 0.4f)),
        )
        assertEquals(
            TrackFormatTaskProgress(TrackFormatTaskKind.OnlineCache, null),
            resolveTrackFormatTask(1L, null, mapOf(1L to null)),
        )
    }

    @Test
    fun `切到其他曲目时不展示原曲目的升级或缓存进度`() {
        assertNull(
            resolveTrackFormatTask(
                trackId = 2L,
                losslessUpgrade = TrackDownloadProgress(1L, 0.5f),
                onlineCache = mapOf(1L to 0.4f),
            ),
        )
    }

    @Test
    fun `其他曲目升级中但当前曲目在缓存时展示当前曲目缓存进度`() {
        assertEquals(
            TrackFormatTaskProgress(TrackFormatTaskKind.OnlineCache, 0.2f),
            resolveTrackFormatTask(
                trackId = 2L,
                losslessUpgrade = TrackDownloadProgress(1L, 0.5f),
                onlineCache = mapOf(2L to 0.2f),
            ),
        )
    }
}
