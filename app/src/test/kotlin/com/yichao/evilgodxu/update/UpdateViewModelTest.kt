package com.yichao.evilgodxu.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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

/** 更新状态流转：冷启动恢复、变体选择、检查提示与下载安装态 */
@OptIn(ExperimentalCoroutinesApi::class)
class UpdateViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun pendingUpdate(includeFull: Boolean = true): UpdateInfo {
        val packages = mutableListOf(
            UpdatePackage(UpdateVariant.Standard, "https://example.com/std.apk", "aa"),
        )
        if (includeFull) {
            packages += UpdatePackage(UpdateVariant.Full, "https://example.com/full.apk", "bb")
        }
        return UpdateInfo(latestVersion = "9.9.9", changelog = "更新说明", packages = packages)
    }

    private fun viewModel(gateway: FakeUpdateGateway, defaultVariant: UpdateVariant = UpdateVariant.Standard) =
        UpdateViewModel(gateway, defaultVariant)

    @Test
    fun `初始化恢复待更新并按默认变体选择可用安装包`() = runTest(dispatcher) {
        val pending = pendingUpdate()
        val gateway = FakeUpdateGateway().apply { this.pending = pending }
        val viewModel = viewModel(gateway, defaultVariant = UpdateVariant.Full)
        advanceUntilIdle()

        assertEquals(pending, viewModel.updateInfo.value)
        assertEquals(UpdateVariant.Full, viewModel.selectedVariant.value)
        assertTrue(viewModel.showUpdateDialog.value)
    }

    @Test
    fun `恢复单包待更新时保持默认变体且不自动串包`() = runTest(dispatcher) {
        val gateway = FakeUpdateGateway().apply { pending = pendingUpdate(includeFull = false) }
        val viewModel = viewModel(gateway, defaultVariant = UpdateVariant.Full)
        advanceUntilIdle()

        assertEquals(UpdateVariant.Full, viewModel.selectedVariant.value)
        viewModel.downloadAndInstall()
        advanceUntilIdle()
        assertEquals(0, gateway.downloadCalls)

        viewModel.selectVariant(UpdateVariant.Standard)
        viewModel.downloadAndInstall()
        advanceUntilIdle()

        assertEquals(UpdateVariant.Standard, gateway.lastDownloadVariant)
        assertEquals(1, gateway.downloadCalls)
    }

    @Test
    fun `用户切换变体后下载使用所选变体`() = runTest(dispatcher) {
        val gateway = FakeUpdateGateway().apply { pending = pendingUpdate() }
        val viewModel = viewModel(gateway, defaultVariant = UpdateVariant.Standard)
        advanceUntilIdle()

        viewModel.selectVariant(UpdateVariant.Full)
        assertEquals(UpdateVariant.Full, viewModel.selectedVariant.value)

        viewModel.downloadAndInstall()
        advanceUntilIdle()

        assertEquals(UpdateVariant.Full, gateway.lastDownloadVariant)
        assertEquals(DownloadState.Success, viewModel.downloadState.value)
    }

    @Test
    fun `附件缺少所选变体时 selectVariant 不生效`() = runTest(dispatcher) {
        val gateway = FakeUpdateGateway().apply { pending = pendingUpdate(includeFull = false) }
        val viewModel = viewModel(gateway, defaultVariant = UpdateVariant.Standard)
        advanceUntilIdle()

        viewModel.selectVariant(UpdateVariant.Full)
        viewModel.downloadAndInstall()
        advanceUntilIdle()

        assertEquals(UpdateVariant.Standard, gateway.lastDownloadVariant)
    }

    @Test
    fun `手动改选后新检查结果默认选中当前安装变体`() = runTest(dispatcher) {
        val gateway = FakeUpdateGateway().apply {
            pending = pendingUpdate()
            checkResult = pendingUpdate()
        }
        val viewModel = viewModel(gateway, defaultVariant = UpdateVariant.Standard)
        advanceUntilIdle()
        viewModel.selectVariant(UpdateVariant.Full)
        assertEquals(UpdateVariant.Full, viewModel.selectedVariant.value)

        viewModel.checkForUpdate(force = true)
        advanceUntilIdle()

        assertEquals(UpdateVariant.Standard, viewModel.selectedVariant.value)
    }

    @Test
    fun `下载抛取消异常时不转成失败态`() = runTest(dispatcher) {
        val gateway = FakeUpdateGateway().apply {
            pending = pendingUpdate()
            downloadCancels = true
        }
        val viewModel = viewModel(gateway, defaultVariant = UpdateVariant.Standard)
        advanceUntilIdle()

        viewModel.downloadAndInstall()
        advanceUntilIdle()

        assertFalse(viewModel.downloadState.value is DownloadState.Failed)
        assertTrue(viewModel.showUpdateDialog.value)
    }

    @Test
    fun `下载进行中重复点击与切换变体均被忽略`() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        val gateway = FakeUpdateGateway().apply {
            pending = pendingUpdate()
            downloadGate = gate
        }
        val viewModel = viewModel(gateway, defaultVariant = UpdateVariant.Standard)
        advanceUntilIdle()

        viewModel.downloadAndInstall()
        runCurrent()
        viewModel.selectVariant(UpdateVariant.Full)
        viewModel.downloadAndInstall()
        runCurrent()

        assertEquals(UpdateVariant.Standard, viewModel.selectedVariant.value)
        assertEquals(1, gateway.downloadCalls)

        gate.complete(Unit)
        advanceUntilIdle()
    }

    @Test
    fun `没有待更新时保持空闲`() = runTest(dispatcher) {
        val viewModel = viewModel(FakeUpdateGateway())
        advanceUntilIdle()

        assertNull(viewModel.updateInfo.value)
        assertFalse(viewModel.showUpdateDialog.value)
        assertEquals(DownloadState.Idle, viewModel.downloadState.value)
    }

    @Test
    fun `检查发现新版本时展示更新信息与对话框`() = runTest(dispatcher) {
        val info = pendingUpdate()
        val gateway = FakeUpdateGateway().apply { checkResult = info }
        val viewModel = viewModel(gateway)
        advanceUntilIdle()

        viewModel.checkForUpdate(force = true)
        advanceUntilIdle()

        assertEquals(info, viewModel.updateInfo.value)
        assertTrue(viewModel.showUpdateDialog.value)
        assertEquals(true, gateway.checkForce)
    }

    @Test
    fun `自动检查无更新时保持静默`() = runTest(dispatcher) {
        val messages = mutableListOf<UpdateViewModel.CheckFeedback>()
        val gateway = FakeUpdateGateway()
        val viewModel = viewModel(gateway)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.messages.collect { messages += it }
        }
        advanceUntilIdle()

        viewModel.checkForUpdate(force = false)
        advanceUntilIdle()

        assertEquals(1, gateway.checkCalls)
        assertTrue(messages.isEmpty())
        assertFalse(viewModel.showUpdateDialog.value)
    }

    @Test
    fun `手动检查无更新时提示已是最新`() = runTest(dispatcher) {
        val messages = mutableListOf<UpdateViewModel.CheckFeedback>()
        val gateway = FakeUpdateGateway()
        val viewModel = viewModel(gateway)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.messages.collect { messages += it }
        }
        advanceUntilIdle()

        viewModel.checkForUpdate(force = true)
        advanceUntilIdle()

        assertEquals(listOf(UpdateViewModel.CheckFeedback.UP_TO_DATE), messages)
    }

    @Test
    fun `手动检查失败时提示错误`() = runTest(dispatcher) {
        val messages = mutableListOf<UpdateViewModel.CheckFeedback>()
        val gateway = FakeUpdateGateway().apply { checkFails = true }
        val viewModel = viewModel(gateway)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.messages.collect { messages += it }
        }
        advanceUntilIdle()

        viewModel.checkForUpdate(force = true)
        advanceUntilIdle()

        assertEquals(listOf(UpdateViewModel.CheckFeedback.ERROR), messages)
        assertFalse(viewModel.showUpdateDialog.value)
    }

    @Test
    fun `下载进度与成功状态流转`() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        val gateway = FakeUpdateGateway().apply {
            pending = pendingUpdate()
            progressSteps = listOf(0.5f)
            downloadGate = gate
        }
        val viewModel = viewModel(gateway)
        advanceUntilIdle()

        viewModel.downloadAndInstall()
        runCurrent()
        assertEquals(DownloadState.Downloading(0.5f), viewModel.downloadState.value)
        assertTrue(viewModel.showUpdateDialog.value)

        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(DownloadState.Success, viewModel.downloadState.value)
        assertFalse(viewModel.showUpdateDialog.value)
    }

    @Test
    fun `下载返回失败时进入失败态且保留对话框`() = runTest(dispatcher) {
        val gateway = FakeUpdateGateway().apply {
            pending = pendingUpdate()
            downloadResult = false
        }
        val viewModel = viewModel(gateway)
        advanceUntilIdle()

        viewModel.downloadAndInstall()
        advanceUntilIdle()

        assertEquals(DownloadState.Failed, viewModel.downloadState.value)
        assertTrue(viewModel.showUpdateDialog.value)
    }

    @Test
    fun `下载进度负数时立即落入失败态`() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        val gateway = FakeUpdateGateway().apply {
            pending = pendingUpdate()
            progressSteps = listOf(-1f)
            downloadResult = false
            downloadGate = gate
        }
        val viewModel = viewModel(gateway)
        advanceUntilIdle()

        viewModel.downloadAndInstall()
        runCurrent()
        assertEquals(DownloadState.Failed, viewModel.downloadState.value)

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(DownloadState.Failed, viewModel.downloadState.value)
        assertTrue(viewModel.showUpdateDialog.value)
    }

    @Test
    fun `下载抛异常时转为失败态`() = runTest(dispatcher) {
        val gateway = FakeUpdateGateway().apply {
            pending = pendingUpdate()
            downloadThrows = true
        }
        val viewModel = viewModel(gateway)
        advanceUntilIdle()

        viewModel.downloadAndInstall()
        advanceUntilIdle()

        assertEquals(DownloadState.Failed, viewModel.downloadState.value)
        assertTrue(viewModel.showUpdateDialog.value)
    }

    @Test
    fun `关闭对话框清空下载态并清除待更新与选择`() = runTest(dispatcher) {
        val gateway = FakeUpdateGateway().apply { pending = pendingUpdate() }
        val viewModel = viewModel(gateway, defaultVariant = UpdateVariant.Standard)
        advanceUntilIdle()
        viewModel.selectVariant(UpdateVariant.Full)

        viewModel.dismissUpdateDialog()
        assertFalse(viewModel.showUpdateDialog.value)
        assertEquals(DownloadState.Idle, viewModel.downloadState.value)
        assertEquals(UpdateVariant.Standard, viewModel.selectedVariant.value)
        advanceUntilIdle()

        assertEquals(1, gateway.clearCalls)
    }

    @Test
    fun `没有更新信息时下载入口直接忽略`() = runTest(dispatcher) {
        val gateway = FakeUpdateGateway()
        val viewModel = viewModel(gateway)
        advanceUntilIdle()

        viewModel.downloadAndInstall()
        advanceUntilIdle()

        assertEquals(0, gateway.downloadCalls)
        assertEquals(DownloadState.Idle, viewModel.downloadState.value)
    }
}

private class FakeUpdateGateway : UpdateGateway {
    var pending: UpdateInfo? = null
    var checkResult: UpdateInfo? = null
    var checkFails = false
    var downloadResult = true
    var downloadThrows = false
    var downloadCancels = false
    var downloadGate: CompletableDeferred<Unit>? = null
    var progressSteps: List<Float> = emptyList()
    var checkCalls = 0
    var checkForce: Boolean? = null
    var downloadCalls = 0
    var lastDownloadVariant: UpdateVariant? = null
    var clearCalls = 0

    override suspend fun readPending(): UpdateInfo? = pending

    override suspend fun checkForUpdate(force: Boolean, onError: (Exception) -> Unit): UpdateInfo? {
        checkCalls++
        checkForce = force
        if (checkFails) {
            onError(IllegalStateException("check failed"))
            return null
        }
        return checkResult
    }

    override suspend fun downloadAndInstall(
        info: UpdateInfo,
        variant: UpdateVariant,
        onProgress: (Float) -> Unit,
    ): Boolean {
        downloadCalls++
        lastDownloadVariant = variant
        progressSteps.forEach(onProgress)
        downloadGate?.await()
        if (downloadCancels) throw CancellationException("download cancelled")
        if (downloadThrows) throw IllegalStateException("download failed")
        return downloadResult
    }

    override suspend fun clearPending() {
        clearCalls++
    }
}
