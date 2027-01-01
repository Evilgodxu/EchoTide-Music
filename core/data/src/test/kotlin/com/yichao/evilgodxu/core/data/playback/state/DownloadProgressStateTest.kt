package com.yichao.evilgodxu.core.data.playback.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 音频后台下载任务进度：无损升级单任务占用、曲目隔离与在线缓存并行记录 */
class DownloadProgressStateTest {

    @Test
    fun `无损升级占用后拒绝重复启动且结束后可再次启动`() {
        val state = DownloadProgressState()
        assertTrue(state.tryStartLosslessUpgrade(1L))
        assertFalse(state.tryStartLosslessUpgrade(2L))
        assertEquals(1L, state.losslessUpgrade.value.active?.trackId)

        state.finishLosslessUpgrade(trackId = 1L, reportFailure = false)

        assertNull(state.losslessUpgrade.value.active)
        assertTrue(state.tryStartLosslessUpgrade(2L))
    }

    @Test
    fun `升级进度只更新匹配的曲目任务`() {
        val state = DownloadProgressState()
        state.tryStartLosslessUpgrade(1L)

        state.updateLosslessUpgradeProgress(2L, 0.5f)
        assertNull(state.losslessUpgrade.value.active?.progress)

        state.updateLosslessUpgradeProgress(1L, 0.5f)
        assertEquals(0.5f, state.losslessUpgrade.value.active?.progress)
    }

    @Test
    fun `完成升级仅在失败时递增失败序号且仅在占用任务匹配时生效`() {
        val state = DownloadProgressState()
        state.tryStartLosslessUpgrade(1L)

        // 非当前占用任务的结束回调不清理也不记失败
        state.finishLosslessUpgrade(trackId = 99L, reportFailure = true)
        assertEquals(1L, state.losslessUpgrade.value.active?.trackId)
        assertEquals(0L, state.losslessUpgrade.value.failureSeq)

        state.finishLosslessUpgrade(trackId = 1L, reportFailure = true)
        assertNull(state.losslessUpgrade.value.active)
        assertEquals(1L, state.losslessUpgrade.value.failureSeq)

        state.tryStartLosslessUpgrade(1L)
        state.finishLosslessUpgrade(trackId = 1L, reportFailure = false)
        assertEquals(1L, state.losslessUpgrade.value.failureSeq)
    }

    @Test
    fun `在线缓存按曲目独立记录与移除且支持未知进度`() {
        val state = DownloadProgressState()
        state.updateOnlineCacheProgress(1L, null)
        state.updateOnlineCacheProgress(2L, 0.4f)

        assertTrue(state.onlineCache.value.containsKey(1L))
        assertNull(state.onlineCache.value[1L])
        assertEquals(0.4f, state.onlineCache.value[2L])

        state.removeOnlineCacheProgress(1L)
        assertFalse(state.onlineCache.value.containsKey(1L))
        assertEquals(0.4f, state.onlineCache.value[2L])

        // 移除未记录的曲目不影响已有项
        state.removeOnlineCacheProgress(99L)
        assertEquals(setOf(2L), state.onlineCache.value.keys)
    }
}
