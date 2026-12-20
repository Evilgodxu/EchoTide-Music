package com.yichao.evilgodxu.screens.settings

import com.yichao.evilgodxu.data.music.analysis.GainBatchStage
import com.yichao.evilgodxu.data.music.analysis.GainBatchState
import com.yichao.evilgodxu.data.music.proxy.ProxySourceSpec
import com.yichao.evilgodxu.data.repository.FakeSettingsRepository
import com.yichao.evilgodxu.data.settings.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// 仓库回流、USB 乐观更新与授权回滚
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(
        repository: FakeSettingsRepository = FakeSettingsRepository(),
        environment: FakeSettingsEnvironment = FakeSettingsEnvironment(),
    ) = SettingsViewModel(repository, environment)

    @Test
    fun `版本与代理列表在初始化时取自环境`() = runTest(dispatcher) {
        val viewModel = viewModel(environment = FakeSettingsEnvironment(appVersion = "6.2.4"))

        advanceUntilIdle()

        assertEquals("6.2.4", viewModel.uiState.value.version)
        assertTrue(viewModel.uiState.value.proxySources.isEmpty())
    }

    @Test
    fun `写入主题经仓库回流更新状态`() = runTest(dispatcher) {
        val repository = FakeSettingsRepository()
        val viewModel = viewModel(repository)

        advanceUntilIdle()
        assertEquals(ThemeMode.SYSTEM, viewModel.uiState.value.themeMode)

        viewModel.setThemeMode(ThemeMode.LIGHT)
        advanceUntilIdle()

        assertEquals(ThemeMode.LIGHT, viewModel.uiState.value.themeMode)
    }

    @Test
    fun `进入页内层级后返回回到根页`() = runTest(dispatcher) {
        val viewModel = viewModel()

        advanceUntilIdle()
        assertEquals(SettingsPage.ROOT, viewModel.uiState.value.page)

        viewModel.openPage(SettingsPage.APPEARANCE)
        assertEquals(SettingsPage.APPEARANCE, viewModel.uiState.value.page)

        viewModel.backToRoot()
        assertEquals(SettingsPage.ROOT, viewModel.uiState.value.page)
    }

    @Test
    fun `播放设置写入经仓库回流更新状态`() = runTest(dispatcher) {
        val viewModel = viewModel()

        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.playback.wordByWordRendering)

        viewModel.setWordByWordRendering(false)
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.playback.wordByWordRendering)
    }

    @Test
    fun `音量增益写入经仓库回流更新状态`() = runTest(dispatcher) {
        val repository = FakeSettingsRepository()
        val viewModel = viewModel(repository)

        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.playback.volumeGain)

        viewModel.setVolumeGain(true)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.playback.volumeGain)
        assertTrue(repository.playbackSettings.first().volumeGain)
    }

    @Test
    fun `视频扫描开关落盘并触发曲库重建`() = runTest(dispatcher) {
        val repository = FakeSettingsRepository()
        val environment = FakeSettingsEnvironment()
        val viewModel = viewModel(repository, environment)

        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.playback.scanVideos)

        viewModel.setScanVideos(true)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.playback.scanVideos)
        assertTrue(repository.playbackSettings.first().scanVideos)
        assertTrue(environment.libraryRefreshRequested)
    }

    @Test
    fun `开启 USB 独占只落盘不触碰系统权限`() = runTest(dispatcher) {
        val environment = FakeSettingsEnvironment()
        val viewModel = viewModel(environment = environment)

        advanceUntilIdle()
        viewModel.setUsbExclusiveOutput(true)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.playback.usbExclusiveOutput)
        assertFalse(environment.overlayMonitorStarted)
    }

    @Test
    fun `悬浮窗未授权时置待授权并启动监控`() = runTest(dispatcher) {
        val environment = FakeSettingsEnvironment(overlayGranted = false)
        val viewModel = viewModel(environment = environment)

        advanceUntilIdle()
        viewModel.setMiniPlayerEnabled(true)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.overlayPermissionPending)
        assertTrue(environment.overlayMonitorStarted)
    }

    @Test
    fun `从悬浮窗设置页返回仍未授权则回滚开关`() = runTest(dispatcher) {
        val environment = FakeSettingsEnvironment(overlayGranted = false)
        val viewModel = viewModel(environment = environment)

        advanceUntilIdle()
        viewModel.setMiniPlayerEnabled(true)
        advanceUntilIdle()

        viewModel.onOverlaySettingsReturned()
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.overlayPermissionPending)
        assertFalse(viewModel.uiState.value.playback.miniPlayerEnabled)
        assertTrue(environment.overlayMonitorStopped)
    }

    @Test
    fun `主动关闭迷你播放器会结束监控`() = runTest(dispatcher) {
        val environment = FakeSettingsEnvironment()
        val viewModel = viewModel(environment = environment)

        advanceUntilIdle()
        viewModel.setMiniPlayerEnabled(false)
        advanceUntilIdle()

        assertTrue(environment.overlayMonitorStopped)
        assertFalse(viewModel.uiState.value.overlayPermissionPending)
    }

    @Test
    fun `同步播放未授权时置待授权并保持关闭`() = runTest(dispatcher) {
        val repository = FakeSettingsRepository()
        val environment = FakeSettingsEnvironment(notificationListenerGranted = false)
        val viewModel = viewModel(repository, environment)

        advanceUntilIdle()
        viewModel.setSyncPlaybackEnabled(true)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.notificationListenerPermissionPending)
        assertTrue(environment.notificationListenerMonitorStarted)
        assertFalse(viewModel.uiState.value.playback.syncPlaybackEnabled)
        assertFalse(repository.playbackSettings.first().syncPlaybackEnabled)
    }

    @Test
    fun `通知使用权返回已授权则自动开启同步播放`() = runTest(dispatcher) {
        val repository = FakeSettingsRepository()
        val environment = FakeSettingsEnvironment(notificationListenerGranted = false)
        val viewModel = viewModel(repository, environment)

        advanceUntilIdle()
        viewModel.setSyncPlaybackEnabled(true)
        advanceUntilIdle()
        environment.notificationListenerGranted = true
        viewModel.onNotificationListenerSettingsReturned()
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.notificationListenerPermissionPending)
        assertTrue(environment.notificationListenerMonitorStopped)
        assertTrue(viewModel.uiState.value.playback.syncPlaybackEnabled)
        assertTrue(repository.playbackSettings.first().syncPlaybackEnabled)
        assertFalse(viewModel.uiState.value.syncPermissionDeniedNotice)
    }

    @Test
    fun `通知使用权返回未授权则保持关闭并提示`() = runTest(dispatcher) {
        val repository = FakeSettingsRepository()
        val environment = FakeSettingsEnvironment(notificationListenerGranted = false)
        val viewModel = viewModel(repository, environment)

        advanceUntilIdle()
        viewModel.setSyncPlaybackEnabled(true)
        advanceUntilIdle()
        viewModel.onNotificationListenerSettingsReturned()
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.notificationListenerPermissionPending)
        assertFalse(viewModel.uiState.value.playback.syncPlaybackEnabled)
        assertFalse(repository.playbackSettings.first().syncPlaybackEnabled)
        assertTrue(viewModel.uiState.value.syncPermissionDeniedNotice)

        viewModel.consumeSyncPermissionDeniedNotice()
        assertFalse(viewModel.uiState.value.syncPermissionDeniedNotice)
    }

    @Test
    fun `已授权时同步播放直接开启并可主动关闭`() = runTest(dispatcher) {
        val repository = FakeSettingsRepository()
        val environment = FakeSettingsEnvironment(notificationListenerGranted = true)
        val viewModel = viewModel(repository, environment)

        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.playback.syncPlaybackEnabled)

        viewModel.setSyncPlaybackEnabled(true)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.playback.syncPlaybackEnabled)
        assertTrue(repository.playbackSettings.first().syncPlaybackEnabled)
        assertFalse(environment.notificationListenerMonitorStarted)

        viewModel.setSyncPlaybackEnabled(false)
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.playback.syncPlaybackEnabled)
        assertFalse(repository.playbackSettings.first().syncPlaybackEnabled)
        assertTrue(environment.notificationListenerMonitorStopped)
    }

    @Test
    fun `导入失败时置位提示`() = runTest(dispatcher) {
        val environment = FakeSettingsEnvironment(
            importResult = ProxyImportMessage(text = "格式不支持", failed = true),
        )
        val viewModel = viewModel(environment = environment)

        advanceUntilIdle()
        viewModel.importProxySource("not-a-source")

        advanceUntilIdle()

        assertEquals("格式不支持", viewModel.uiState.value.proxyImportMessage)
        assertTrue(viewModel.uiState.value.proxyImportFailed)
    }

    @Test
    fun `清除导入提示后状态归零`() = runTest(dispatcher) {
        val environment = FakeSettingsEnvironment(
            importResult = ProxyImportMessage(text = "格式不支持", failed = true),
        )
        val viewModel = viewModel(environment = environment)

        advanceUntilIdle()
        viewModel.importProxySource("not-a-source")
        advanceUntilIdle()

        viewModel.clearProxyImportMessage()

        assertNull(viewModel.uiState.value.proxyImportMessage)
        assertFalse(viewModel.uiState.value.proxyImportFailed)
    }

    @Test
    fun `外部存储变化会刷新代理列表`() = runTest(dispatcher) {
        val environment = FakeSettingsEnvironment()
        val viewModel = viewModel(environment = environment)

        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.proxySources.isEmpty())

        environment.setSources(
            listOf(
                ProxySourceSpec(
                    name = "示例音源",
                    version = "1",
                    author = "",
                    homepage = "",
                    description = "",
                    platforms = emptyMap(),
                    rawJson = "{}",
                ),
            ),
        )
        advanceUntilIdle()

        assertEquals(1, viewModel.uiState.value.proxySources.size)
    }

    @Test
    fun `缓存占用在初始化时采样`() = runTest(dispatcher) {
        val viewModel = viewModel(environment = FakeSettingsEnvironment(cacheBytes = 2048L))

        advanceUntilIdle()

        assertEquals(2048L, viewModel.uiState.value.cacheTotalBytes)
    }

    @Test
    fun `批量增益的打开与收起透传到环境`() = runTest(dispatcher) {
        val environment = FakeSettingsEnvironment()
        val viewModel = viewModel(environment = environment)

        advanceUntilIdle()
        viewModel.openGainBatch()
        advanceUntilIdle()

        assertTrue(environment.gainBatchOpened)
        assertTrue(viewModel.uiState.value.gainBatch.visible)

        viewModel.dismissGainBatch()
        advanceUntilIdle()

        assertTrue(environment.gainBatchDismissed)
        assertFalse(viewModel.uiState.value.gainBatch.visible)
    }

    @Test
    fun `批量增益进度随环境状态回流`() = runTest(dispatcher) {
        val environment = FakeSettingsEnvironment()
        val viewModel = viewModel(environment = environment)

        advanceUntilIdle()
        environment.setGainBatch(
            GainBatchState(
                visible = true,
                stage = GainBatchStage.RUNNING,
                total = 10,
                done = 4,
                currentTitle = "示例曲目",
            ),
        )
        advanceUntilIdle()

        val state = viewModel.uiState.value.gainBatch
        assertTrue(state.running)
        assertEquals(0.4f, state.fraction)
        assertEquals("示例曲目", state.currentTitle)
    }
}
