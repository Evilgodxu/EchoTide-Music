package com.yichao.evilgodxu.update

import android.content.Intent
import com.yichao.evilgodxu.core.data.cache.QUICK_CLEAR_CATEGORIES
import com.yichao.evilgodxu.core.data.cache.StorageCategory
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 更新后自动清理：只在系统完成本包替换时触发，且严格复用存储页一键清理范围 */
class UpdateCleanupReceiverTest {

    @Test
    fun `仅 MY_PACKAGE_REPLACED 广播触发更新后清理`() {
        assertTrue(shouldRunPostUpdateCleanup(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertFalse(shouldRunPostUpdateCleanup(Intent.ACTION_PACKAGE_ADDED))
        assertFalse(shouldRunPostUpdateCleanup(Intent.ACTION_BOOT_COMPLETED))
        assertFalse(shouldRunPostUpdateCleanup(null))
    }

    @Test
    fun `清理范围包含安装包但不含音频歌词歌单与播放现场`() {
        assertTrue(StorageCategory.UPDATE_PACKAGE in QUICK_CLEAR_CATEGORIES)
        assertTrue(StorageCategory.LOG in QUICK_CLEAR_CATEGORIES)
        assertTrue(StorageCategory.SEARCH_HISTORY in QUICK_CLEAR_CATEGORIES)
        assertFalse(StorageCategory.AUDIO in QUICK_CLEAR_CATEGORIES)
        assertFalse(StorageCategory.LYRIC in QUICK_CLEAR_CATEGORIES)
        assertFalse(StorageCategory.PLAYLIST in QUICK_CLEAR_CATEGORIES)
        assertFalse(StorageCategory.PLAY_QUEUE in QUICK_CLEAR_CATEGORIES)
    }
}
