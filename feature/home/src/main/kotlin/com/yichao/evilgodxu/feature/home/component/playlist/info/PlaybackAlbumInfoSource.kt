package com.yichao.evilgodxu.feature.home.component.playlist.info

import android.content.Context
import com.yichao.evilgodxu.core.data.metadata.TagField
import com.yichao.evilgodxu.core.data.metadata.TrackMetadataEditor
import com.yichao.evilgodxu.core.data.panel.MetadataFillOutcome
import com.yichao.evilgodxu.core.data.panel.applyMetadataFill
import com.yichao.evilgodxu.core.data.panel.searchMetadataCandidates
import com.yichao.evilgodxu.core.data.playback.format.TrackAudioInfoReader
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.model.MusicSearchSource
import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.core.ui.R as UiR
import com.yichao.evilgodxu.core.ui.observeSnapshot
import com.yichao.evilgodxu.feature.home.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

// 补全候选/搜索中已改 StateFlow，经 observeSnapshot 转成数据流供 ViewModel 消费
internal class PlaybackAlbumInfoSource(
    private val playbackState: MusicPlaybackState,
    private val context: Context,
) : AlbumInfoSource {

    override fun snapshot(): AlbumInfoUiState = AlbumInfoUiState(
        fillSearching = playbackState.isMetadataFillSearching,
        fillSource = playbackState.metadataFillSource,
        fillCandidates = playbackState.metadataFillCandidates,
    )

    override fun observe(): Flow<AlbumInfoUiState> =
        observeSnapshot(playbackState.stateFlow, playbackState.searchPanelState) { snapshot() }

    override suspend fun loadInfo(track: MusicTrack): AlbumTrackInfo = readAlbumTrackInfo(context, track)

    override suspend fun searchCandidates(track: MusicTrack, source: MusicSearchSource) {
        searchMetadataCandidates(playbackState, track, source)
    }

    override fun selectSource(source: MusicSearchSource) {
        playbackState.metadataFillSource = source
    }

    override fun clearCandidates() {
        playbackState.metadataFillCandidates = emptyList()
    }

    override suspend fun applyFill(
        track: MusicTrack,
        fields: Map<TagField, String>,
        candidate: NeteaseSongSearchResult,
        overwrite: Boolean,
    ): MetadataFillOutcome = applyMetadataFill(context, playbackState, track, fields, candidate, overwrite)

    override fun fillResultMessage(outcome: MetadataFillOutcome): String = fillResultMessage(context, outcome)
}

// 标签读内嵌值，规格读容器头与平台元数据
private suspend fun readAlbumTrackInfo(context: Context, track: MusicTrack): AlbumTrackInfo {
    val tags = TrackMetadataEditor.read(context, track)?.fields
    val format = withContext(Dispatchers.IO) { TrackAudioInfoReader.readIdleFormat(context, track) }
    val fields = TagField.entries.mapNotNull { field ->
        // 标题/艺术家/专辑回落口径与编辑页一致
        val value = when (field) {
            TagField.TITLE -> tags?.get(field)?.takeIf { it.isNotBlank() } ?: track.title.takeIf { it.isNotBlank() }
            TagField.ARTIST -> tags?.get(field)?.takeIf { it.isNotBlank() } ?: track.artist.takeIf { it.isNotBlank() }
            TagField.ALBUM -> tags?.get(field)?.takeIf { it.isNotBlank() } ?: track.albumName.takeIf { it.isNotBlank() }
            else -> tags?.get(field)
        }
        value?.takeIf { it.isNotBlank() }?.let { field to it }
    }.toMap()
    // 容器头与 mime 都读不出时用扩展名兜底
    val codec = format?.format?.takeIf { it.isNotBlank() }
        ?: track.path.substringAfterLast('.', "").takeIf { it.isNotBlank() }?.uppercase()
    return AlbumTrackInfo(
        fields = fields,
        durationMs = track.duration,
        path = track.path.ifBlank { track.audioUri },
        codec = codec,
        format = format,
    )
}

// 结果提示：成功报项数，无可写与失败分别提示
private fun fillResultMessage(context: Context, outcome: MetadataFillOutcome): String = when (outcome) {
    is MetadataFillOutcome.Filled -> context.resources.getQuantityString(
        UiR.plurals.metadata_fill_done,
        outcome.fieldCount,
        outcome.fieldCount,
    )

    MetadataFillOutcome.NothingToFill -> context.getString(UiR.string.metadata_fill_nothing)
    MetadataFillOutcome.Failed -> context.getString(R.string.playlist_album_info_fill_failed)
}
