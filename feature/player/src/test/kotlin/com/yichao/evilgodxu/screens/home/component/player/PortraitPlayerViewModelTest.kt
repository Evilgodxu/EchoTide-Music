package com.yichao.evilgodxu.screens.home.component.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 竖屏播放页状态持有者：歌词长按菜单与本地歌词导入；文件句柄用字符串替代 Uri 以便 JVM 构造 */
@OptIn(ExperimentalCoroutinesApi::class)
class PortraitPlayerViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `初始状态取源当前快照且菜单与横幅关闭`() = runTest(dispatcher) {
        val source = FakePortraitPlayerSource().apply { replaceTrack(1L) }
        val viewModel = PortraitPlayerViewModel(source)
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals(1L, state.currentTrackId)
        assertFalse(state.lyricsMenuVisible)
        assertFalse(state.lyricsImportFailed)
    }

    @Test
    fun `源切换曲目后界面状态同步更新且保留菜单态`() = runTest(dispatcher) {
        val source = FakePortraitPlayerSource().apply { replaceTrack(1L) }
        val viewModel = PortraitPlayerViewModel(source)
        runCurrent()
        viewModel.onOpenLyricsMenu()
        runCurrent()

        source.replaceTrack(2L)
        runCurrent()

        assertEquals(2L, viewModel.uiState.value.currentTrackId)
        assertTrue(viewModel.uiState.value.lyricsMenuVisible)
    }

    @Test
    fun `有当前曲目时长按歌词弹出菜单`() = runTest(dispatcher) {
        val source = FakePortraitPlayerSource().apply { replaceTrack(1L) }
        val viewModel = PortraitPlayerViewModel(source)
        runCurrent()

        viewModel.onOpenLyricsMenu()
        runCurrent()

        assertTrue(viewModel.uiState.value.lyricsMenuVisible)
    }

    @Test
    fun `无当前曲目时长按歌词不弹菜单`() = runTest(dispatcher) {
        val source = FakePortraitPlayerSource()
        val viewModel = PortraitPlayerViewModel(source)
        runCurrent()

        viewModel.onOpenLyricsMenu()
        runCurrent()

        assertFalse(viewModel.uiState.value.lyricsMenuVisible)
    }

    @Test
    fun `收起菜单后不再显示`() = runTest(dispatcher) {
        val source = FakePortraitPlayerSource().apply { replaceTrack(1L) }
        val viewModel = PortraitPlayerViewModel(source)
        runCurrent()
        viewModel.onOpenLyricsMenu()
        runCurrent()

        viewModel.onDismissLyricsMenu()
        runCurrent()

        assertFalse(viewModel.uiState.value.lyricsMenuVisible)
    }

    @Test
    fun `选中本地歌词后为当前曲目应用且成功不留横幅`() = runTest(dispatcher) {
        val source = FakePortraitPlayerSource().apply { replaceTrack(3L) }
        val viewModel = PortraitPlayerViewModel(source)
        runCurrent()

        viewModel.onLocalLyricsPicked("content://lyrics/3.lrc")
        runCurrent()

        assertEquals(listOf(3L to "content://lyrics/3.lrc"), source.applyCalls)
        assertFalse(viewModel.uiState.value.lyricsImportFailed)
    }

    @Test
    fun `本地歌词应用失败时显示失败横幅`() = runTest(dispatcher) {
        val source = FakePortraitPlayerSource().apply {
            replaceTrack(3L)
            applyResult = { _, _ -> false }
        }
        val viewModel = PortraitPlayerViewModel(source)
        runCurrent()

        viewModel.onLocalLyricsPicked("content://lyrics/bad.lrc")
        runCurrent()

        assertEquals(1, source.applyCalls.size)
        assertTrue(viewModel.uiState.value.lyricsImportFailed)
    }

    @Test
    fun `再次导入成功清掉旧的失败横幅`() = runTest(dispatcher) {
        val source = FakePortraitPlayerSource().apply {
            replaceTrack(3L)
            applyResult = { _, _ -> false }
        }
        val viewModel = PortraitPlayerViewModel(source)
        runCurrent()
        viewModel.onLocalLyricsPicked("content://lyrics/bad.lrc")
        runCurrent()
        assertTrue(viewModel.uiState.value.lyricsImportFailed)

        source.applyResult = { _, _ -> true }
        viewModel.onLocalLyricsPicked("content://lyrics/good.lrc")
        runCurrent()

        assertFalse(viewModel.uiState.value.lyricsImportFailed)
    }

    @Test
    fun `无当前曲目时不应用本地歌词`() = runTest(dispatcher) {
        val source = FakePortraitPlayerSource()
        val viewModel = PortraitPlayerViewModel(source)
        runCurrent()

        viewModel.onLocalLyricsPicked("content://lyrics/1.lrc")
        runCurrent()

        assertTrue(source.applyCalls.isEmpty())
        assertFalse(viewModel.uiState.value.lyricsImportFailed)
    }

    @Test
    fun `关闭失败横幅后不再显示`() = runTest(dispatcher) {
        val source = FakePortraitPlayerSource().apply {
            replaceTrack(3L)
            applyResult = { _, _ -> false }
        }
        val viewModel = PortraitPlayerViewModel(source)
        runCurrent()
        viewModel.onLocalLyricsPicked("content://lyrics/bad.lrc")
        runCurrent()

        viewModel.onImportFailedDismissed()
        runCurrent()

        assertFalse(viewModel.uiState.value.lyricsImportFailed)
    }
}

private class FakePortraitPlayerSource : PortraitPlayerSource<String> {
    val state = MutableStateFlow(PortraitPlayerUiState())
    val applyCalls = mutableListOf<Pair<Long, String>>()
    var applyResult: (Long, String) -> Boolean = { _, _ -> true }

    fun replaceTrack(id: Long?) {
        state.value = state.value.copy(currentTrackId = id)
    }

    override fun snapshot(): PortraitPlayerUiState = state.value

    override fun observe(): Flow<PortraitPlayerUiState> = state

    override suspend fun applyLocalLyrics(trackId: Long, file: String): Boolean {
        applyCalls += trackId to file
        return applyResult(trackId, file)
    }
}