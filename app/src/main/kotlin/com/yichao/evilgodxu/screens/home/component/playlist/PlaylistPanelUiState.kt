package com.yichao.evilgodxu.screens.home.component.playlist

import androidx.compose.runtime.Immutable
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.playlist.Playlist
import com.yichao.evilgodxu.data.playlist.PlaylistGroup
import com.yichao.evilgodxu.data.playlist.SmartPlaylistType

// 面板页面：总览、分组、智能曲目、歌单与分组曲目
// 歌手与专辑分组走整屏骨架。
@Immutable
internal sealed interface PlaylistPanelPage {
    data object Overview : PlaylistPanelPage
    data class Groups(val type: SmartPlaylistType) : PlaylistPanelPage
    data class SmartTracks(val type: SmartPlaylistType) : PlaylistPanelPage
    data class Tracks(val playlist: Playlist) : PlaylistPanelPage
    data class GroupTracks(val type: SmartPlaylistType, val group: PlaylistGroup) : PlaylistPanelPage
}

// 歌手/专辑分组页自带整屏骨架，标题栏恒隐藏；为空即不是
internal val PlaylistPanelPage.immersiveGroupPage: PlaylistPanelPage.GroupTracks?
    get() = (this as? PlaylistPanelPage.GroupTracks)?.takeIf {
        it.type == SmartPlaylistType.ARTIST || it.type == SmartPlaylistType.ALBUM
    }

// 总览页计数：常听/收藏按曲目，专辑/歌手按分组
@Immutable
internal data class SmartPlaylistCounts(
    val recent: Int,
    val favorite: Int,
    val album: Int,
    val artist: Int,
)

// 总览页歌单行：歌单本体、可解析曲目数与首曲封面
@Immutable
internal data class PlaylistPanelPlaylist(
    val playlist: Playlist,
    val count: Int,
    val coverTrack: MusicTrack?,
)

/** 歌单面板快照：页面栈、总览数据与三个歌单管理弹窗状态 */
@Immutable
internal data class PlaylistPanelUiState(
    // 页面栈唯一来源；栈顶即当前页
    val pages: List<PlaylistPanelPage> = listOf(PlaylistPanelPage.Overview),
    // 正在复位栈：转场由面板自身滑出承担，内部不再播一层
    val stackResetting: Boolean = false,
    // 栈顶是歌手/专辑整屏页，标题栏让位
    val immersive: Boolean = false,
    // 下钻层接管横滑，首页翻页让位
    val swipeBackEnabled: Boolean = false,
    // 一次性关闭请求：由 Host 消费并回传关闭
    val closeRequested: Boolean = false,
    // 总览
    val counts: SmartPlaylistCounts = SmartPlaylistCounts(0, 0, 0, 0),
    val firstAlbumCover: MusicTrack? = null,
    val firstArtistCover: MusicTrack? = null,
    val playlists: List<PlaylistPanelPlaylist> = emptyList(),
    // 新建/重命名/删除歌单弹窗
    val createVisible: Boolean = false,
    val renameTarget: Playlist? = null,
    val deleteTarget: Playlist? = null,
)