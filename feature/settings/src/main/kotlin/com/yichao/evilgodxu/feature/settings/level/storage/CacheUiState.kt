package com.yichao.evilgodxu.feature.settings.level.storage

import com.yichao.evilgodxu.core.data.cache.CacheDetail
import com.yichao.evilgodxu.core.data.cache.CacheUsage
import com.yichao.evilgodxu.core.data.cache.QUICK_CLEAR_CATEGORIES
import com.yichao.evilgodxu.core.data.cache.StorageCategory
import com.yichao.evilgodxu.core.data.cache.StorageGroup

internal data class CacheUiState(
    // 各类缓存占用，进入与刷新时采样
    val usages: List<CacheUsage> = emptyList(),
    // 展开的分组；默认全部收起，进页面先看总量
    val expandedGroups: Set<StorageGroup> = emptySet(),
    // 正在看明细的分类，同时只开一个
    val expandedCategory: StorageCategory? = null,
    // 当前分类的文件明细
    val detail: CacheDetail? = null,
    // 采样中，阻断重复采样
    val refreshing: Boolean = false,
    // 正在清理的分类；清全部时为空
    val clearingCategory: StorageCategory? = null,
    // 清全部进行中
    val clearingAll: Boolean = false,
) {
    val totalBytes: Long get() = usages.sumOf { it.sizeBytes }

    // 一键清理覆盖日志、更新包、搜索记录与未登记文件
    val quickClearBytes: Long
        get() = usages.filter { it.category in QUICK_CLEAR_CATEGORIES }.sumOf { it.sizeBytes }

    val clearing: Boolean get() = clearingAll || clearingCategory != null
}
