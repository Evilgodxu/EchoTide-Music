package com.yichao.evilgodxu.screens.home.component.playlist.info

import androidx.compose.runtime.Immutable
import com.yichao.evilgodxu.data.music.metadata.TagField
import com.yichao.evilgodxu.data.music.model.MusicSearchSource
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.data.music.playback.AudioSignalPathFormat

/** 专辑「信息」栏展示内容：标签按字段，规格读得到才给 */
@Immutable
internal class AlbumTrackInfo(
    // 内嵌标签；标题/艺术家/专辑可回落内存态
    val fields: Map<TagField, String>,
    val durationMs: Long,
    val path: String,
    // 码流名，读不到按扩展名兜底
    val codec: String?,
    // 采样率/位深/比特率；null 时不展示
    val format: AudioSignalPathFormat?,
)

/** 专辑「信息」栏快照：读取结果、补全候选对话框与写入方式对话框的全部状态 */
@Immutable
internal data class AlbumInfoUiState(
    val trackId: Long? = null,
    // 信息未读完前标题回落曲目内存态
    val fallbackTitle: String = "",
    val info: AlbumTrackInfo? = null,
    val fillVisible: Boolean = false,
    val fillModeVisible: Boolean = false,
    val fillApplying: Boolean = false,
    val fillOverwrite: Boolean = false,
    val fillSelectedId: Long? = null,
    // 以下三项由播放状态里的全局补全状态派生
    val fillSearching: Boolean = false,
    val fillSource: MusicSearchSource = MusicSearchSource.NETEASE,
    val fillCandidates: List<NeteaseSongSearchResult> = emptyList(),
    // 一次性 Toast 文案，显示后复位
    val fillMessage: String? = null,
)