package com.yichao.evilgodxu.screens.home.component.player

import com.yichao.evilgodxu.data.music.model.MusicTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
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

/** 竖屏歌曲信息区状态持有者：长按菜单、重命名表单与写回流转 */
@OptIn(ExperimentalCoroutinesApi::class)
class PortraitTrackInfoViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun track(id: Long, title: String = "晴天", artist: String = "周杰伦") = MusicTrack(
        id = id,
        path = "/music/$id.flac",
        audioUri = "file:///music/$id.flac",
        title = title,
        artist = artist,
        duration = 1_000L,
        albumId = 1L,
    )

    @Test
    fun `长按标题以当前曲目标题弹出菜单`() = runTest(dispatcher) {
        val source = FakePortraitTrackInfoSource().apply {
            replaceDisplayTrack(track(9L, title = "预览", artist = "别人"))
        }
        val viewModel = PortraitTrackInfoViewModel(source)
        runCurrent()

        viewModel.onTitleLongPress()
        runCurrent()

        val state = viewModel.uiState.value
        assertTrue(state.menuVisible)
        assertEquals("晴天", state.menuText)
        assertTrue(state.menuIsTitle)
    }

    @Test
    fun `无当前曲目时长按不弹菜单`() = runTest(dispatcher) {
        val source = FakePortraitTrackInfoSource().apply { replaceCurrentTrack(null) }
        val viewModel = PortraitTrackInfoViewModel(source)
        runCurrent()

        viewModel.onTitleLongPress()
        viewModel.onArtistLongPress()
        runCurrent()

        assertFalse(viewModel.uiState.value.menuVisible)
    }

    @Test
    fun `长按艺术家长按菜单以艺术家为内容，空艺术家不弹`() = runTest(dispatcher) {
        val source = FakePortraitTrackInfoSource()
        val viewModel = PortraitTrackInfoViewModel(source)
        runCurrent()

        viewModel.onArtistLongPress()
        runCurrent()
        assertTrue(viewModel.uiState.value.menuVisible)
        assertEquals("周杰伦", viewModel.uiState.value.menuText)
        assertFalse(viewModel.uiState.value.menuIsTitle)

        viewModel.onDismissMenu()
        source.replaceCurrentTrack(track(1L, artist = ""))
        runCurrent()
        viewModel.onArtistLongPress()
        runCurrent()
        assertFalse(viewModel.uiState.value.menuVisible)
    }

    @Test
    fun `重命名请求带入菜单文本并关闭菜单`() = runTest(dispatcher) {
        val source = FakePortraitTrackInfoSource()
        val viewModel = PortraitTrackInfoViewModel(source)
        runCurrent()
        viewModel.onTitleLongPress()

        viewModel.onRenameRequest()
        runCurrent()

        val state = viewModel.uiState.value
        assertFalse(state.menuVisible)
        assertTrue(state.renameVisible)
        assertTrue(state.renameIsTitle)
        assertEquals("晴天", state.renameInitialValue)
    }

    @Test
    fun `确认重命名标题先改内存再写文件`() = runTest(dispatcher) {
        val source = FakePortraitTrackInfoSource()
        val viewModel = PortraitTrackInfoViewModel(source)
        runCurrent()
        viewModel.onTitleLongPress()
        viewModel.onRenameRequest()

        viewModel.onRenameConfirm("新标题")
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.renameVisible)
        assertEquals("新标题", source.renamed.single().title)
        assertEquals("周杰伦", source.renamed.single().artist)
        assertEquals(Triple(1L, "新标题", "周杰伦"), source.writes.single())
    }

    @Test
    fun `确认重命名艺术家只改艺术家`() = runTest(dispatcher) {
        val source = FakePortraitTrackInfoSource()
        val viewModel = PortraitTrackInfoViewModel(source)
        runCurrent()
        viewModel.onArtistLongPress()
        viewModel.onRenameRequest()

        viewModel.onRenameConfirm("新歌手")
        advanceUntilIdle()

        assertEquals("晴天", source.renamed.single().title)
        assertEquals("新歌手", source.renamed.single().artist)
        assertEquals(Triple(1L, "晴天", "新歌手"), source.writes.single())
    }

    @Test
    fun `曲目已切换时确认重命名被忽略`() = runTest(dispatcher) {
        val source = FakePortraitTrackInfoSource()
        val viewModel = PortraitTrackInfoViewModel(source)
        runCurrent()
        viewModel.onTitleLongPress()
        viewModel.onRenameRequest()

        source.replaceCurrentTrack(track(2L))
        viewModel.onRenameConfirm("新标题")
        advanceUntilIdle()

        assertTrue(source.renamed.isEmpty())
        assertTrue(source.writes.isEmpty())
        assertFalse(viewModel.uiState.value.renameVisible)
    }

    @Test
    fun `取消重命名只收起表单`() = runTest(dispatcher) {
        val source = FakePortraitTrackInfoSource()
        val viewModel = PortraitTrackInfoViewModel(source)
        runCurrent()
        viewModel.onTitleLongPress()
        viewModel.onRenameRequest()

        viewModel.onRenameCancel()
        runCurrent()

        assertFalse(viewModel.uiState.value.renameVisible)
        assertTrue(source.renamed.isEmpty())
    }
}

private class FakePortraitTrackInfoSource : PortraitTrackInfoSource {
    private val _state = MutableStateFlow(PortraitTrackInfoUiState(currentTrack = stateTrack()))
    val renamed = mutableListOf<MusicTrack>()
    val writes = mutableListOf<Triple<Long, String, String>>()

    override fun snapshot(): PortraitTrackInfoUiState = _state.value

    override fun observe(): Flow<PortraitTrackInfoUiState> = _state

    fun replaceDisplayTrack(track: MusicTrack?) {
        _state.value = _state.value.copy(displayTrack = track)
    }

    fun replaceCurrentTrack(track: MusicTrack?) {
        _state.value = _state.value.copy(currentTrack = track)
    }

    override fun renameTrack(updated: MusicTrack) {
        renamed += updated
    }

    override suspend fun writeTitleArtist(original: MusicTrack, title: String, artist: String) {
        writes += Triple(original.id, title, artist)
    }

    private companion object {
        fun stateTrack() = MusicTrack(
            id = 1L,
            path = "/music/1.flac",
            audioUri = "file:///music/1.flac",
            title = "晴天",
            artist = "周杰伦",
            duration = 1_000L,
            albumId = 1L,
        )
    }
}