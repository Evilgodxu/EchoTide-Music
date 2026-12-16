package com.yichao.evilgodxu.data.music.playback.container.mp4

import com.yichao.evilgodxu.data.music.playback.container.AacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.DemuxException

internal data class Mp4ParsedTrack(
    val format: AudioStreamFormat,
    val sampleTable: Mp4SampleTable,
    val durationUs: Long,
    val encoderDelaySamples: Int,
    val encoderPaddingSamples: Int,
)

internal class EditList(
    val durations: LongArray,
    val mediaTimes: LongArray,
)

internal data class Mp4TkhdInfo(
    val trackId: Int,
    val durationUnits: Long?,
)

internal data class Mp4MdhdInfo(
    val timescale: Long,
    val durationUnits: Long?,
)

/** moov 中轨道与样本表解析：只取首条音频轨 */
internal object Mp4TrackParser {

    fun parseFirstAudioTrack(data: ByteArray, moov: Mp4Box): Mp4ParsedTrack? {
        val mvhd = findChildOfType(data, moov, Mp4Type.mvhd)
            ?: malformedBox("MP4 moov 缺少 mvhd")
        val movieTimescale = parseMovieTimescale(data, mvhd)
        if (findChildOfType(data, moov, Mp4Type.mvex) != null) {
            throw DemuxException.UnsupportedContainer("分片 MP4 暂未支持")
        }
        var offset = moov.payloadStart
        while (offset < moov.end) {
            val trak = readBox(data, offset, moov.end)
            if (trak.type == Mp4Type.trak) {
                val mdia = findChildOfType(data, trak, Mp4Type.mdia)
                    ?: malformedBox("MP4 trak 缺少 mdia")
                val hdlr = findChildOfType(data, mdia, Mp4Type.hdlr)
                    ?: malformedBox("MP4 mdia 缺少 hdlr")
                if (parseHandlerType(data, hdlr) == Mp4Type.soun) {
                    return parseAudioTrack(data, trak, mdia, movieTimescale)
                }
            }
            offset = trak.end
        }
        return null
    }

    internal fun parseMovieTimescale(data: ByteArray, mvhd: Mp4Box): Long {
        val cursor = Mp4Cursor(data, mvhd.payloadStart, mvhd.end)
        val fullBox = cursor.u32()
        val version = ((fullBox ushr 24) and 0xFF).toInt()
        if (version != 0 && version != 1) malformedBox("mvhd 版本不支持：$version")
        cursor.skip(if (version == 0) 8 else 16)
        val timescale = cursor.u32()
        if (timescale <= 0L) malformedBox("mvhd 时间刻度非法：$timescale")
        return timescale
    }

    internal fun parseHandlerType(data: ByteArray, hdlr: Mp4Box): Int {
        val cursor = Mp4Cursor(data, hdlr.payloadStart, hdlr.end)
        cursor.skip(4) // version/flags
        cursor.skip(4) // pre_defined
        return cursor.u32().toInt()
    }

    private fun parseAudioTrack(
        data: ByteArray,
        trak: Mp4Box,
        mdia: Mp4Box,
        movieTimescale: Long,
    ): Mp4ParsedTrack? {
        val tkhd = findChildOfType(data, trak, Mp4Type.tkhd)
            ?: malformedBox("MP4 trak 缺少 tkhd")
        val tkhdDuration = parseTkhd(data, tkhd).durationUnits
        val mdhd = findChildOfType(data, mdia, Mp4Type.mdhd)
            ?: malformedBox("MP4 mdia 缺少 mdhd")
        val trackTimescale = parseMdhd(data, mdhd).timescale
        val minf = findChildOfType(data, mdia, Mp4Type.minf)
            ?: malformedBox("MP4 mdia 缺少 minf")
        val stbl = findChildOfType(data, minf, Mp4Type.stbl)
            ?: malformedBox("MP4 minf 缺少 stbl")
        val stsd = findChildOfType(data, stbl, Mp4Type.stsd)
            ?: malformedBox("MP4 stbl 缺少 stsd")
        val format = Mp4Codec.parseFirstEntry(data, stsd) ?: return null
        val editList = parseEditList(data, trak)
        val tableResult = Mp4SampleTables.build(
            data = data,
            stbl = stbl,
            formatSampleRate = format.sampleRate,
            isAac = format is AacStreamFormat,
            editDurations = editList?.durations,
            editMediaTimes = editList?.mediaTimes,
            movieTimescale = movieTimescale,
            trackTimescale = trackTimescale,
        )
        if (tableResult.table.sampleCount == 0) return null
        val trackDurationUs = tkhdDuration?.let {
            Mp4SampleTables.scaleToUs(it, movieTimescale)
        }
        val durationUs = trackDurationUs ?: tableResult.table.durationUs
        return Mp4ParsedTrack(
            format = format,
            sampleTable = tableResult.table,
            durationUs = durationUs,
            encoderDelaySamples = tableResult.encoderDelaySamples,
            encoderPaddingSamples = tableResult.encoderPaddingSamples,
        )
    }

    internal fun parseTkhd(data: ByteArray, tkhd: Mp4Box): Mp4TkhdInfo {
        val cursor = Mp4Cursor(data, tkhd.payloadStart, tkhd.end)
        val fullBox = cursor.u32()
        val version = ((fullBox ushr 24) and 0xFF).toInt()
        if (version != 0 && version != 1) malformedBox("tkhd 版本不支持：$version")
        cursor.skip(if (version == 0) 8 else 16)
        val trackId = cursor.u32().toInt()
        cursor.skip(4) // reserved
        val durationUnits = readUnknownableDuration(cursor, if (version == 0) 4 else 8)
        return Mp4TkhdInfo(trackId, durationUnits)
    }

    internal fun parseMdhd(data: ByteArray, mdhd: Mp4Box): Mp4MdhdInfo {
        val cursor = Mp4Cursor(data, mdhd.payloadStart, mdhd.end)
        val fullBox = cursor.u32()
        val version = ((fullBox ushr 24) and 0xFF).toInt()
        if (version != 0 && version != 1) malformedBox("mdhd 版本不支持：$version")
        cursor.skip(if (version == 0) 8 else 16)
        val timescale = cursor.u32()
        if (timescale <= 0L) malformedBox("mdhd 时间刻度非法：$timescale")
        val durationUnits = readUnknownableDuration(cursor, if (version == 0) 4 else 8)
        return Mp4MdhdInfo(timescale, durationUnits)
    }

    internal fun readUnknownableDuration(cursor: Mp4Cursor, byteCount: Int): Long? {
        if (cursor.isNextAllOnes(byteCount)) {
            cursor.skip(byteCount)
            return null
        }
        val value = if (byteCount == 4) cursor.u32() else cursor.u64()
        return if (value == 0L) null else value
    }

    internal fun parseEditList(data: ByteArray, trak: Mp4Box): EditList? {
        val edts = findChildOfType(data, trak, Mp4Type.edts) ?: return null
        val elst = findChildOfType(data, edts, Mp4Type.elst) ?: return null
        val cursor = Mp4Cursor(data, elst.payloadStart, elst.end)
        val fullBox = cursor.u32()
        val version = ((fullBox ushr 24) and 0xFF).toInt()
        if (version != 0 && version != 1) malformedBox("elst 版本不支持：$version")
        val entryCount = cursor.u32()
        if (entryCount < 0L || entryCount > 65_535L) malformedBox("elst 条目数非法：$entryCount")
        val durations = LongArray(entryCount.toInt())
        val mediaTimes = LongArray(entryCount.toInt())
        for (index in 0 until entryCount.toInt()) {
            durations[index] = if (version == 1) cursor.u64() else cursor.u32()
            mediaTimes[index] = if (version == 1) cursor.i64() else cursor.i32().toLong()
            val mediaRateInteger = cursor.i16()
            cursor.skip(2) // media_rate_fraction
            if (mediaRateInteger != 1) {
                throw DemuxException.UnsupportedContainer(
                    "不支持的 elst 媒体速率：$mediaRateInteger",
                )
            }
        }
        return EditList(durations, mediaTimes)
    }
}
