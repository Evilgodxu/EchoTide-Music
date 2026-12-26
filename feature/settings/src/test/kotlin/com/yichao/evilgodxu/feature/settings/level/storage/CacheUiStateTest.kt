package com.yichao.evilgodxu.feature.settings.level.storage

import com.yichao.evilgodxu.core.data.cache.CacheUsage
import com.yichao.evilgodxu.core.data.cache.QUICK_CLEAR_CATEGORIES
import com.yichao.evilgodxu.core.data.cache.StorageCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 缓存页汇总口径：总量、一键清理范围与清理互斥态 */
class CacheUiStateTest {

    @Test
    fun `总占用累加全部分类而一键清理只计可重建项`() {
        val quick = QUICK_CLEAR_CATEGORIES.first()
        val protected = StorageCategory.entries.first { it !in QUICK_CLEAR_CATEGORIES }
        val state = CacheUiState(
            usages = listOf(
                CacheUsage(quick, fileCount = 2, sizeBytes = 300L),
                CacheUsage(protected, fileCount = 1, sizeBytes = 700L),
            ),
        )

        assertEquals(1_000L, state.totalBytes)
        assertEquals(300L, state.quickClearBytes)
    }

    @Test
    fun `存在清理动作时视为正在清理`() {
        assertFalse(CacheUiState().clearing)
        assertTrue(CacheUiState(clearingAll = true).clearing)
        assertTrue(CacheUiState(clearingCategory = StorageCategory.LOG).clearing)
    }
}