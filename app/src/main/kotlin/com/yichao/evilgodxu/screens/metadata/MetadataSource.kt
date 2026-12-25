package com.yichao.evilgodxu.screens.metadata

import androidx.compose.runtime.Immutable
import com.yichao.evilgodxu.data.music.model.MusicSearchSource
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult
import kotlinx.coroutines.flow.Flow

/** 播放侧在元数据页上的投影：目标曲目与在线封面 / 补全候选的全局进度 */
@Immutable
internal data class MetadataPlaybackSnapshot(
    // 本页正在编辑的曲目；队列与曲库各查一次
    val targetTrack: MusicTrack? = null,
    val isCoverSearching: Boolean = false,
    val coverCandidates: List<NeteaseSongSearchResult> = emptyList(),
    val coverRefreshSource: MusicSearchSource = MusicSearchSource.NETEASE,
    val isMetadataFillSearching: Boolean = false,
    val metadataFillCandidates: List<NeteaseSongSearchResult> = emptyList(),
    val metadataFillSource: MusicSearchSource = MusicSearchSource.NETEASE,
)

/** 元数据页的播放侧数据出口：全局候选状态、曲目查询与写回；生产实现桥接播放状态，测试可替换为 fake */
internal interface MetadataSource {
    // 同步取当前快照，用于初始化与动作前校验，不等 StateFlow 传播
    fun snapshot(): MetadataPlaybackSnapshot

    fun observe(): Flow<MetadataPlaybackSnapshot>

    // 目标曲目：先在队列查，再查曲库
    fun track(): MusicTrack?

    // 同专辑封面扫描的来源：队列与曲库原样合并，由调用方去重
    fun allTracks(): List<MusicTrack>

    fun setCoverRefreshSource(source: MusicSearchSource)

    fun setCoverCandidates(candidates: List<NeteaseSongSearchResult>)

    fun setMetadataFillSource(source: MusicSearchSource)

    fun setMetadataFillCandidates(candidates: List<NeteaseSongSearchResult>)

    suspend fun searchCoverCandidates(track: MusicTrack, source: MusicSearchSource)

    suspend fun applyCoverCandidate(track: MusicTrack, candidate: NeteaseSongSearchResult): Boolean

    suspend fun searchMetadataCandidates(track: MusicTrack, source: MusicSearchSource)

    // 标签写回后同步曲目内存态，并按需作废封面缓存
    suspend fun onTrackWritten(track: MusicTrack, coverChanged: Boolean)

    // 交播放作用域继续执行，离开页面也不取消
    fun launchInPlaybackScope(block: suspend () -> Unit)
}