package com.yichao.evilgodxu.core.audio

import com.yichao.evilgodxu.core.audio.mkv.MkvId
import com.yichao.evilgodxu.core.audio.stream.bitDepth
import java.io.ByteArrayOutputStream

internal enum class MkvLacing { None, Xiph, Fixed, Ebml }

internal data class MkvCuePoint(
    val timeTicks: Long,
    val clusterIndex: Int,
    val track: Long = 1,
)

internal data class MkvCueSpec(
    val timeTicks: Long,
    val track: Long,
    val clusterPosition: Long,
)

/** 代码内合成 Matroska/WebM 字节的夹具：EBML 基本元素、块 lacing、SeekHead 与 Cues 联动布局 */
internal object MkvFixtures {

    const val MATROSKA = "matroska"
    const val WEBM = "webm"

    fun concat(vararg chunks: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        chunks.forEach { out.write(it) }
        return out.toByteArray()
    }

    fun idBytes(id: Int): ByteArray {
        val full = byteArrayOf(
            (id ushr 24).toByte(),
            (id ushr 16).toByte(),
            (id ushr 8).toByte(),
            id.toByte(),
        )
        var start = 0
        while (start < 3 && full[start].toInt() == 0) start++
        return full.copyOfRange(start, 4)
    }

    fun idBytesPadded4(id: Int): ByteArray = byteArrayOf(
        (id ushr 24).toByte(),
        (id ushr 16).toByte(),
        (id ushr 8).toByte(),
        id.toByte(),
    )

    /** 最短 EBML 变长长度编码（保留全 1 表示未知，因此长度值不能正好全 1） */
    fun sizeBytes(size: Int, length: Int = 0): ByteArray {
        var needed = 1
        while (needed < 8 && size.toLong() >= (1L shl (7 * needed)) - 1L) needed++
        val actual = if (length > 0) length else needed
        val bytes = ByteArray(actual)
        var value = size
        for (index in actual - 1 downTo 0) {
            bytes[index] = (value and 0xFF).toByte()
            value = value ushr 8
        }
        bytes[0] = (bytes[0].toInt() or (0x80 ushr (actual - 1))).toByte()
        return bytes
    }

    fun unknownSizeBytes(length: Int = 8): ByteArray {
        val bytes = ByteArray(length) { 0xFF.toByte() }
        val marker = 0x80 ushr (length - 1)
        bytes[0] = ((0x80 ushr (length - 1)) or (marker - 1)).toByte()
        return bytes
    }

    fun element(id: Int, payload: ByteArray): ByteArray = concat(idBytes(id), sizeBytes(payload.size), payload)

    fun master(id: Int, vararg children: ByteArray): ByteArray = element(id, concat(*children))

    fun masterUnknownSize(id: Int, vararg children: ByteArray): ByteArray =
        concat(idBytes(id), unknownSizeBytes(), concat(*children))

    fun uintBytes(value: Long, length: Int = 0): ByteArray {
        var needed = 1
        while (needed < 8 && (value ushr (8 * needed)) != 0L) needed++
        val actual = if (length > 0) length else needed
        val bytes = ByteArray(actual)
        for (index in 0 until actual) {
            bytes[actual - 1 - index] = ((value ushr (8 * index)) and 0xFF).toByte()
        }
        return bytes
    }

    fun uintElement(id: Int, value: Long, length: Int = 0): ByteArray =
        element(id, uintBytes(value, length))

    fun signedBytes(value: Long, length: Int = 1): ByteArray {
        val bytes = ByteArray(length)
        for (index in 0 until length) {
            bytes[length - 1 - index] = ((value ushr (8 * index)) and 0xFF).toByte()
        }
        return bytes
    }

    fun signedElement(id: Int, value: Long, length: Int = 1): ByteArray =
        element(id, signedBytes(value, length))

    fun floatElement(id: Int, value: Double, asFloat32: Boolean = false): ByteArray {
        val payload = if (asFloat32) {
            uintBytes(java.lang.Float.floatToRawIntBits(value.toFloat()).toLong() and 0xFFFFFFFFL, 4)
        } else {
            uintBytes(java.lang.Double.doubleToRawLongBits(value), 8)
        }
        return element(id, payload)
    }

    fun stringElement(id: Int, text: String): ByteArray = element(id, text.toByteArray(Charsets.UTF_8))

    fun binaryElement(id: Int, bytes: ByteArray): ByteArray = element(id, bytes)

    fun ebmlHeader(docType: String = MATROSKA): ByteArray = master(
        MkvId.EBML,
        uintElement(0x4286, 1),
        uintElement(MkvId.EBML_READ_VERSION, 1),
        uintElement(0x42F2, 4),
        uintElement(0x42F3, 8),
        stringElement(MkvId.DOC_TYPE, docType),
        uintElement(0x4287, 4),
        uintElement(MkvId.DOC_TYPE_READ_VERSION, 2),
    )

    fun info(
        timecodeScale: Long? = 1_000_000L,
        durationTicks: Double? = null,
        durationAsFloat32: Boolean = false,
    ): ByteArray {
        val children = mutableListOf<ByteArray>()
        children += stringElement(0x4D80, "MkvFixtures")
        children += stringElement(0x5741, "MkvFixtures")
        if (timecodeScale != null) children += uintElement(MkvId.TIMECODE_SCALE, timecodeScale)
        if (durationTicks != null) children += floatElement(MkvId.DURATION, durationTicks, durationAsFloat32)
        return master(MkvId.INFO, *children.toTypedArray())
    }

    fun tracks(vararg entries: ByteArray): ByteArray = master(MkvId.TRACKS, *entries)

    fun audioTrack(
        number: Long = 1,
        codecId: String,
        codecPrivate: ByteArray? = null,
        codecDelayNs: Long? = null,
        seekPreRollNs: Long? = null,
        defaultDurationNs: Long? = null,
        channels: Int = 2,
        samplingFrequency: Double = 48_000.0,
        bitDepth: Int? = null,
        encrypted: Boolean = false,
        compressed: Boolean = false,
        includeTrackType: Boolean = true,
    ): ByteArray {
        val children = mutableListOf<ByteArray>()
        children += uintElement(MkvId.TRACK_NUMBER, number)
        children += uintElement(0x73C5, number)
        if (includeTrackType) children += uintElement(MkvId.TRACK_TYPE, 2)
        if (codecPrivate != null) children += binaryElement(MkvId.CODEC_PRIVATE, codecPrivate)
        children += stringElement(MkvId.CODEC_ID, codecId)
        if (codecDelayNs != null) children += uintElement(MkvId.CODEC_DELAY, codecDelayNs)
        if (seekPreRollNs != null) children += uintElement(MkvId.SEEK_PRE_ROLL, seekPreRollNs)
        if (defaultDurationNs != null) children += uintElement(MkvId.DEFAULT_DURATION, defaultDurationNs)
        val audioChildren = mutableListOf<ByteArray>()
        audioChildren += floatElement(MkvId.SAMPLING_FREQUENCY, samplingFrequency)
        audioChildren += uintElement(MkvId.CHANNELS, channels.toLong())
        if (bitDepth != null) audioChildren += uintElement(MkvId.BIT_DEPTH, bitDepth.toLong())
        children += master(MkvId.AUDIO, *audioChildren.toTypedArray())
        if (encrypted) {
            children += master(
                MkvId.CONTENT_ENCODINGS,
                master(
                    MkvId.CONTENT_ENCODING,
                    master(MkvId.CONTENT_ENCRYPTION, uintElement(0x47E1, 5)),
                ),
            )
        }
        if (compressed) {
            children += master(
                MkvId.CONTENT_ENCODINGS,
                master(
                    MkvId.CONTENT_ENCODING,
                    master(
                        MkvId.CONTENT_COMPRESSION,
                        uintElement(0x4254, 3),
                        binaryElement(0x4255, byteArrayOf(0xAA.toByte(), 0xBB.toByte())),
                    ),
                ),
            )
        }
        return master(MkvId.TRACK_ENTRY, *children.toTypedArray())
    }

    fun videoTrack(number: Long = 1): ByteArray = master(
        MkvId.TRACK_ENTRY,
        uintElement(MkvId.TRACK_NUMBER, number),
        uintElement(MkvId.TRACK_TYPE, 1),
        stringElement(MkvId.CODEC_ID, "V_VP8"),
    )

    fun cluster(
        timestampTicks: Long,
        vararg children: ByteArray,
        unknownSize: Boolean = false,
        extraBeforeTimestamp: List<ByteArray> = emptyList(),
    ): ByteArray {
        val body = concat(
            *extraBeforeTimestamp.toTypedArray(),
            uintElement(MkvId.TIMESTAMP, timestampTicks),
            *children,
        )
        return if (unknownSize) {
            masterUnknownSize(MkvId.CLUSTER, body)
        } else {
            master(MkvId.CLUSTER, body)
        }
    }

    fun blockContent(
        track: Long = 1,
        timecode: Int,
        keyframe: Boolean = true,
        lacing: MkvLacing = MkvLacing.None,
        samples: List<ByteArray>,
    ): ByteArray {
        require(samples.isNotEmpty()) { "块至少包含一个样本" }
        when (lacing) {
            MkvLacing.None -> require(samples.size == 1) { "无 lacing 只能包含单样本" }
            MkvLacing.Fixed -> require(samples.all { it.size == samples[0].size }) { "固定 lacing 样本等长" }
            else -> Unit
        }
        val out = ByteArrayOutputStream()
        writeVarintWithMarker(out, track, 1)
        out.write((timecode ushr 8) and 0xFF)
        out.write(timecode and 0xFF)
        val lacingBits = when (lacing) {
            MkvLacing.None -> 0
            MkvLacing.Xiph -> 1
            MkvLacing.Fixed -> 2
            MkvLacing.Ebml -> 3
        }
        var flags = (lacingBits shl 1)
        if (keyframe) flags = flags or 0x80
        out.write(flags)
        if (lacing != MkvLacing.None) out.write(samples.size - 1)
        when (lacing) {
            MkvLacing.None, MkvLacing.Fixed -> Unit
            MkvLacing.Xiph -> {
                for (index in 0 until samples.size - 1) {
                    var size = samples[index].size
                    while (size >= 255) {
                        out.write(255)
                        size -= 255
                    }
                    out.write(size)
                }
            }

            MkvLacing.Ebml -> {
                for (index in 0 until samples.size - 1) {
                    val size = samples[index].size
                    if (index == 0) {
                        writeEbmlUnsignedVint(out, size)
                    } else {
                        val delta = size - samples[index - 1].size
                        writeEbmlSignedDelta(out, delta)
                    }
                }
            }
        }
        samples.forEach { out.write(it) }
        return out.toByteArray()
    }

    fun simpleBlockElement(
        track: Long = 1,
        timecode: Int,
        keyframe: Boolean = true,
        lacing: MkvLacing = MkvLacing.None,
        samples: List<ByteArray>,
    ): ByteArray = element(MkvId.SIMPLE_BLOCK, blockContent(track, timecode, keyframe, lacing, samples))

    fun blockGroupElement(
        track: Long = 1,
        timecode: Int,
        samples: List<ByteArray>,
        durationTicks: Long? = null,
        lacing: MkvLacing = MkvLacing.None,
        extra: List<ByteArray> = emptyList(),
        blockFirst: Boolean = true,
    ): ByteArray {
        val block = binaryElement(
            MkvId.BLOCK,
            blockContent(track, timecode, keyframe = false, lacing = lacing, samples = samples),
        )
        val children = mutableListOf<ByteArray>()
        if (blockFirst) children += block
        if (durationTicks != null) children += uintElement(MkvId.BLOCK_DURATION, durationTicks)
        children += extra
        if (!blockFirst) children += block
        return master(MkvId.BLOCK_GROUP, *children.toTypedArray())
    }

    fun cuesElement(cues: List<MkvCueSpec>): ByteArray = master(
        MkvId.CUES,
        *cues.map { cue ->
            master(
                MkvId.CUE_POINT,
                uintElement(MkvId.CUE_TIME, cue.timeTicks),
                master(
                    MkvId.CUE_TRACK_POSITIONS,
                    uintElement(MkvId.CUE_TRACK, cue.track),
                    uintElement(MkvId.CUE_CLUSTER_POSITION, cue.clusterPosition),
                ),
            )
        }.toTypedArray(),
    )

    fun seekHead(entries: List<Pair<Int, Long>>): ByteArray = master(
        MkvId.SEEK_HEAD,
        *entries.map { (seekId, position) ->
            master(
                0x4DBB,
                binaryElement(0x53AB, idBytesPadded4(seekId)),
                uintElement(0x53AC, position),
            )
        }.toTypedArray(),
    )

    /** 仅按给定 Segment 一级子元素组装文件 */
    fun file(
        vararg segmentChildren: ByteArray,
        docType: String = MATROSKA,
        segmentUnknownSize: Boolean = false,
    ): ByteArray {
        val header = ebmlHeader(docType)
        val segment = if (segmentUnknownSize) {
            masterUnknownSize(MkvId.SEGMENT, *segmentChildren)
        } else {
            master(MkvId.SEGMENT, *segmentChildren)
        }
        return concat(header, segment)
    }

    /**
     * 带 SeekHead 位置联动的标准文件：SeekHead 指向 Info/Tracks/Cues，Cues 指向各 Cluster 相对位置。
     * 需要 基准 识别可定位时使用（基准 只在 SeekHead 指明 Cues 时才建立索引）。
     */
    fun standardFile(
        clusters: List<ByteArray>,
        docType: String = MATROSKA,
        timecodeScale: Long? = 1_000_000L,
        durationTicks: Double? = null,
        durationAsFloat32: Boolean = false,
        trackEntries: List<ByteArray> = listOf(audioTrack(codecId = "A_OPUS", codecPrivate = opusCodecPrivate())),
        cuePoints: List<MkvCuePoint>? = null,
        includeInfo: Boolean = true,
        includeTracks: Boolean = true,
        includeSeekHead: Boolean = true,
        includeCues: Boolean = true,
        segmentUnknownSize: Boolean = false,
    ): ByteArray {
        val infoBytes = if (includeInfo) info(timecodeScale, durationTicks, durationAsFloat32) else null
        val tracksBytes = if (includeTracks) tracks(*trackEntries.toTypedArray()) else null
        var seekHeadSize = 0
        var seekHeadBytes = ByteArray(0)
        var cuesBytes: ByteArray? = null
        var clusterPositions = LongArray(clusters.size)
        for (attempt in 0 until 10) {
            var position = seekHeadSize.toLong()
            val infoPosition = position
            if (infoBytes != null) position += infoBytes.size
            val tracksPosition = position
            if (tracksBytes != null) position += tracksBytes.size
            clusterPositions = LongArray(clusters.size)
            for (index in clusters.indices) {
                clusterPositions[index] = position
                position += clusters[index].size
            }
            val cuesPosition = position
            val cueList = cuePoints
            val builtCues = if (includeCues && cueList != null && cueList.isNotEmpty()) {
                cuesElement(
                    cueList.map { MkvCueSpec(it.timeTicks, it.track, clusterPositions[it.clusterIndex]) },
                )
            } else {
                null
            }
            val entries = mutableListOf<Pair<Int, Long>>()
            if (infoBytes != null) entries += MkvId.INFO to infoPosition
            if (tracksBytes != null) entries += MkvId.TRACKS to tracksPosition
            if (builtCues != null) entries += MkvId.CUES to cuesPosition
            val builtSeekHead = if (includeSeekHead && entries.isNotEmpty()) seekHead(entries) else ByteArray(0)
            cuesBytes = builtCues
            seekHeadBytes = builtSeekHead
            if (builtSeekHead.size == seekHeadSize) break
            seekHeadSize = builtSeekHead.size
        }
        check(seekHeadBytes.size == seekHeadSize) { "SeekHead 布局未收敛" }
        val children = mutableListOf<ByteArray>()
        if (seekHeadBytes.isNotEmpty()) children += seekHeadBytes
        if (infoBytes != null) children += infoBytes
        if (tracksBytes != null) children += tracksBytes
        children += clusters
        if (cuesBytes != null) children += cuesBytes
        return file(*children.toTypedArray(), docType = docType, segmentUnknownSize = segmentUnknownSize)
    }

    private fun writeVarintWithMarker(out: ByteArrayOutputStream, value: Long, length: Int) {
        val bytes = ByteArray(length)
        var remaining = value
        for (index in length - 1 downTo 0) {
            bytes[index] = (remaining and 0xFF).toByte()
            remaining = remaining ushr 8
        }
        bytes[0] = (bytes[0].toInt() or (0x80 ushr (length - 1))).toByte()
        out.write(bytes)
    }

    private fun writeEbmlUnsignedVint(out: ByteArrayOutputStream, value: Int) {
        var length = 1
        while (length < 8 && value >= (1 shl (7 * length))) length++
        writeVarintWithMarker(out, value.toLong(), length)
    }

    private fun writeEbmlSignedDelta(out: ByteArrayOutputStream, delta: Int) {
        var leadingZeros = 0
        while (leadingZeros < 8) {
            val bits = 7 * (leadingZeros + 1)
            val bias = (1L shl (6 + leadingZeros * 7)) - 1L
            val encoded = delta.toLong() + bias
            if (encoded in 0 until (1L shl bits)) {
                writeVarintWithMarker(out, encoded, leadingZeros + 1)
                return
            }
            leadingZeros++
        }
        error("EBML lacing 差值无法编码：$delta")
    }

    // ---- 编码私有数据与首帧夹具 ----

    fun opusCodecPrivate(channels: Int = 2, preSkip: Int = 312, inputSampleRate: Long = 48_000L): ByteArray {
        val out = ByteArray(19)
        "OpusHead".toByteArray(Charsets.US_ASCII).copyInto(out)
        out[8] = 1
        out[9] = channels.toByte()
        out[10] = (preSkip and 0xFF).toByte()
        out[11] = ((preSkip ushr 8) and 0xFF).toByte()
        out[12] = (inputSampleRate and 0xFF).toByte()
        out[13] = ((inputSampleRate ushr 8) and 0xFF).toByte()
        out[14] = ((inputSampleRate ushr 16) and 0xFF).toByte()
        out[15] = ((inputSampleRate ushr 24) and 0xFF).toByte()
        out[16] = 0
        out[17] = 0
        out[18] = 0
        return out
    }

    fun vorbisIdentification(
        sampleRate: Int = 48_000,
        channels: Int = 2,
        blockSizeExponentByte: Int = 0xB8,
        bitrateNominal: Int = 128_000,
    ): ByteArray {
        val out = ByteArray(30)
        out[0] = 0x01
        "vorbis".toByteArray(Charsets.US_ASCII).copyInto(out, 1)
        out[11] = channels.toByte()
        writeLe32(out, 12, sampleRate.toLong())
        writeLe32(out, 16, 0L)
        writeLe32(out, 20, bitrateNominal.toLong() and 0xFFFFFFFFL)
        writeLe32(out, 24, 0L)
        out[28] = blockSizeExponentByte.toByte()
        out[29] = 0x01
        return out
    }

    fun vorbisCommentHeader(): ByteArray {
        val out = ByteArray(16)
        out[0] = 0x03
        "vorbis".toByteArray(Charsets.US_ASCII).copyInto(out, 1)
        out[15] = 0x01
        return out
    }

    fun vorbisSetupHeader(extraBytes: Int = 8): ByteArray {
        val out = ByteArray(7 + extraBytes)
        out[0] = 0x05
        "vorbis".toByteArray(Charsets.US_ASCII).copyInto(out, 1)
        for (index in 0 until extraBytes) out[7 + index] = (index + 1).toByte()
        return out
    }

    fun vorbisCodecPrivate(
        identification: ByteArray = vorbisIdentification(),
        comment: ByteArray = vorbisCommentHeader(),
        setup: ByteArray = vorbisSetupHeader(),
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0x02)
        writeBase255(out, identification.size)
        writeBase255(out, comment.size)
        out.write(identification)
        out.write(comment)
        out.write(setup)
        return out.toByteArray()
    }

    private fun writeBase255(out: ByteArrayOutputStream, length: Int) {
        var remaining = length
        while (remaining >= 255) {
            out.write(255)
            remaining -= 255
        }
        out.write(remaining)
    }

    fun flacStreamInfo(
        sampleRate: Int = 48_000,
        channels: Int = 2,
        bitsPerSample: Int = 16,
        minBlockSize: Int = 4_096,
        maxBlockSize: Int = 4_096,
        minFrameSize: Int = 0,
        maxFrameSize: Int = 0,
        totalSamples: Long = 24_000L,
    ): ByteArray {
        val out = ByteArray(34)
        writeBe(out, 0, 2, minBlockSize.toLong())
        writeBe(out, 2, 2, maxBlockSize.toLong())
        writeBe(out, 4, 3, minFrameSize.toLong())
        writeBe(out, 7, 3, maxFrameSize.toLong())
        val packed = (sampleRate.toLong() shl 44) or
            ((channels - 1).toLong() shl 41) or
            ((bitsPerSample - 1).toLong() shl 36) or
            (totalSamples and 0xFFFFFFFFFL)
        writeBe(out, 10, 8, packed)
        return out
    }

    fun flacCodecPrivate(
        streamInfo: ByteArray = flacStreamInfo(),
        withFlacMarker: Boolean = true,
    ): ByteArray {
        val blockHeader = byteArrayOf(0x80.toByte(), 0x00, 0x00, 0x22)
        return if (withFlacMarker) {
            concat("fLaC".toByteArray(Charsets.US_ASCII), blockHeader, streamInfo)
        } else {
            concat(blockHeader, streamInfo)
        }
    }

    fun aacCodecPrivate(): ByteArray = byteArrayOf(0x11, 0x90.toByte())

    fun alacCookie(): ByteArray = byteArrayOf(
        0x00, 0x00, 0x10, 0x00, 0x00, 0x10, 0x28, 0x0A, 0x0E, 0x02, 0x00, 0x00,
        0x00, 0x00, 0x40, 0x04, 0x00, 0x17, 0x70, 0x00, 0x00, 0x00, 0xBB.toByte(), 0x80.toByte(),
    )

    /** MPEG1 Layer3 128 kbps 48 kHz 立体声帧，帧长 384 字节 */
    fun mp3Frame(seed: Int = 0, size: Int = 384): ByteArray {
        val out = ByteArray(size) { index -> ((index * 31 + seed * 7 + 3) and 0xFF).toByte() }
        out[0] = 0xFF.toByte()
        out[1] = 0xFB.toByte()
        out[2] = 0x94.toByte()
        out[3] = 0x00
        return out
    }

    fun payload(size: Int = 32, seed: Int = 0): ByteArray =
        ByteArray(size) { index -> ((index * 13 + seed * 17 + 1) and 0xFF).toByte() }

    private fun writeLe32(out: ByteArray, at: Int, value: Long) {
        for (index in 0 until 4) out[at + index] = ((value ushr (8 * index)) and 0xFF).toByte()
    }

    private fun writeBe(out: ByteArray, at: Int, length: Int, value: Long) {
        for (index in 0 until length) {
            out[at + index] = ((value ushr (8 * (length - 1 - index))) and 0xFF).toByte()
        }
    }
}