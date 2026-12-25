package com.yichao.evilgodxu.screens.metadata

import com.yichao.evilgodxu.data.music.api.normalizedReading
import com.yichao.evilgodxu.data.music.metadata.CoverUpdate
import com.yichao.evilgodxu.data.music.metadata.MusicMetadataCache
import com.yichao.evilgodxu.data.music.metadata.TagField
import com.yichao.evilgodxu.data.music.metadata.TrackTagFields
import com.yichao.evilgodxu.data.music.model.LyricLine

/** 单次落盘批次：字段与封面一起提交 */
internal data class MetadataSaveBatch(
    val fields: Map<TagField, String>?,
    val cover: CoverUpdate,
)

/** 元数据自动保存的待写状态：字段合并、在写冲突与失败回退 */
internal class MetadataSaveState {

    private var pendingFields: MutableMap<TagField, String>? = null
    private var pendingCover: CoverUpdate = CoverUpdate.Keep
    private var inFlight: Map<TagField, String>? = null

    // 文件内嵌标签原值：判断字段是否改动，写入后逐批推进
    var snapshot: TrackTagFields = TrackTagFields.EMPTY
        private set

    val hasPending: Boolean
        get() = !pendingFields.isNullOrEmpty() || pendingCover !is CoverUpdate.Keep

    fun reset() {
        pendingFields = null
        pendingCover = CoverUpdate.Keep
        inFlight = null
        snapshot = TrackTagFields.EMPTY
    }

    fun setSnapshot(fields: TrackTagFields) {
        snapshot = fields
    }

    // 去空白后等于快照则移出待写；在写批次里的字段改回原值要补写一次
    fun onFieldChanged(field: TagField, rawValue: String) {
        val current = rawValue.trim()
        val newValue = current.takeIf { it != snapshot[field].orEmpty() }
        if (newValue == null) {
            val writing = inFlight?.get(field)
            if (writing != null && writing != current) {
                pendingMap()[field] = current
            } else {
                pendingFields?.remove(field)
            }
        } else {
            pendingMap()[field] = newValue
        }
    }

    // 歌词快照按解析结果比较；译文去空白，无效读音块丢弃
    fun onLyricsChanged(lines: List<LyricLine>) {
        val normalized = lines.map {
            it.copy(translation = it.translation?.trim()?.takeIf(String::isNotEmpty)).normalizedReading()
        }
        val encoded = MusicMetadataCache.encodeLyrics(normalized)
        val newValue = normalized.takeUnless { it == snapshotLyrics() }
        if (newValue == null) {
            val writing = inFlight?.get(TagField.LYRICS)
            if (writing != null && writing != encoded) {
                pendingMap()[TagField.LYRICS] = encoded
            } else {
                pendingFields?.remove(TagField.LYRICS)
            }
        } else {
            pendingMap()[TagField.LYRICS] = encoded
        }
    }

    fun onCoverSelected(bytes: ByteArray) {
        pendingCover = CoverUpdate.Set(bytes)
    }

    fun onCoverRemoved() {
        pendingCover = CoverUpdate.Remove
    }

    // 在线刷新已直接写盘，作废本地待写封面
    fun clearPendingCover() {
        pendingCover = CoverUpdate.Keep
    }

    // 取走当前待写集进入在写；无改动返回 null
    fun nextBatch(): MetadataSaveBatch? {
        if (!hasPending) return null
        val batch = MetadataSaveBatch(pendingFields, pendingCover)
        pendingFields = null
        inFlight = batch.fields
        return batch
    }

    // 写入失败：本批退回待写，不覆盖期间的新改动
    fun onBatchFailed(batch: MetadataSaveBatch) {
        batch.fields?.let { changes ->
            val current = pendingMap()
            changes.forEach { (field, value) -> current.putIfAbsent(field, value) }
        }
        if (batch.cover !is CoverUpdate.Keep && pendingCover is CoverUpdate.Keep) pendingCover = batch.cover
        inFlight = null
    }

    // 写入成功：快照推进到本批，清掉在写标记
    fun onBatchSucceeded(writtenFields: TrackTagFields, batch: MetadataSaveBatch) {
        snapshot = TrackTagFields.overlay(snapshot) {
            writtenFields.entries().forEach { (field, value) -> put(field, value) }
        }
        inFlight = null
        if (batch.cover !is CoverUpdate.Keep) pendingCover = CoverUpdate.Keep
    }

    // 目标曲目已不在队列与曲库，本批无法写入，放弃在写标记
    fun onBatchDropped() {
        inFlight = null
    }

    private fun pendingMap(): MutableMap<TagField, String> =
        pendingFields ?: mutableMapOf<TagField, String>().also { pendingFields = it }

    private fun snapshotLyrics(): List<LyricLine> =
        MusicMetadataCache.parseLyricsText(snapshot[TagField.LYRICS].orEmpty())
}
