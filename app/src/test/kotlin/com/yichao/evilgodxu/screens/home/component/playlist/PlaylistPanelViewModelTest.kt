package com.yichao.evilgodxu.screens.home.component.playlist

import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.playlist.Playlist
import com.yichao.evilgodxu.data.playlist.PlaylistGroup
import com.yichao.evilgodxu.data.playlist.SmartPlaylistType
import com.yichao.evilgodxu.theme.AppMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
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

/** 歌单面板状态持有者：页面栈下钻/回退、隐藏复位与三个歌单管理弹窗 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaylistPanelViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun playlist(id: Long, name: String = "歌单$id") = Playlist(
        id = id,
        name = name,
        trackIds = listOf(1L),
        createdAt = 0L,
    )

    private fun track(id: Long) = MusicTrack(
        id = id,
        path = "/music/$id.flac",
        audioUri = "file:///music/$id.flac",
        title = "曲目$id",
        artist = "歌手",
        duration = 1_000L,
        albumId = 1L,
    )

    private val albumGroup = PlaylistGroup(key = "album:1", name = "专辑A", trackIds = listOf(1L))
    private val artistGroup = PlaylistGroup(key = "artist:甲", name = "甲", trackIds = listOf(1L))

    @Test
    fun `初始状态取源快照并停在总览`() = runTest(dispatcher) {
        val source = FakePlaylistPanelSource()
        source.replace(
            PlaylistPanelUiState(
                counts = SmartPlaylistCounts(recent = 3, favorite = 2, album = 1, artist = 4),
                firstAlbumCover = track(1L),
                firstArtistCover = track(2L),
                playlists = listOf(PlaylistPanelPlaylist(playlist(7L), 1, track(1L))),
            )
        )
        val viewModel = PlaylistPanelViewModel(source)
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals(listOf<PlaylistPanelPage>(PlaylistPanelPage.Overview), state.pages)
        assertEquals(3, state.counts.recent)
        assertEquals(1L, state.firstAlbumCover?.id)
        assertEquals(2L, state.firstArtistCover?.id)
        assertEquals(listOf(7L), state.playlists.map { it.playlist.id })
        assertFalse(state.immersive)
        assertFalse(state.swipeBackEnabled)
    }

    @Test
    fun `源快照变化后总览数据同步`() = runTest(dispatcher) {
        val source = FakePlaylistPanelSource()
        val viewModel = PlaylistPanelViewModel(source)
        runCurrent()

        source.replace(
            PlaylistPanelUiState(
                counts = SmartPlaylistCounts(recent = 5, favorite = 0, album = 2, artist = 1),
                playlists = listOf(PlaylistPanelPlaylist(playlist(8L), 2, null)),
            )
        )
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals(5, state.counts.recent)
        assertEquals(listOf(8L), state.playlists.map { it.playlist.id })
        assertEquals(2, state.playlists.first().count)
    }

    @Test
    fun `点击隐藏后延时复位页面栈`() = runTest(dispatcher) {
        val source = FakePlaylistPanelSource()
        val viewModel = PlaylistPanelViewModel(source)
        runCurrent()
        viewModel.onOpenSmart(SmartPlaylistType.ALBUM)
        runCurrent()
        // 先推进到面板滑出，再触发展开→关闭
        viewModel.onVisibleChanged(false)
        runCurrent()
        viewModel.onVisibleChanged(true)
        runCurrent()
        viewModel.onVisibleChanged(false)

        // 未到滑出时长前不复位
        advanceTimeBy(AppMotion.Standard.toLong())
        runCurrent()
        assertEquals(listOf(PlaylistPanelPage.Overview), viewModel.uiState.value.pages)
        assertTrue(viewModel.uiState.value.stackResetting)
    }

    @Test
    fun `重新显示取消待复位并清复位标记`() = runTest(dispatcher) {
        val source = FakePlaylistPanelSource()
        val viewModel = PlaylistPanelViewModel(source)
        runCurrent()
        viewModel.onOpenSmart(SmartPlaylistType.FAVORITE)
        runCurrent()
        viewModel.onVisibleChanged(false)
        runCurrent()

        // 复位前重新显示
        viewModel.onVisibleChanged(true)
        runCurrent()
        advanceTimeBy(AppMotion.Standard.toLong() + 1)
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals(
            listOf<PlaylistPanelPage>(PlaylistPanelPage.Overview, PlaylistPanelPage.SmartTracks(SmartPlaylistType.FAVORITE)),
            state.pages,
        )
        assertFalse(state.stackResetting)
    }

    @Test
    fun `打开专辑与歌手分类进入分组页`() = runTest(dispatcher) {
        val source = FakePlaylistPanelSource()
        val viewModel = PlaylistPanelViewModel(source)
        runCurrent()

        viewModel.onOpenSmart(SmartPlaylistType.ALBUM)
        runCurrent()
        assertEquals(
            listOf<PlaylistPanelPage>(PlaylistPanelPage.Overview, PlaylistPanelPage.Groups(SmartPlaylistType.ALBUM)),
            viewModel.uiState.value.pages,
        )
        // 分组页不是沉浸页，但下钻层接管横滑
        assertFalse(viewModel.uiState.value.immersive)
        assertTrue(viewModel.uiState.value.swipeBackEnabled)

        viewModel.onBack()
        runCurrent()
        viewModel.onOpenSmart(SmartPlaylistType.ARTIST)
        runCurrent()
        assertEquals(
            listOf<PlaylistPanelPage>(PlaylistPanelPage.Overview, PlaylistPanelPage.Groups(SmartPlaylistType.ARTIST)),
            viewModel.uiState.value.pages,
        )
    }

    @Test
    fun `打开常听与收藏直接进入曲目页`() = runTest(dispatcher) {
        val source = FakePlaylistPanelSource()
        val viewModel = PlaylistPanelViewModel(source)
        runCurrent()

        viewModel.onOpenSmart(SmartPlaylistType.RECENT)
        runCurrent()
        assertEquals(
            listOf<PlaylistPanelPage>(PlaylistPanelPage.Overview, PlaylistPanelPage.SmartTracks(SmartPlaylistType.RECENT)),
            viewModel.uiState.value.pages,
        )

        viewModel.onBack()
        runCurrent()
        viewModel.onOpenSmart(SmartPlaylistType.FAVORITE)
        runCurrent()
        assertEquals(
            listOf<PlaylistPanelPage>(PlaylistPanelPage.Overview, PlaylistPanelPage.SmartTracks(SmartPlaylistType.FAVORITE)),
            viewModel.uiState.value.pages,
        )
    }

    @Test
    fun `打开自定义歌单入栈并接管横滑`() = runTest(dispatcher) {
        val source = FakePlaylistPanelSource()
        val viewModel = PlaylistPanelViewModel(source)
        runCurrent()

        viewModel.onOpenCustom(playlist(7L))
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals(
            listOf<PlaylistPanelPage>(PlaylistPanelPage.Overview, PlaylistPanelPage.Tracks(playlist(7L))),
            state.pages,
        )
        assertTrue(state.swipeBackEnabled)
        assertFalse(state.immersive)
    }

    @Test
    fun `打开分组进入分组曲目页并标记沉浸`() = runTest(dispatcher) {
        val source = FakePlaylistPanelSource()
        val viewModel = PlaylistPanelViewModel(source)
        runCurrent()

        viewModel.onOpenSmart(SmartPlaylistType.ALBUM)
        runCurrent()
        viewModel.onOpenGroup(SmartPlaylistType.ALBUM, albumGroup)
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals(
            listOf(
                PlaylistPanelPage.Overview,
                PlaylistPanelPage.Groups(SmartPlaylistType.ALBUM),
                PlaylistPanelPage.GroupTracks(SmartPlaylistType.ALBUM, albumGroup),
            ),
            state.pages,
        )
        assertTrue(state.immersive)
        assertTrue(state.swipeBackEnabled)
    }

    @Test
    fun `歌手分组页点专辑进入专辑沉浸页`() = runTest(dispatcher) {
        val source = FakePlaylistPanelSource()
        val viewModel = PlaylistPanelViewModel(source)
        runCurrent()
        viewModel.onOpenSmart(SmartPlaylistType.ARTIST)
        runCurrent()

        viewModel.onOpenAlbum(albumGroup)
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals(
            listOf(
                PlaylistPanelPage.Overview,
                PlaylistPanelPage.Groups(SmartPlaylistType.ARTIST),
                PlaylistPanelPage.GroupTracks(SmartPlaylistType.ALBUM, albumGroup),
            ),
            state.pages,
        )
        assertTrue(state.immersive)
    }

    @Test
    fun `回退逐级出栈并恢复非沉浸`() = runTest(dispatcher) {
        val source = FakePlaylistPanelSource()
        val viewModel = PlaylistPanelViewModel(source)
        runCurrent()
        viewModel.onOpenSmart(SmartPlaylistType.ARTIST)
        runCurrent()
        viewModel.onOpenGroup(SmartPlaylistType.ARTIST, artistGroup)
        runCurrent()

        viewModel.onBack()
        runCurrent()
        assertFalse(viewModel.uiState.value.immersive)
        assertEquals(
            listOf<PlaylistPanelPage>(PlaylistPanelPage.Overview, PlaylistPanelPage.Groups(SmartPlaylistType.ARTIST)),
            viewModel.uiState.value.pages,
        )

        viewModel.onBack()
        runCurrent()
        assertEquals(listOf<PlaylistPanelPage>(PlaylistPanelPage.Overview), viewModel.uiState.value.pages)
        assertFalse(viewModel.uiState.value.swipeBackEnabled)
    }

    @Test
    fun `总览页回退无响应`() = runTest(dispatcher) {
        val source = FakePlaylistPanelSource()
        val viewModel = PlaylistPanelViewModel(source)
        runCurrent()

        viewModel.onBack()
        runCurrent()

        assertEquals(listOf<PlaylistPanelPage>(PlaylistPanelPage.Overview), viewModel.uiState.value.pages)
        assertFalse(viewModel.uiState.value.closeRequested)
    }

    @Test
    fun `播放器直达歌手页回退请求关闭并可复位`() = runTest(dispatcher) {
        val source = FakePlaylistPanelSource()
        source.artistGroupResult = artistGroup
        val viewModel = PlaylistPanelViewModel(source)
        runCurrent()

        viewModel.onPendingArtist("甲")
        runCurrent()
        assertEquals(
            listOf(
                PlaylistPanelPage.Overview,
                PlaylistPanelPage.GroupTracks(SmartPlaylistType.ARTIST, artistGroup),
            ),
            viewModel.uiState.value.pages,
        )

        viewModel.onBack()
        runCurrent()
        assertTrue(viewModel.uiState.value.closeRequested)
        // 栈保持不动，等上层关闭面板
        assertEquals(2, viewModel.uiState.value.pages.size)

        viewModel.onCloseRequestHandled()
        runCurrent()
        assertFalse(viewModel.uiState.value.closeRequested)
    }

    @Test
    fun `直达歌手页清掉复位标记`() = runTest(dispatcher) {
        val source = FakePlaylistPanelSource()
        source.artistGroupResult = artistGroup
        val viewModel = PlaylistPanelViewModel(source)
        runCurrent()
        viewModel.onOpenCustom(playlist(7L))
        runCurrent()
        viewModel.onVisibleChanged(false)
        advanceTimeBy(AppMotion.Standard.toLong() + 1)
        runCurrent()
        assertTrue(viewModel.uiState.value.stackResetting)

        viewModel.onPendingArtist("甲")
        runCurrent()

        assertFalse(viewModel.uiState.value.stackResetting)
        assertEquals("甲", source.artistGroupCalls.single())
        assertEquals(
            listOf(
                PlaylistPanelPage.Overview,
                PlaylistPanelPage.GroupTracks(SmartPlaylistType.ARTIST, artistGroup),
            ),
            viewModel.uiState.value.pages,
        )
    }

    @Test
    fun `新建歌单打开与取消弹窗`() = runTest(dispatcher) {
        val source = FakePlaylistPanelSource()
        val viewModel = PlaylistPanelViewModel(source)
        runCurrent()

        viewModel.onCreateClick()
        runCurrent()
        assertTrue(viewModel.uiState.value.createVisible)

        viewModel.onCreateDismiss()
        runCurrent()
        assertFalse(viewModel.uiState.value.createVisible)
        assertTrue(source.createCalls.isEmpty())
    }

    @Test
    fun `确认新建歌单成功后收起弹窗并进入该歌单`() = runTest(dispatcher) {
        val source = FakePlaylistPanelSource()
        val created = playlist(9L, "新歌单")
        source.createResult = created
        val viewModel = PlaylistPanelViewModel(source)
        runCurrent()
        viewModel.onCreateClick()
        runCurrent()

        viewModel.onCreateConfirm("  新歌单  ")
        runCurrent()

        val state = viewModel.uiState.value
        assertFalse(state.createVisible)
        assertEquals(listOf("新歌单"), source.createCalls)
        assertEquals(
            listOf<PlaylistPanelPage>(PlaylistPanelPage.Overview, PlaylistPanelPage.Tracks(created)),
            state.pages,
        )
    }

    @Test
    fun `创建被拒时保持弹窗与栈不变`() = runTest(dispatcher) {
        val source = FakePlaylistPanelSource()
        source.createResult = null
        val viewModel = PlaylistPanelViewModel(source)
        runCurrent()
        viewModel.onCreateClick()
        runCurrent()

        viewModel.onCreateConfirm("新歌单")
        runCurrent()

        assertTrue(viewModel.uiState.value.createVisible)
        assertEquals(listOf<PlaylistPanelPage>(PlaylistPanelPage.Overview), viewModel.uiState.value.pages)
    }

    @Test
    fun `空白名称不创建歌单`() = runTest(dispatcher) {
        val source = FakePlaylistPanelSource()
        val viewModel = PlaylistPanelViewModel(source)
        runCurrent()
        viewModel.onCreateClick()
        runCurrent()

        viewModel.onCreateConfirm("   ")
        runCurrent()

        assertTrue(source.createCalls.isEmpty())
        assertTrue(viewModel.uiState.value.createVisible)
    }

    @Test
    fun `确认重命名转发并收起弹窗`() = runTest(dispatcher) {
        val source = FakePlaylistPanelSource()
        val viewModel = PlaylistPanelViewModel(source)
        runCurrent()
        viewModel.onRenameClick(playlist(7L))

        viewModel.onRenameConfirm("  新名字 ")
        runCurrent()

        assertNull(viewModel.uiState.value.renameTarget)
        assertEquals(listOf(7L to "新名字"), source.renameCalls)
    }

    @Test
    fun `空白名称不提交重命名且弹窗保留`() = runTest(dispatcher) {
        val source = FakePlaylistPanelSource()
        val target = playlist(7L)
        val viewModel = PlaylistPanelViewModel(source)
        runCurrent()
        viewModel.onRenameClick(target)
        runCurrent()

        viewModel.onRenameConfirm("  ")
        runCurrent()

        assertTrue(source.renameCalls.isEmpty())
        assertEquals(target, viewModel.uiState.value.renameTarget)
    }

    @Test
    fun `取消重命名只收起弹窗`() = runTest(dispatcher) {
        val source = FakePlaylistPanelSource()
        val viewModel = PlaylistPanelViewModel(source)
        runCurrent()
        viewModel.onRenameClick(playlist(7L))
        runCurrent()

        viewModel.onRenameDismiss()
        runCurrent()

        assertNull(viewModel.uiState.value.renameTarget)
        assertTrue(source.renameCalls.isEmpty())
    }

    @Test
    fun `确认删除转发并收起弹窗`() = runTest(dispatcher) {
        val source = FakePlaylistPanelSource()
        val viewModel = PlaylistPanelViewModel(source)
        runCurrent()
        viewModel.onDeleteClick(playlist(7L))
        runCurrent()

        viewModel.onDeleteConfirm()
        runCurrent()

        assertNull(viewModel.uiState.value.deleteTarget)
        assertEquals(listOf(7L), source.deleteCalls)
    }

    @Test
    fun `取消删除只收起弹窗`() = runTest(dispatcher) {
        val source = FakePlaylistPanelSource()
        val viewModel = PlaylistPanelViewModel(source)
        runCurrent()
        viewModel.onDeleteClick(playlist(7L))
        runCurrent()

        viewModel.onDeleteDismiss()
        runCurrent()

        assertNull(viewModel.uiState.value.deleteTarget)
        assertTrue(source.deleteCalls.isEmpty())
    }
}

private class FakePlaylistPanelSource : PlaylistPanelSource {
    val state = MutableStateFlow(PlaylistPanelUiState())
    var artistGroupResult = PlaylistGroup(key = "artist:甲", name = "甲", trackIds = listOf(1L))
    val artistGroupCalls = mutableListOf<String>()
    var createResult: Playlist? = null
    val createCalls = mutableListOf<String>()
    val renameCalls = mutableListOf<Pair<Long, String>>()
    val deleteCalls = mutableListOf<Long>()

    fun replace(value: PlaylistPanelUiState) {
        state.value = value
    }

    override fun snapshot(): PlaylistPanelUiState = state.value

    override fun observe(): Flow<PlaylistPanelUiState> = state

    override fun artistGroup(artist: String): PlaylistGroup {
        artistGroupCalls += artist
        return artistGroupResult
    }

    override suspend fun createPlaylist(name: String): Playlist? {
        createCalls += name
        return createResult
    }

    override suspend fun renamePlaylist(id: Long, name: String) {
        renameCalls += id to name
    }

    override suspend fun deletePlaylist(id: Long) {
        deleteCalls += id
    }
}