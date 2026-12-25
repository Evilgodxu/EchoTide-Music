package com.yichao.evilgodxu.screens.settings.level.storage

import android.app.Application
import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.yichao.evilgodxu.data.cache.CacheDetail
import com.yichao.evilgodxu.data.cache.CacheInventory
import com.yichao.evilgodxu.data.cache.CacheUsage
import com.yichao.evilgodxu.data.cache.StorageCategory
import com.yichao.evilgodxu.data.cache.StorageGroup
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// 刷新提示最短展示 800ms
private const val MIN_REFRESH_MS = 800L

/** 缓存页平台能力出口，ViewModel 不直接触碰文件与系统时钟 */
internal interface CacheEnvironment {
    fun sample(): List<CacheUsage>

    suspend fun detail(category: StorageCategory): CacheDetail

    suspend fun clear(category: StorageCategory): Long

    suspend fun clearQuick(): Long

    fun elapsedRealtime(): Long
}

internal class AndroidCacheEnvironment(private val context: Context) : CacheEnvironment {
    override fun sample(): List<CacheUsage> = CacheInventory.sample(context)

    override suspend fun detail(category: StorageCategory): CacheDetail = CacheInventory.detail(context, category)

    override suspend fun clear(category: StorageCategory): Long = CacheInventory.clear(context, category)

    override suspend fun clearQuick(): Long = CacheInventory.clearQuick(context)

    override fun elapsedRealtime(): Long = SystemClock.elapsedRealtime()
}

class CacheViewModel internal constructor(
    application: Application,
    private val environment: CacheEnvironment,
    private val ioDispatcher: CoroutineDispatcher,
) : AndroidViewModel(application) {

    constructor(application: Application) : this(
        application = application,
        environment = AndroidCacheEnvironment(application),
        ioDispatcher = Dispatchers.IO,
    )

    private val _uiState = MutableStateFlow(CacheUiState())
    val uiState: StateFlow<CacheUiState> = _uiState.asStateFlow()

    // 重采样：进入与下拉刷新共用
    fun refresh() {
        if (_uiState.value.refreshing || _uiState.value.clearing) return
        _uiState.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            try {
                val startedAt = environment.elapsedRealtime()
                sampleUsage()
                // 补足最短时长，避免提示未展开即收起
                val remaining = MIN_REFRESH_MS - (environment.elapsedRealtime() - startedAt)
                if (remaining > 0) delay(remaining)
            } finally {
                _uiState.update { it.copy(refreshing = false) }
            }
        }
    }

    // 分组展开与收起，收起时连带关掉组内明细
    fun toggleGroup(group: StorageGroup) {
        val expanded = _uiState.value.expandedGroups
        val closing = group in expanded
        _uiState.update { state ->
            val category = state.expandedCategory
            state.copy(
                expandedGroups = if (closing) expanded - group else expanded + group,
                expandedCategory = category?.takeUnless { closing && it.group == group },
                detail = state.detail?.takeUnless { closing && it.category.group == group },
            )
        }
    }

    // 分类行：展开则取明细，再点收起
    fun toggleCategory(category: StorageCategory) {
        if (_uiState.value.expandedCategory == category) {
            _uiState.update { it.copy(expandedCategory = null, detail = null) }
            return
        }
        _uiState.update { it.copy(expandedCategory = category, detail = null) }
        viewModelScope.launch {
            val detail = withContext(ioDispatcher) { environment.detail(category) }
            // 期间换了分类就丢弃这次结果
            _uiState.update { if (it.expandedCategory == category) it.copy(detail = detail) else it }
        }
    }

    // 单类清理：仅可清理分类，结束后重采样
    fun clearCategory(category: StorageCategory) {
        if (!category.clearable || _uiState.value.clearing) return
        _uiState.update { it.copy(clearingCategory = category) }
        viewModelScope.launch {
            try {
                withContext(ioDispatcher) { environment.clear(category) }
                sampleUsage()
                // 清空的分类收起明细
                _uiState.update { state ->
                    if (state.expandedCategory == category) state.copy(expandedCategory = null, detail = null) else state
                }
            } finally {
                _uiState.update { it.copy(clearingCategory = null) }
            }
        }
    }

    // 一键清理：清日志、更新包、搜索记录与未登记文件
    fun clearQuick() {
        if (_uiState.value.clearing) return
        _uiState.update { it.copy(clearingAll = true, expandedCategory = null, detail = null) }
        viewModelScope.launch {
            try {
                withContext(ioDispatcher) { environment.clearQuick() }
                sampleUsage()
            } finally {
                _uiState.update { it.copy(clearingAll = false) }
            }
        }
    }

    // 目录遍历切到 IO 线程
    private suspend fun sampleUsage() {
        val usages = withContext(ioDispatcher) { environment.sample() }
        _uiState.update { it.copy(usages = usages) }
    }
}
