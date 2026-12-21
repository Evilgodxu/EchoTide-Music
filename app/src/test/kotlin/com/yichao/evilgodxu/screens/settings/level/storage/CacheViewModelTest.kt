package com.yichao.evilgodxu.screens.settings.level.storage

import android.app.Application
import com.yichao.evilgodxu.data.cache.CacheDetail
import com.yichao.evilgodxu.data.cache.CacheUsage
import com.yichao.evilgodxu.data.cache.StorageCategory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 缓存页状态流转：刷新节流、明细竞态与清理互斥 */
@OptIn(ExperimentalCoroutinesApi::class)
class CacheViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(environment: FakeCacheEnvironment) =
        CacheViewModel(Application(), environment, dispatcher)

    @Test
    fun `刷新立即进入刷新态并在最短展示后才结束`() = runTest(dispatcher) {
        val environment = FakeCacheEnvironment().apply {
            usages = listOf(CacheUsage(StorageCategory.LOG, fileCount = 1, sizeBytes = 10L))
        }
        val viewModel = viewModel(environment)

        viewModel.refresh()
        runCurrent()

        assertTrue(viewModel.uiState.value.refreshing)
        assertEquals(environment.usages, viewModel.uiState.value.usages)
        advanceTimeBy(799)
        runCurrent()
        assertTrue(viewModel.uiState.value.refreshing)
        advanceTimeBy(1)
        runCurrent()
        assertFalse(viewModel.uiState.value.refreshing)
    }

    @Test
    fun `刷新进行中拒绝重复刷新`() = runTest(dispatcher) {
        val environment = FakeCacheEnvironment()
        val viewModel = viewModel(environment)

        viewModel.refresh()
        runCurrent()
        viewModel.refresh()
        runCurrent()

        assertEquals(1, environment.sampleCount)
    }

    @Test
    fun `清理进行中拒绝新的清理与刷新`() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        val environment = FakeCacheEnvironment().apply { clearGate = gate }
        val viewModel = viewModel(environment)

        viewModel.clearCategory(StorageCategory.LOG)
        runCurrent()
        assertEquals(StorageCategory.LOG, viewModel.uiState.value.clearingCategory)

        viewModel.clearCategory(StorageCategory.TEMP_FILE)
        viewModel.refresh()
        runCurrent()
        assertEquals(listOf(StorageCategory.LOG), environment.clearCalls)
        assertEquals(0, environment.sampleCount)

        gate.complete(Unit)
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.clearingCategory)
        assertEquals(1, environment.sampleCount)
    }

    @Test
    fun `清除不可清理分类直接忽略`() = runTest(dispatcher) {
        val environment = FakeCacheEnvironment()
        val viewModel = viewModel(environment)

        viewModel.clearCategory(StorageCategory.PLAYLIST)
        runCurrent()

        assertTrue(environment.clearCalls.isEmpty())
        assertNull(viewModel.uiState.value.clearingCategory)
    }

    @Test
    fun `切换分类后丢弃晚到的旧明细`() = runTest(dispatcher) {
        val logGate = CompletableDeferred<CacheDetail>()
        val historyGate = CompletableDeferred<CacheDetail>()
        val environment = FakeCacheEnvironment().apply {
            detailGates[StorageCategory.LOG] = logGate
            detailGates[StorageCategory.SEARCH_HISTORY] = historyGate
        }
        val viewModel = viewModel(environment)

        viewModel.toggleCategory(StorageCategory.LOG)
        runCurrent()
        viewModel.toggleCategory(StorageCategory.SEARCH_HISTORY)
        runCurrent()

        val historyDetail = CacheDetail(StorageCategory.SEARCH_HISTORY, emptyList(), totalCount = 2)
        historyGate.complete(historyDetail)
        runCurrent()
        assertEquals(historyDetail, viewModel.uiState.value.detail)

        logGate.complete(CacheDetail(StorageCategory.LOG, emptyList(), totalCount = 1))
        runCurrent()
        assertEquals(historyDetail, viewModel.uiState.value.detail)
    }

    @Test
    fun `收起分组会一并收起组内分类与明细`() = runTest(dispatcher) {
        val detail = CacheDetail(StorageCategory.LOG, emptyList(), totalCount = 1)
        val environment = FakeCacheEnvironment().apply { details[StorageCategory.LOG] = detail }
        val viewModel = viewModel(environment)

        viewModel.toggleGroup(StorageCategory.LOG.group)
        viewModel.toggleCategory(StorageCategory.LOG)
        runCurrent()
        assertTrue(StorageCategory.LOG.group in viewModel.uiState.value.expandedGroups)
        assertEquals(StorageCategory.LOG, viewModel.uiState.value.expandedCategory)
        assertEquals(detail, viewModel.uiState.value.detail)

        viewModel.toggleGroup(StorageCategory.LOG.group)

        assertFalse(StorageCategory.LOG.group in viewModel.uiState.value.expandedGroups)
        assertNull(viewModel.uiState.value.expandedCategory)
        assertNull(viewModel.uiState.value.detail)
    }

    @Test
    fun `重复点击已展开分类会收起明细`() = runTest(dispatcher) {
        val environment = FakeCacheEnvironment()
        val viewModel = viewModel(environment)

        viewModel.toggleCategory(StorageCategory.LOG)
        runCurrent()
        assertEquals(StorageCategory.LOG, viewModel.uiState.value.expandedCategory)

        viewModel.toggleCategory(StorageCategory.LOG)

        assertNull(viewModel.uiState.value.expandedCategory)
        assertNull(viewModel.uiState.value.detail)
    }

    @Test
    fun `清理当前展开分类后收起并重采样`() = runTest(dispatcher) {
        val detail = CacheDetail(StorageCategory.LOG, emptyList(), totalCount = 1)
        val environment = FakeCacheEnvironment().apply { details[StorageCategory.LOG] = detail }
        val viewModel = viewModel(environment)
        viewModel.toggleCategory(StorageCategory.LOG)
        runCurrent()

        environment.usages = listOf(CacheUsage(StorageCategory.LOG, fileCount = 0, sizeBytes = 0L))
        viewModel.clearCategory(StorageCategory.LOG)
        advanceUntilIdle()

        assertEquals(listOf(StorageCategory.LOG), environment.clearCalls)
        assertNull(viewModel.uiState.value.expandedCategory)
        assertNull(viewModel.uiState.value.detail)
        assertEquals(environment.usages, viewModel.uiState.value.usages)
    }

    @Test
    fun `一键清理清空展开分类并在完成后复位`() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        val environment = FakeCacheEnvironment().apply {
            details[StorageCategory.LOG] = CacheDetail(StorageCategory.LOG, emptyList(), totalCount = 1)
            quickClearGate = gate
        }
        val viewModel = viewModel(environment)
        viewModel.toggleCategory(StorageCategory.LOG)
        runCurrent()

        viewModel.clearQuick()
        runCurrent()
        assertTrue(viewModel.uiState.value.clearingAll)
        assertNull(viewModel.uiState.value.expandedCategory)
        assertNull(viewModel.uiState.value.detail)

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, environment.quickClearCount)
        assertFalse(viewModel.uiState.value.clearingAll)
    }
}

private class FakeCacheEnvironment : CacheEnvironment {
    var usages: List<CacheUsage> = emptyList()
    var sampleCount = 0
    var quickClearCount = 0
    val details = mutableMapOf<StorageCategory, CacheDetail>()
    val detailGates = mutableMapOf<StorageCategory, CompletableDeferred<CacheDetail>>()
    val clearCalls = mutableListOf<StorageCategory>()
    var clearGate: CompletableDeferred<Unit>? = null
    var quickClearGate: CompletableDeferred<Unit>? = null

    override fun sample(): List<CacheUsage> {
        sampleCount++
        return usages
    }

    override suspend fun detail(category: StorageCategory): CacheDetail =
        detailGates[category]?.await() ?: details[category] ?: CacheDetail(category, emptyList(), totalCount = 0)

    override suspend fun clear(category: StorageCategory): Long {
        clearCalls += category
        clearGate?.await()
        return 1L
    }

    override suspend fun clearQuick(): Long {
        quickClearCount++
        quickClearGate?.await()
        return 1L
    }

    override fun elapsedRealtime(): Long = 1_000L
}
