package com.yichao.evilgodxu.screens.home

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 首页建库判定与启动权限登记 */
class HomeViewModelTest {

    @Test
    fun `没有缓存签名时需要重扫`() {
        assertTrue(needsLibraryScan(savedSignature = null, currentSignature = "10:1:0:2", libraryTrackCount = 0))
    }

    @Test
    fun `当前签名取不到时需要重扫`() {
        assertTrue(needsLibraryScan(savedSignature = "10:1:0:2", currentSignature = null, libraryTrackCount = 10))
    }

    @Test
    fun `签名变化时需要重扫`() {
        assertTrue(needsLibraryScan(savedSignature = "10:1:0:2", currentSignature = "11:1:0:2", libraryTrackCount = 10))
    }

    @Test
    fun `签名相同且曲目数一致时不重扫`() {
        assertFalse(needsLibraryScan(savedSignature = "10:2:1:2", currentSignature = "10:2:1:2", libraryTrackCount = 10))
    }

    @Test
    fun `曲目多于扫描数时不重扫`() {
        // 外部曲目计入曲库但不在扫描数内，只判少
        assertFalse(needsLibraryScan(savedSignature = "10:2:1:2", currentSignature = "10:2:1:2", libraryTrackCount = 13))
    }

    @Test
    fun `签名相同但曲目变少时补扫`() {
        assertTrue(needsLibraryScan(savedSignature = "10:2:1:2", currentSignature = "10:2:1:2", libraryTrackCount = 9))
    }

    @Test
    fun `签名曲目数损坏时按重扫处理`() {
        assertTrue(needsLibraryScan(savedSignature = "bad:2:1:2", currentSignature = "bad:2:1:2", libraryTrackCount = 0))
    }

    @Test
    fun `曲目数只取签名冒号前的首段`() {
        assertFalse(needsLibraryScan(savedSignature = "12:9:1:2", currentSignature = "12:9:1:2", libraryTrackCount = 12))
        assertTrue(needsLibraryScan(savedSignature = "12:9:1:2", currentSignature = "12:9:1:2", libraryTrackCount = 11))
    }

    @Test
    fun `同一权限在本轮只登记一次`() {
        val requests = StartupPermissionRequests()

        assertTrue(requests.markRequested("audio"))
        assertFalse(requests.markRequested("audio"))
        assertTrue(requests.markRequested("notification"))
    }
}
