package com.yichao.evilgodxu.data.music.playback.container.mp4

import com.yichao.evilgodxu.data.music.playback.container.AudioStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.DemuxException

/** trex/tfhd 默认样本参数；未声明的字段保持 null 以便识别缺失默认值 */
internal data class Mp4FragmentDefaults(
    val duration: Int? = null,
    val size: Int? = null,
    val flags: Int? = null,
)

internal class Mp4FragmentInit(
    val trackId: Int,
    val format: AudioStreamFormat,
    val trackTimescale: Long,
    val movieTimescale: Long,
    /** mehd 平均分片时长（按电影时间刻度换算），存在时优先作为总时长 */
    val mehdDurationUs: Long?,
    /** tkhd 轨道时长（按电影时间刻度换算） */
    val tkhdDurationUs: Long?,
    /** mdhd 声明时长，0 与全 1 视为未知 */
    val mediaDurationUs: Long?,
    val editList: EditList?,
    val defaults: Mp4FragmentDefaults,
) {
    /** 与 Media3 Track.durationUs 同源：mehd 优先，否则 tkhd */
    val trackDurationUs: Long? get() = mehdDurationUs ?: tkhdDurationUs
}

/** 分片 MP4 初始化段（moov + mvex）解析：只取首条音频轨 */
internal object Mp4FragmentInitParser {

    fun parse(data: ByteArray, moov: Mp4Box): Mp4FragmentInit? {
        val mvhd = findChildOfType(data, moov, Mp4Type.mvhd)
            ?: malformedBox("MP4 moov 缺少 mvhd")
        val movieTimescale = Mp4TrackParser.parseMovieTimescale(data, mvhd)
        val mvex = findChildOfType(data, moov, Mp4Type.mvex)
            ?: malformedBox("分片 MP4 moov 缺少 mvex")
        var mehdUnits: Long? = null
        val trexById = LinkedHashMap<Int, Mp4FragmentDefaults>()
        for (child in childrenOf(data, mvex)) {
            when (child.type) {
                Mp4Type.mehd -> mehdUnits = parseMehd(data, child)
                Mp4Type.trex -> {
                    val (trackId, defaults) = parseTrex(data, child)
                    trexById[trackId] = defaults
                }
            }
        }
        var offset = moov.payloadStart
        while (offset < moov.end) {
            val trak = readBox(data, offset, moov.end)
            if (trak.type == Mp4Type.trak) {
                val mdia = findChildOfType(data, trak, Mp4Type.mdia)
                    ?: malformedBox("MP4 trak 缺少 mdia")
                val hdlr = findChildOfType(data, mdia, Mp4Type.hdlr)
                    ?: malformedBox("MP4 mdia 缺少 hdlr")
                if (Mp4TrackParser.parseHandlerType(data, hdlr) == Mp4Type.soun) {
                    return parseAudioTrack(
                        data = data,
                        trak = trak,
                        mdia = mdia,
                        movieTimescale = movieTimescale,
                        mehdUnits = mehdUnits,
                        trexById = trexById,
                    )
                }
            }
            offset = trak.end
        }
        return null
    }

    private fun parseAudioTrack(
        data: ByteArray,
        trak: Mp4Box,
        mdia: Mp4Box,
        movieTimescale: Long,
        mehdUnits: Long?,
        trexById: Map<Int, Mp4FragmentDefaults>,
    ): Mp4FragmentInit? {
        val tkhd = findChildOfType(data, trak, Mp4Type.tkhd)
            ?: malformedBox("MP4 trak 缺少 tkhd")
        val tkhdInfo = Mp4TrackParser.parseTkhd(data, tkhd)
        val mdhd = findChildOfType(data, mdia, Mp4Type.mdhd)
            ?: malformedBox("MP4 mdia 缺少 mdhd")
        val mdhdInfo = Mp4TrackParser.parseMdhd(data, mdhd)
        val minf = findChildOfType(data, mdia, Mp4Type.minf)
            ?: malformedBox("MP4 mdia 缺少 minf")
        val stbl = findChildOfType(data, minf, Mp4Type.stbl)
            ?: malformedBox("MP4 minf 缺少 stbl")
        val stsd = findChildOfType(data, stbl, Mp4Type.stsd)
            ?: malformedBox("MP4 stbl 缺少 stsd")
        val format = Mp4Codec.parseFirstEntry(data, stsd) ?: return null
        if (hasInitialSamples(data, stbl)) {
            throw DemuxException.UnsupportedContainer("带初始样本的分片 MP4 暂未支持")
        }
        val mehdDurationUs = mehdUnits?.let {
            Mp4SampleTables.scaleToUs(it, movieTimescale)
        }
        val tkhdDurationUs = tkhdInfo.durationUnits?.let {
            Mp4SampleTables.scaleToUs(it, movieTimescale)
        }
        val mediaDurationUs = mdhdInfo.durationUnits?.let {
            Mp4SampleTables.scaleToUs(it, mdhdInfo.timescale)
        }
        val defaults = trexById[tkhdInfo.trackId]
            ?: trexById.values.singleOrNull()
            ?: Mp4FragmentDefaults()
        return Mp4FragmentInit(
            trackId = tkhdInfo.trackId,
            format = format,
            trackTimescale = mdhdInfo.timescale,
            movieTimescale = movieTimescale,
            mehdDurationUs = mehdDurationUs,
            tkhdDurationUs = tkhdDurationUs,
            mediaDurationUs = mediaDurationUs,
            editList = Mp4TrackParser.parseEditList(data, trak),
            defaults = defaults,
        )
    }

    private fun hasInitialSamples(data: ByteArray, stbl: Mp4Box): Boolean {
        val stsz = findChildOfType(data, stbl, Mp4Type.stsz)
        if (stsz != null) {
            val cursor = Mp4Cursor(data, stsz.payloadStart, stsz.end)
            cursor.skip(4)
            cursor.skip(4) // sample_size
            return cursor.u32() > 0L
        }
        val stz2 = findChildOfType(data, stbl, Mp4Type.stz2) ?: return false
        val cursor = Mp4Cursor(data, stz2.payloadStart, stz2.end)
        cursor.skip(4)
        cursor.skip(3)
        cursor.skip(1) // field_size
        return cursor.u32() > 0L
    }

    private fun parseMehd(data: ByteArray, box: Mp4Box): Long {
        val cursor = Mp4Cursor(data, box.payloadStart, box.end)
        val fullBox = cursor.u32()
        val version = ((fullBox ushr 24) and 0xFF).toInt()
        return when (version) {
            0 -> cursor.u32()
            1 -> cursor.u64()
            else -> malformedBox("mehd 版本不支持：$version")
        }
    }

    private fun parseTrex(data: ByteArray, box: Mp4Box): Pair<Int, Mp4FragmentDefaults> {
        val cursor = Mp4Cursor(data, box.payloadStart, box.end)
        cursor.skip(4)
        val trackId = cursor.u32().toInt()
        cursor.skip(4) // default_sample_description_index
        val duration = readNonNegativeInt(cursor, "trex 默认时长")
        val size = readNonNegativeInt(cursor, "trex 默认大小")
        val flags = cursor.i32()
        return trackId to Mp4FragmentDefaults(duration = duration, size = size, flags = flags)
    }

    internal fun readNonNegativeInt(cursor: Mp4Cursor, field: String): Int {
        val value = cursor.u32()
        if (value > Int.MAX_VALUE) malformedBox("$field 超出范围：$value")
        return value.toInt()
    }
}