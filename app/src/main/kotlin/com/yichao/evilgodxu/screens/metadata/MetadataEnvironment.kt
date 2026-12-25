package com.yichao.evilgodxu.screens.metadata

import android.content.Context
import com.yichao.evilgodxu.data.music.analysis.ReplayGainAnalyzer
import com.yichao.evilgodxu.data.music.analysis.ReplayGainMeasurement
import com.yichao.evilgodxu.data.music.api.enrichTrackDetail
import com.yichao.evilgodxu.data.music.metadata.CoverExporter
import com.yichao.evilgodxu.data.music.metadata.CoverUpdate
import com.yichao.evilgodxu.data.music.metadata.METADATA_FILL_DETAIL_WAIT_MS
import com.yichao.evilgodxu.data.music.metadata.MusicMetadataCache
import com.yichao.evilgodxu.data.music.metadata.TrackMetadataEditor
import com.yichao.evilgodxu.data.music.metadata.TrackTagFields
import com.yichao.evilgodxu.data.music.model.LyricLine
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** 回填到编辑页的原始标签：内嵌文本字段、择优后的歌词原文与内嵌封面 */
internal data class MetadataLoadedTags(
    // 无本地源或读取失败为 null
    val fields: TrackTagFields? = null,
    val lyrics: String = "",
    val cover: ByteArray? = null,
)

/** 元数据页平台能力出口：读标签与封面、写回、歌词缓存、增益分析与在线详情；测试可替换为 fake */
internal interface MetadataEnvironment {
    // 读标签、择优歌词与封面
    suspend fun load(track: MusicTrack): MetadataLoadedTags

    suspend fun readCover(track: MusicTrack): ByteArray?

    // 导出到相册是否成功
    suspend fun exportCover(track: MusicTrack, bytes: ByteArray): Boolean

    suspend fun save(track: MusicTrack, fields: TrackTagFields, cover: CoverUpdate): Boolean

    // 重建歌词缓存，返回缓存路径
    suspend fun saveLyrics(title: String, artist: String, lines: List<LyricLine>): String?

    suspend fun analyzeReplayGain(track: MusicTrack): ReplayGainMeasurement?

    // 详情接口补音轨号等，超时回落候选
    suspend fun enrichCandidate(candidate: NeteaseSongSearchResult): NeteaseSongSearchResult

    fun text(resId: Int): String

    fun quantityText(resId: Int, count: Int): String
}

internal class AndroidMetadataEnvironment(private val context: Context) : MetadataEnvironment {

    override suspend fun load(track: MusicTrack): MetadataLoadedTags {
        val tags = TrackMetadataEditor.read(context, track)
        val lyrics = resolveLyrics(track, tags?.lyrics, tags?.lyricsModifiedMs ?: 0L)
        val cover = TrackMetadataEditor.readCover(context, track)
        return MetadataLoadedTags(fields = tags?.fields, lyrics = lyrics, cover = cover)
    }

    override suspend fun readCover(track: MusicTrack): ByteArray? = TrackMetadataEditor.readCover(context, track)

    override suspend fun exportCover(track: MusicTrack, bytes: ByteArray): Boolean =
        CoverExporter.exportBytes(context, track, bytes) == CoverExporter.Result.Saved

    override suspend fun save(track: MusicTrack, fields: TrackTagFields, cover: CoverUpdate): Boolean =
        TrackMetadataEditor.save(context, track, fields, cover)

    override suspend fun saveLyrics(title: String, artist: String, lines: List<LyricLine>): String? =
        withContext(Dispatchers.IO) { MusicMetadataCache.saveLyrics(context, title, artist, lines) }

    override suspend fun analyzeReplayGain(track: MusicTrack): ReplayGainMeasurement? =
        ReplayGainAnalyzer.analyze(track)

    override suspend fun enrichCandidate(candidate: NeteaseSongSearchResult): NeteaseSongSearchResult =
        withTimeoutOrNull(METADATA_FILL_DETAIL_WAIT_MS) { enrichTrackDetail(candidate) } ?: candidate

    override fun text(resId: Int): String = context.getString(resId)

    override fun quantityText(resId: Int, count: Int): String =
        context.resources.getQuantityString(resId, count, count)

    /** 内嵌与缓存取较新的一份；时间不可比时优先内嵌 */
    private suspend fun resolveLyrics(target: MusicTrack, embedded: String?, embeddedMs: Long): String {
        val cachePath = target.lyricCachePath.takeIf { MusicMetadataCache.isValid(context, it) }
            ?: MusicMetadataCache.findLyrics(context, target.title, target.artist)
        val cached = cachePath?.let { path ->
            withContext(Dispatchers.IO) { MusicMetadataCache.readLyricsText(context, path) }
                .takeIf { it.isNotBlank() }
                ?.let { it to MusicMetadataCache.lyricsModifiedMs(context, path) }
        }
        return when {
            embedded.isNullOrBlank() -> cached?.first.orEmpty()
            cached == null -> embedded
            // 缓存更新时用缓存，否则内嵌优先
            cached.second > embeddedMs && embeddedMs > 0L -> cached.first
            else -> embedded
        }
    }
}