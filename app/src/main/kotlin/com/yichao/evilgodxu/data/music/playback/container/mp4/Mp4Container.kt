package com.yichao.evilgodxu.data.music.playback.container.mp4

import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamInfo
import com.yichao.evilgodxu.data.music.playback.container.ContainerOpener
import com.yichao.evilgodxu.data.music.playback.container.DemuxException
import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import com.yichao.evilgodxu.data.music.playback.container.readBytes

/**
 * 非分片 MP4/M4A 容器探测与打开。
 *
 * 顺序扫描 top-level box 定位 ftyp/moov/mdat，读取 moov 后只解析首条音频轨；
 * 分片 MP4（moof/mvex）不在本入口范围，抛出未支持容器异常交由后续实现。
 */
/** 顶层扫描结果：moov 位置、分片 moof/sidx 位置与首个媒体 atom 偏移 */
internal class Mp4TopScan(
    val seenMp4: Boolean,
    val moov: Mp4SourceBox?,
    val fragmented: Boolean,
    val moofs: List<Mp4SourceBox>,
    val sidxs: List<Mp4SourceBox>,
    val firstMediaPosition: Long?,
)

internal object Mp4Container : ContainerOpener {

    override fun open(source: RandomAccessSource): AudioDemuxer? {
        if (source.size < 8L) return null
        val scan = scanTopLevel(source) ?: return null
        if (!scan.seenMp4) return null
        val moov = scan.moov
            ?: throw DemuxException.MalformedContainer("MP4 缺少 moov")
        if (moov.size > Int.MAX_VALUE.toLong()) {
            throw DemuxException.MalformedContainer("moov 体积过大：${moov.size}")
        }
        val moovData = source.readBytes(moov.start, moov.size.toInt())
        val moovBox = Mp4Box(Mp4Type.moov, 0, moov.headerSize, moov.size.toInt())
        val hasMvex = findChildOfType(moovData, moovBox, Mp4Type.mvex) != null
        if (scan.fragmented || hasMvex) {
            return Mp4FragmentContainer.open(source, moovData, moovBox, scan)
        }
        val track = Mp4TrackParser.parseFirstAudioTrack(moovData, moovBox) ?: return null
        val table = track.sampleTable
        val dataStartOffset = table.dataStartOffset
        val dataLength = (table.dataEndOffset - dataStartOffset).coerceAtLeast(0L)
        val info = AudioStreamInfo(
            format = track.format,
            dataStartOffset = dataStartOffset,
            dataLengthBytes = dataLength,
            durationUs = track.durationUs,
            encoderDelaySamples = track.encoderDelaySamples,
            encoderPaddingSamples = track.encoderPaddingSamples,
        )
        return Mp4Demuxer(
            source = source,
            info = info,
            table = table,
            seekIndex = Mp4SeekIndex(table, track.durationUs),
        )
    }

    private fun scanTopLevel(source: RandomAccessSource): Mp4TopScan? {
        var cursor = 0L
        var seenMp4 = false
        var ftypSeen = false
        var ftypCompatible = false
        var moov: Mp4SourceBox? = null
        var fragmented = false
        val moofs = mutableListOf<Mp4SourceBox>()
        val sidxs = mutableListOf<Mp4SourceBox>()
        var firstMediaPosition: Long? = null
        while (cursor < source.size) {
            if (source.size - cursor < 8L) {
                if (seenMp4) break
                return null
            }
            val headerBytes = source.readBytes(cursor, minOf(16L, source.size - cursor).toInt())
            val headerCursor = Mp4Cursor(headerBytes, 0, headerBytes.size)
            val size32 = headerCursor.u32()
            val type = headerCursor.u32().toInt()
            var headerSize = 8
            var size: Long = size32
            if (size32 == 1L) {
                if (headerBytes.size < 16) {
                    if (seenMp4) throw DemuxException.MalformedContainer("box largesize 头截断")
                    return null
                }
                size = headerCursor.u64()
                headerSize = 16
            } else if (size32 == 0L) {
                size = source.size - cursor
            }
            if (size < headerSize.toLong()) {
                if (type == Mp4Type.free && headerSize == 8) {
                    size = 8L
                } else if (seenMp4) {
                    throw DemuxException.MalformedContainer(
                        "MP4 box 大小非法：type=0x${type.toString(16)} size=$size",
                    )
                } else {
                    return null
                }
            }
            var boxEnd = cursor + size
            if (size > source.size - cursor) {
                if (type == Mp4Type.mdat) {
                    boxEnd = source.size
                    size = boxEnd - cursor
                } else if (type == Mp4Type.moof && (seenMp4 || ftypSeen)) {
                    // 尾部分片截断：保留此前完整分片
                    break
                } else if (seenMp4 || ftypSeen) {
                    throw DemuxException.MalformedContainer(
                        "MP4 box 越过文件末尾：type=0x${type.toString(16)}",
                    )
                } else {
                    return null
                }
            }
            when (type) {
                Mp4Type.ftyp -> {
                    ftypSeen = true
                    val payloadSize = size - headerSize
                    if (payloadSize < 8L) return null
                    val available = minOf(payloadSize, 4096L).toInt()
                    val payload = source.readBytes(cursor + headerSize, available)
                    if (!isFtypCompatible(payload)) return null
                    ftypCompatible = true
                    seenMp4 = true
                }

                Mp4Type.moov -> {
                    if (moov == null) {
                        moov = Mp4SourceBox(type, cursor, headerSize, size)
                    }
                    seenMp4 = true
                }

                Mp4Type.mdat -> {
                    seenMp4 = true
                    if (firstMediaPosition == null) firstMediaPosition = cursor
                }

                Mp4Type.moof -> {
                    fragmented = true
                    moofs += Mp4SourceBox(type, cursor, headerSize, size)
                    if (firstMediaPosition == null) firstMediaPosition = cursor
                }

                Mp4Type.mvex -> fragmented = true

                Mp4Type.sidx -> sidxs += Mp4SourceBox(type, cursor, headerSize, size)

                else -> Unit
            }
            cursor = boxEnd
        }
        if (ftypSeen && !ftypCompatible) return null
        return Mp4TopScan(
            seenMp4 = seenMp4,
            moov = moov,
            fragmented = fragmented,
            moofs = moofs,
            sidxs = sidxs,
            firstMediaPosition = firstMediaPosition,
        )
    }

    private fun isFtypCompatible(payload: ByteArray): Boolean {
        if (payload.size < 8) return false
        val cursor = Mp4Cursor(payload, 0, payload.size)
        val majorBrand = cursor.u32().toInt()
        cursor.skip(4) // minor_version
        if (isCompatibleBrand(majorBrand)) return true
        while (cursor.remaining >= 4) {
            if (isCompatibleBrand(cursor.u32().toInt())) return true
        }
        return false
    }

    private fun isCompatibleBrand(brand: Int): Boolean {
        if ((brand ushr 8) == 0x00336770) return true // 3gp*
        return brand in COMPATIBLE_BRANDS
    }

    private val COMPATIBLE_BRANDS: Set<Int> = listOf(
        "isom", "iso2", "iso3", "iso4", "iso5", "iso6", "iso9",
        "avc1", "hvc1", "hev1", "av01", "mp41", "mp42",
        "3g2a", "3g2b", "3gr6", "3gs6", "3ge6", "3gg6",
        "M4V ", "M4A ", "M4B ", "M4P ", "f4v ", "kddi", "M4VP",
        "qt  ", "MSNV", "dby1", "isml", "piff",
    ).map { brandToInt(it) }.toSet()

    private fun brandToInt(text: String): Int {
        var value = 0
        for (character in text) {
            value = (value shl 8) or character.code
        }
        return value
    }
}
