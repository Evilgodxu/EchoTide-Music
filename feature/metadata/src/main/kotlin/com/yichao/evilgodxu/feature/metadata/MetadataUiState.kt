package com.yichao.evilgodxu.feature.metadata

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import com.yichao.evilgodxu.core.data.metadata.TagField
import com.yichao.evilgodxu.core.model.LyricLine
import com.yichao.evilgodxu.core.model.MusicSearchSource
import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.feature.metadata.source.MetadataPlaybackSnapshot

// 编辑位：字段与歌词行共用，同时只编辑一项
internal sealed interface MetadataEditTarget {
    data class Field(val field: TagField) : MetadataEditTarget

    // 按解析结果下标定位，行内容可能重复
    data class LyricLineAt(val index: Int) : MetadataEditTarget

    // 翻译行独立编辑，与原文互不干扰
    data class LyricTranslationAt(val index: Int) : MetadataEditTarget

    // 读音行独立编辑，草稿用「原文=读音|...」文本
    data class LyricReadingAt(val index: Int) : MetadataEditTarget

    // 全文编辑：整篇增强 LRC，与逐行互斥
    data object LyricsWhole : MetadataEditTarget
}

/** 页面反馈提示资源：在 Composable 解析，随应用语言切换即时刷新 */
internal sealed interface MetadataMessage {
    data class Text(@StringRes val resId: Int) : MetadataMessage

    data class Plural(@PluralsRes val resId: Int, val quantity: Int) : MetadataMessage
}

/** 元数据页状态：字段用映射承载，未收录按空串 */
internal data class MetadataUiState(
    // 字段当前值，未收录按空串
    val fields: Map<TagField, String> = emptyMap(),
    // 歌词按行展示与编辑
    val lyricLines: List<LyricLine> = emptyList(),
    // 有文本却解析不出行，与无歌词分开提示
    val lyricsUnparsable: Boolean = false,
    // 封面预览，null 表示无封面
    val coverBytes: ByteArray? = null,
    // 载入中，读取期间不展示表单
    val loading: Boolean = true,
    // 写回中：不接受新编辑，已聚焦输入框仍可输入
    val saving: Boolean = false,
    // 在线流不可编辑
    val editable: Boolean = true,
    // 当前编辑项，null 时只读
    val editing: MetadataEditTarget? = null,
    // 原文行草稿：原样保留输入，放状态以便外部退出也提交
    val lyricLineDraft: String? = null,
    // 全文模式：决定展示形态，与编辑态分开
    val lyricsWholeMode: Boolean = false,
    val sameAlbumVisible: Boolean = false,
    val sameAlbumLoading: Boolean = false,
    // 同专辑其它本地曲目封面
    val sameAlbumCovers: List<ByteArray> = emptyList(),
    // 复用首页封面搜索
    val coverRefreshVisible: Boolean = false,
    val coverRefreshSelectedId: Long? = null,
    val coverRefreshSaving: Boolean = false,
    val exportingCover: Boolean = false,
    // fillOverwrite 为 true 则覆盖
    val fillVisible: Boolean = false,
    val fillSelectedId: Long? = null,
    val fillModeVisible: Boolean = false,
    val fillApplying: Boolean = false,
    val fillOverwrite: Boolean = false,
    // 增益计算中，拒绝重复触发
    val replayGainComputing: Boolean = false,
    // 本次已算出过结果：入口转为重新计算
    val replayGainCalculated: Boolean = false,
    // 反馈提示资源，可被下次操作覆盖
    val message: MetadataMessage? = null,
    val messageIsError: Boolean = false,
    // 以下来自播放侧快照：目标曲目与在线封面 / 补全候选的全局进度
    val targetTrack: MusicTrack? = null,
    val isCoverSearching: Boolean = false,
    val coverCandidates: List<NeteaseSongSearchResult> = emptyList(),
    val coverRefreshSource: MusicSearchSource = MusicSearchSource.NETEASE,
    val isMetadataFillSearching: Boolean = false,
    val metadataFillCandidates: List<NeteaseSongSearchResult> = emptyList(),
    val metadataFillSource: MusicSearchSource = MusicSearchSource.NETEASE,
) {
    // 含 ByteArray，按引用比较以消除告警
    override fun equals(other: Any?): Boolean = this === other

    override fun hashCode(): Int = System.identityHashCode(this)

    /** 字段当前值，未收录即空串 */
    fun value(field: TagField): String = fields[field].orEmpty()
}

// 播放侧快照并入页面状态，组件只读 uiState
internal fun MetadataUiState.withPlayback(snapshot: MetadataPlaybackSnapshot): MetadataUiState = copy(
    targetTrack = snapshot.targetTrack,
    isCoverSearching = snapshot.isCoverSearching,
    coverCandidates = snapshot.coverCandidates,
    coverRefreshSource = snapshot.coverRefreshSource,
    isMetadataFillSearching = snapshot.isMetadataFillSearching,
    metadataFillCandidates = snapshot.metadataFillCandidates,
    metadataFillSource = snapshot.metadataFillSource,
)
