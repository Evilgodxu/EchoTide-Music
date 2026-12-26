package com.yichao.evilgodxu.feature.home.component.playlist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yichao.evilgodxu.core.model.Playlist
import com.yichao.evilgodxu.core.model.PlaylistGroup
import com.yichao.evilgodxu.core.model.SmartPlaylistType
import com.yichao.evilgodxu.core.ui.theme.AppMotion
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 歌单面板数据出口：总览统计/封面派生与歌单增删改，生产实现桥接播放状态与歌单存储 */
internal interface PlaylistPanelSource {
    fun snapshot(): PlaylistPanelUiState

    fun observe(): Flow<PlaylistPanelUiState>

    // 按歌手名构建单个分组，避免扫全库分组表
    fun artistGroup(artist: String): PlaylistGroup

    // 创建成功返回新歌单；同名/空名由存储拒绝时返回 null
    suspend fun createPlaylist(name: String): Playlist?

    suspend fun renamePlaylist(id: Long, name: String)

    suspend fun deletePlaylist(id: Long)
}

/** 歌单面板状态持有者：页面栈下钻/回退、歌单管理弹窗与总览数据桥接 */
internal class PlaylistPanelViewModel(
    private val source: PlaylistPanelSource,
) : ViewModel() {

    // 面板自身的页面栈与弹窗：纯交互态，不来自数据层
    private data class LocalState(
        val pages: List<PlaylistPanelPage> = listOf(PlaylistPanelPage.Overview),
        val stackResetting: Boolean = false,
        val closeRequested: Boolean = false,
        val createVisible: Boolean = false,
        val renameTarget: Playlist? = null,
        val deleteTarget: Playlist? = null,
    )

    private val local = MutableStateFlow(LocalState())

    // 滑出后再复位栈的等待任务；重新显示时取消
    private var resetJob: Job? = null

    val uiState: StateFlow<PlaylistPanelUiState> = combine(source.observe(), local) { state, local ->
        state.copy(
            pages = local.pages,
            stackResetting = local.stackResetting,
            immersive = local.pages.last().immersiveGroupPage != null,
            swipeBackEnabled = local.pages.size > 1,
            closeRequested = local.closeRequested,
            createVisible = local.createVisible,
            renameTarget = local.renameTarget,
            deleteTarget = local.deleteTarget,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, source.snapshot())

    // 面板隐藏后等滑出动画结束再复位栈，用户看不到这一跳；重新显示即取消复位
    fun onVisibleChanged(visible: Boolean) {
        resetJob?.cancel()
        resetJob = null
        if (visible) {
            local.update { it.copy(stackResetting = false) }
            return
        }
        resetJob = viewModelScope.launch {
            // 与面板滑出同长，等它离场再复位
            delay(AppMotion.Standard.toLong())
            local.update { it.copy(stackResetting = true, pages = listOf(PlaylistPanelPage.Overview)) }
        }
    }

    // 歌手直达该歌手曲目列表，回退直接回播放器；直达是一段完整的滑入，必须走正常转场
    fun onPendingArtist(artist: String) {
        local.update {
            it.copy(
                stackResetting = false,
                pages = listOf(
                    PlaylistPanelPage.Overview,
                    PlaylistPanelPage.GroupTracks(SmartPlaylistType.ARTIST, source.artistGroup(artist)),
                ),
            )
        }
    }

    // 专辑与歌手走分组列表，常听与收藏直接进曲目页
    fun onOpenSmart(type: SmartPlaylistType) {
        val target = if (type == SmartPlaylistType.ALBUM || type == SmartPlaylistType.ARTIST) {
            PlaylistPanelPage.Groups(type)
        } else {
            PlaylistPanelPage.SmartTracks(type)
        }
        local.update { it.copy(pages = it.pages + target) }
    }

    fun onOpenCustom(playlist: Playlist) {
        local.update { it.copy(pages = it.pages + PlaylistPanelPage.Tracks(playlist)) }
    }

    // 分组页点分组进入分组曲目页
    fun onOpenGroup(type: SmartPlaylistType, group: PlaylistGroup) {
        local.update { it.copy(pages = it.pages + PlaylistPanelPage.GroupTracks(type, group)) }
    }

    // 歌手分组页点专辑进入专辑沉浸页
    fun onOpenAlbum(group: PlaylistGroup) {
        local.update { it.copy(pages = it.pages + PlaylistPanelPage.GroupTracks(SmartPlaylistType.ALBUM, group)) }
    }

    // 回退统一出口；播放器直达歌手页时上一级就是播放器，请求关闭面板
    fun onBack() {
        val pages = local.value.pages
        val last = pages.lastOrNull()
        val openedFromPlayer = pages.size == 2 &&
            last is PlaylistPanelPage.GroupTracks &&
            last.type == SmartPlaylistType.ARTIST
        if (openedFromPlayer) {
            local.update { it.copy(closeRequested = true) }
            return
        }
        if (pages.size > 1) local.update { it.copy(pages = it.pages.dropLast(1)) }
    }

    // 关闭请求由 Host 消费后复位，避免重复关闭
    fun onCloseRequestHandled() {
        local.update { it.copy(closeRequested = false) }
    }

    // 新建歌单弹窗

    fun onCreateClick() {
        local.update { it.copy(createVisible = true) }
    }

    // 创建后直接进入，便于添加歌曲
    fun onCreateConfirm(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            val created = source.createPlaylist(trimmed)
            if (created != null) {
                local.update {
                    it.copy(
                        createVisible = false,
                        pages = it.pages + PlaylistPanelPage.Tracks(created),
                    )
                }
            }
        }
    }

    fun onCreateDismiss() {
        local.update { it.copy(createVisible = false) }
    }

    // 重命名歌单弹窗

    fun onRenameClick(playlist: Playlist) {
        local.update { it.copy(renameTarget = playlist) }
    }

    // 去掉首尾空白后为空不提交，弹窗保持打开
    fun onRenameConfirm(name: String) {
        val target = local.value.renameTarget ?: return
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        local.update { it.copy(renameTarget = null) }
        viewModelScope.launch { source.renamePlaylist(target.id, trimmed) }
    }

    fun onRenameDismiss() {
        local.update { it.copy(renameTarget = null) }
    }

    // 删除歌单弹窗

    fun onDeleteClick(playlist: Playlist) {
        local.update { it.copy(deleteTarget = playlist) }
    }

    fun onDeleteConfirm() {
        val target = local.value.deleteTarget ?: return
        local.update { it.copy(deleteTarget = null) }
        viewModelScope.launch { source.deletePlaylist(target.id) }
    }

    fun onDeleteDismiss() {
        local.update { it.copy(deleteTarget = null) }
    }
}
