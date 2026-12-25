package com.yichao.evilgodxu.data.music.playback.container.mkv

import com.yichao.evilgodxu.data.music.playback.audio.bitDepth

/** 解析出的 Matroska 轨道元数据（尚未映射为 AudioStreamFormat） */
internal class MkvTrackInfo(
    val trackNumber: Long,
    val codecId: String,
    val codecPrivate: ByteArray?,
    val codecDelayNs: Long,
    val seekPreRollNs: Long,
    val defaultDurationNs: Long,
    val samplingFrequency: Double,
    val channelCount: Int,
    val bitDepth: Int,
    val encrypted: Boolean,
    val compressed: Boolean,
) {
    val sampleRate: Int get() = samplingFrequency.toInt()
}

/** Tracks 元素解析：取首条 TrackType=2 的音频轨，保留编码私有数据与元数据 */
internal object MkvTrackParser {

    private const val TRACK_TYPE_AUDIO = 2

    fun parseFirstAudioTrack(data: ByteArray, start: Int, end: Int): MkvTrackInfo? {
        val cursor = EbmlCursor(data, start, end)
        while (cursor.position < end) {
            val header = cursor.readHeader()
            if (header.id == MkvId.TRACK_ENTRY) {
                val entry = parseTrackEntry(data, header)
                if (entry.trackType == TRACK_TYPE_AUDIO) return entry.build()
            }
            cursor.position = header.contentEnd
        }
        return null
    }

    private class EntryBuilder {
        var trackNumber = 0L
        var trackType = 0
        var codecId: String? = null
        var codecPrivate: ByteArray? = null
        var codecDelayNs = 0L
        var seekPreRollNs = 0L
        var defaultDurationNs = 0L
        var samplingFrequency = 8_000.0
        var channelCount = 1
        var bitDepth = -1
        var encrypted = false
        var compressed = false

        fun build(): MkvTrackInfo {
            if (trackNumber <= 0L) ebmlMalformed("Matroska 音轨缺少合法 TrackNumber")
            val codec = codecId
            if (codec.isNullOrEmpty()) ebmlMalformed("Matroska 音轨缺少 CodecID")
            if (samplingFrequency <= 0.0) {
                ebmlMalformed("Matroska 音轨采样率非法：$samplingFrequency")
            }
            if (channelCount <= 0) ebmlMalformed("Matroska 音轨声道数非法：$channelCount")
            return MkvTrackInfo(
                trackNumber = trackNumber,
                codecId = codec,
                codecPrivate = codecPrivate,
                codecDelayNs = codecDelayNs,
                seekPreRollNs = seekPreRollNs,
                defaultDurationNs = defaultDurationNs,
                samplingFrequency = samplingFrequency,
                channelCount = channelCount,
                bitDepth = bitDepth,
                encrypted = encrypted,
                compressed = compressed,
            )
        }
    }

    private fun parseTrackEntry(data: ByteArray, header: EbmlByteHeader): EntryBuilder {
        val entry = EntryBuilder()
        val cursor = EbmlCursor(data, header.contentStart, header.contentEnd)
        while (cursor.position < header.contentEnd) {
            val child = cursor.readHeader()
            when (child.id) {
                MkvId.TRACK_NUMBER -> entry.trackNumber = cursor.readUInt(child)
                MkvId.TRACK_TYPE -> entry.trackType = cursor.readUInt(child).toInt()
                MkvId.CODEC_ID -> entry.codecId = cursor.readString(child)
                MkvId.CODEC_PRIVATE -> entry.codecPrivate = cursor.readBinary(child)
                MkvId.CODEC_DELAY -> entry.codecDelayNs = cursor.readUInt(child)
                MkvId.SEEK_PRE_ROLL -> entry.seekPreRollNs = cursor.readUInt(child)
                MkvId.DEFAULT_DURATION -> entry.defaultDurationNs = cursor.readUInt(child)
                MkvId.AUDIO -> parseAudio(data, child, entry)
                MkvId.CONTENT_ENCODINGS -> parseContentEncodings(data, child, entry)
            }
            cursor.position = child.contentEnd
        }
        return entry
    }

    private fun parseAudio(data: ByteArray, header: EbmlByteHeader, entry: EntryBuilder) {
        val cursor = EbmlCursor(data, header.contentStart, header.contentEnd)
        while (cursor.position < header.contentEnd) {
            val child = cursor.readHeader()
            when (child.id) {
                MkvId.SAMPLING_FREQUENCY -> entry.samplingFrequency = cursor.readFloat(child)
                MkvId.CHANNELS -> entry.channelCount = cursor.readUInt(child).toInt()
                MkvId.BIT_DEPTH -> entry.bitDepth = cursor.readUInt(child).toInt()
            }
            cursor.position = child.contentEnd
        }
    }

    private fun parseContentEncodings(data: ByteArray, header: EbmlByteHeader, entry: EntryBuilder) {
        val cursor = EbmlCursor(data, header.contentStart, header.contentEnd)
        while (cursor.position < header.contentEnd) {
            val encoding = cursor.readHeader()
            if (encoding.id == MkvId.CONTENT_ENCODING) {
                val inner = EbmlCursor(data, encoding.contentStart, encoding.contentEnd)
                while (inner.position < encoding.contentEnd) {
                    val child = inner.readHeader()
                    when (child.id) {
                        MkvId.CONTENT_COMPRESSION -> entry.compressed = true
                        MkvId.CONTENT_ENCRYPTION -> entry.encrypted = true
                    }
                    inner.position = child.contentEnd
                }
            }
            cursor.position = encoding.contentEnd
        }
    }
}