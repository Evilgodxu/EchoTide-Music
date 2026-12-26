package com.yichao.evilgodxu.core.audio

import com.yichao.evilgodxu.core.audio.stream.bitDepth
import java.io.ByteArrayOutputStream

/** 合成非分片 MP4/M4A：box 树、样本表、编辑列表与编码入口均可按用例定制 */
internal object Mp4Fixtures {

    class BuildOptions(
        var timescale: Int = 48_000,
        var movieTimescale: Int = 1_000,
        var stts: List<Pair<Int, Int>> = emptyList(),
        var ctts: List<Pair<Int, Int>>? = null,
        var chunkSamples: List<Int> = emptyList(),
        var moovFirst: Boolean = false,
        var co64: Boolean = false,
        var stz2FieldSize: Int? = null,
        var fixedSampleSize: Int? = null,
        var syncSamples: List<Int>? = null,
        var editList: List<Pair<Long, Long>>? = null,
        var editVersion: Int = 0,
        var editRateInteger: Int = 1,
        var mdhdDuration: Long? = null,
        var tkhdDuration: Long? = null,
        var mvhdDuration: Long? = null,
        var trackId: Int = 1,
        var ftypBrand: String = "M4A ",
        var compatibleBrands: List<String> = listOf("M4A ", "isom", "iso2"),
    )

    fun build(
        samples: List<ByteArray>,
        sampleEntry: ByteArray,
        options: BuildOptions = BuildOptions(),
    ): ByteArray {
        require(samples.isNotEmpty()) { "至少一个样本" }
        val chunks = if (options.chunkSamples.isEmpty()) {
            listOf(samples.size)
        } else {
            options.chunkSamples
        }
        require(chunks.sum() == samples.size) { "分块样本数之和必须等于样本数" }
        val stts = options.stts.ifEmpty { listOf(samples.size to 1_024) }
        val totalUnits = stts.sumOf { (count, delta) -> count.toLong() * delta.toLong() }
        val mdhdDuration = options.mdhdDuration ?: totalUnits
        val mvhdDuration = options.mvhdDuration ?: run {
            if (options.movieTimescale == options.timescale) {
                mdhdDuration
            } else {
                mdhdDuration * options.movieTimescale / options.timescale
            }
        }
        val tkhdDuration = options.tkhdDuration
        val ftyp = ftyp(options.ftypBrand, options.compatibleBrands)

        val chunkRelativeOffsets = mutableListOf<Int>()
        var relOffset = 0
        var sampleCursor = 0
        for (count in chunks) {
            chunkRelativeOffsets += relOffset
            repeat(count) {
                relOffset += samples[sampleCursor].size
                sampleCursor++
            }
        }
        val mdatPayload = concat(*samples.toTypedArray())
        val mdat = box("mdat", mdatPayload)
        val sampleSizes = samples.map { it.size }

        fun buildMoov(chunkOffsets: List<Long>): ByteArray {
            val table = buildStbl(
                sampleEntry = sampleEntry,
                stts = stts,
                ctts = options.ctts,
                chunks = chunks,
                sampleSizes = sampleSizes,
                chunkOffsets = chunkOffsets,
                co64 = options.co64,
                stz2FieldSize = options.stz2FieldSize,
                fixedSampleSize = options.fixedSampleSize,
                syncSamples = options.syncSamples,
            )
            val trak = buildTrak(
                trackId = options.trackId,
                tkhdDuration = tkhdDuration,
                mdhdTimescale = options.timescale,
                mdhdDuration = mdhdDuration,
                editList = options.editList,
                editVersion = options.editVersion,
                editRateInteger = options.editRateInteger,
                stbl = table,
            )
            val mvhd = box(
                "mvhd",
                fullBoxPayload(
                    version = 0,
                    payload = concat(
                        u32(0),
                        u32(0),
                        u32(options.movieTimescale.toLong()),
                        u32(mvhdDuration),
                        u32(0x0001_0000),
                        u16(0x0100),
                        ByteArray(10),
                        matrix(),
                        ByteArray(24),
                        u32(2),
                    ),
                ),
            )
            return box("moov", concat(mvhd, trak))
        }

        return if (options.moovFirst) {
            val placeholder = buildMoov(chunkRelativeOffsets.map { 0L })
            val mdatPayloadStart = ftyp.size + placeholder.size + 8
            val actualOffsets = chunkRelativeOffsets.map { mdatPayloadStart + it.toLong() }
            val moov = buildMoov(actualOffsets)
            require(moov.size == placeholder.size)
            concat(ftyp, moov, mdat)
        } else {
            val mdatStart = ftyp.size
            val mdatPayloadStart = mdatStart + 8
            val actualOffsets = chunkRelativeOffsets.map { mdatPayloadStart + it.toLong() }
            val moov = buildMoov(actualOffsets)
            concat(ftyp, mdat, moov)
        }
    }

    private fun buildTrak(
        trackId: Int,
        tkhdDuration: Long?,
        mdhdTimescale: Int,
        mdhdDuration: Long,
        editList: List<Pair<Long, Long>>?,
        editVersion: Int,
        editRateInteger: Int = 1,
        stbl: ByteArray,
    ): ByteArray {
        val tkhd = box(
            "tkhd",
            fullBoxPayload(
                version = 0,
                payload = concat(
                    u32(0),
                    u32(0),
                    u32(trackId.toLong()),
                    u32(0),
                    u32(tkhdDuration ?: 0L),
                    ByteArray(8),
                    u16(0),
                    u16(0),
                    u16(0),
                    u16(0),
                    matrix(),
                    u32(0),
                    u32(0),
                ),
            ),
        )
        val edts = if (editList != null) {
            val elstBox = if (editRateInteger == 1 && editVersion == 0) {
                elst(editVersion, editList)
            } else if (editRateInteger != 1) {
                elstWithRate(editList, editRateInteger)
            } else {
                elst(editVersion, editList)
            }
            box("edts", elstBox)
        } else {
            ByteArray(0)
        }
        val mdhd = box(
            "mdhd",
            fullBoxPayload(
                version = 0,
                payload = concat(
                    u32(0),
                    u32(0),
                    u32(mdhdTimescale.toLong()),
                    u32(mdhdDuration),
                    u16(0x55C4),
                    u16(0),
                ),
            ),
        )
        val hdlr = box(
            "hdlr",
            fullBoxPayload(
                version = 0,
                payload = concat(
                    u32(0),
                    "soun".toByteArray(Charsets.US_ASCII),
                    ByteArray(12),
                    "SoundHandler\u0000".toByteArray(Charsets.US_ASCII),
                ),
            ),
        )
        val smhd = box("smhd", fullBoxPayload(0, concat(u16(0), u16(0))))
        val minf = box("minf", concat(smhd, stbl))
        val mdia = box("mdia", concat(mdhd, hdlr, minf))
        return box("trak", concat(tkhd, edts, mdia))
    }

    fun buildStbl(
        sampleEntry: ByteArray,
        stts: List<Pair<Int, Int>>,
        ctts: List<Pair<Int, Int>>?,
        chunks: List<Int>,
        sampleSizes: List<Int>,
        chunkOffsets: List<Long>,
        co64: Boolean = false,
        stz2FieldSize: Int? = null,
        fixedSampleSize: Int? = null,
        syncSamples: List<Int>? = null,
    ): ByteArray {
        val stsd = box(
            "stsd",
            fullBoxPayload(0, concat(u32(1), sampleEntry)),
        )
        val stbl = ByteArrayOutputStream()
        stbl.write(stsd)
        stbl.write(sttsBox(stts))
        if (ctts != null) stbl.write(cttsBox(ctts))
        stbl.write(stscBox(chunks))
        if (stz2FieldSize != null) {
            stbl.write(stz2Box(stz2FieldSize, sampleSizes))
        } else {
            stbl.write(stszBox(sampleSizes, fixedSampleSize))
        }
        stbl.write(if (co64) co64Box(chunkOffsets) else stcoBox(chunkOffsets))
        if (syncSamples != null) stbl.write(stssBox(syncSamples))
        return box("stbl", stbl.toByteArray())
    }

    fun ftyp(
        majorBrand: String = "M4A ",
        compatibleBrands: List<String> = listOf("M4A ", "isom", "iso2"),
    ): ByteArray {
        val payload = ByteArrayOutputStream()
        payload.write(brand(majorBrand))
        payload.write(u32(0))
        compatibleBrands.forEach { payload.write(brand(it)) }
        return box("ftyp", payload.toByteArray())
    }

    fun mp4aEntry(
        audioSpecificConfig: ByteArray,
        channelCount: Int = 2,
        sampleRate: Int = 48_000,
        objectTypeIndication: Int = 0x40,
        encryptedSinf: Boolean = false,
    ): ByteArray {
        val children = ByteArrayOutputStream()
        if (encryptedSinf) {
            children.write(box("sinf", ByteArray(8)))
        }
        children.write(esds(audioSpecificConfig, objectTypeIndication))
        return audioSampleEntry("mp4a", channelCount, sampleRate, children.toByteArray())
    }

    fun mp4aEntryWithRawChildren(
        channelCount: Int = 2,
        sampleRate: Int = 48_000,
        children: ByteArray,
    ): ByteArray = audioSampleEntry("mp4a", channelCount, sampleRate, children)

    fun audioSampleEntry(
        type: String,
        channelCount: Int,
        sampleRate: Int,
        children: ByteArray,
    ): ByteArray {
        val fixed = concat(
            ByteArray(6),
            u16(1),
            u16(0),
            u16(0),
            u32(0),
            u16(channelCount),
            u16(16),
            u16(0),
            u16(0),
            u32(sampleRate.toLong() shl 16),
        )
        return box(type, concat(fixed, children))
    }

    fun alacEntry(
        frameLength: Int = 4_096,
        bitDepth: Int = 24,
        pb: Int = 40,
        mb: Int = 10,
        kb: Int = 14,
        channelCount: Int = 2,
        maxFrameBytes: Int = 24_580,
        sampleRate: Int = 48_000,
        cookieSampleRate: Int = sampleRate,
        compatibleVersion: Int = 0,
    ): ByteArray {
        val cookie = concat(
            i32(frameLength),
            byteArrayOf(compatibleVersion.toByte(), bitDepth.toByte(), pb.toByte(), mb.toByte(), kb.toByte(), channelCount.toByte()),
            u16(0),
            i32(maxFrameBytes),
            i32(0),
            i32(cookieSampleRate),
        )
        require(cookie.size >= 24)
        val alacBox = box("alac", fullBoxPayload(0, cookie.copyOf(24)))
        return audioSampleEntry("alac", channelCount, sampleRate, alacBox)
    }

    fun esds(
        audioSpecificConfig: ByteArray,
        objectTypeIndication: Int = 0x40,
        bitrate: Int = 128_000,
        peakBitrate: Int = 160_000,
    ): ByteArray {
        val dsi = concat(byteArrayOf(0x05), descriptorLength(audioSpecificConfig.size), audioSpecificConfig)
        val decoderConfig = concat(
            byteArrayOf(0x04),
            descriptorLength(13 + dsi.size),
            byteArrayOf(objectTypeIndication.toByte(), 0x15),
            ByteArray(3),
            u32(peakBitrate.toLong()),
            u32(bitrate.toLong()),
            dsi,
        )
        val esPayload = concat(u16(1), byteArrayOf(0), decoderConfig)
        val es = concat(byteArrayOf(0x03), descriptorLength(esPayload.size), esPayload)
        return box("esds", fullBoxPayload(0, es))
    }

    fun elst(version: Int, entries: List<Pair<Long, Long>>): ByteArray {
        val payload = ByteArrayOutputStream()
        payload.write(u32(entries.size.toLong()))
        for ((duration, mediaTime) in entries) {
            if (version == 1) {
                payload.write(u64(duration))
                payload.write(u64(mediaTime))
            } else {
                payload.write(u32(duration))
                payload.write(i32(mediaTime.toInt()))
            }
            payload.write(ByteArray(4).also {
                it[0] = 0; it[1] = 1 // media_rate_integer = 1
            })
        }
        return box("elst", fullBoxPayload(version, payload.toByteArray()))
    }

    fun elstWithRate(entries: List<Pair<Long, Long>>, rateInteger: Int): ByteArray {
        val payload = ByteArrayOutputStream()
        payload.write(u32(entries.size.toLong()))
        for ((duration, mediaTime) in entries) {
            payload.write(u32(duration))
            payload.write(i32(mediaTime.toInt()))
            payload.write(u16(rateInteger))
            payload.write(u16(0))
        }
        return box("elst", fullBoxPayload(0, payload.toByteArray()))
    }

    fun sttsBox(entries: List<Pair<Int, Int>>): ByteArray {
        val payload = ByteArrayOutputStream()
        payload.write(u32(entries.size.toLong()))
        entries.forEach { (count, delta) ->
            payload.write(u32(count.toLong()))
            payload.write(u32(delta.toLong()))
        }
        return box("stts", fullBoxPayload(0, payload.toByteArray()))
    }

    fun cttsBox(entries: List<Pair<Int, Int>>, version: Int = 0): ByteArray {
        val payload = ByteArrayOutputStream()
        payload.write(u32(entries.size.toLong()))
        entries.forEach { (count, offset) ->
            payload.write(u32(count.toLong()))
            payload.write(i32(offset))
        }
        return box("ctts", fullBoxPayload(version, payload.toByteArray()))
    }

    fun stscBox(chunks: List<Int>): ByteArray {
        val entries = mutableListOf<Triple<Int, Int, Int>>()
        chunks.forEachIndexed { index, count ->
            val entry = Triple(index + 1, count, 1)
            if (entries.isEmpty() || entries.last().second != count) entries += entry
        }
        val payload = ByteArrayOutputStream()
        payload.write(u32(entries.size.toLong()))
        entries.forEach { (firstChunk, count, desc) ->
            payload.write(u32(firstChunk.toLong()))
            payload.write(u32(count.toLong()))
            payload.write(u32(desc.toLong()))
        }
        return box("stsc", fullBoxPayload(0, payload.toByteArray()))
    }

    fun stszBox(sizes: List<Int>, fixedSize: Int? = null): ByteArray {
        val payload = ByteArrayOutputStream()
        if (fixedSize != null) {
            payload.write(u32(fixedSize.toLong()))
            payload.write(u32(sizes.size.toLong()))
        } else {
            payload.write(u32(0))
            payload.write(u32(sizes.size.toLong()))
            sizes.forEach { payload.write(u32(it.toLong())) }
        }
        return box("stsz", fullBoxPayload(0, payload.toByteArray()))
    }

    fun stz2Box(fieldSize: Int, sizes: List<Int>): ByteArray {
        val payload = ByteArrayOutputStream()
        payload.write(ByteArray(3))
        payload.write(fieldSize)
        payload.write(u32(sizes.size.toLong()))
        when (fieldSize) {
            4 -> {
                var index = 0
                while (index < sizes.size) {
                    val high = sizes[index] and 0x0F
                    val low = if (index + 1 < sizes.size) sizes[index + 1] and 0x0F else 0
                    payload.write((high shl 4) or low)
                    index += 2
                }
            }

            8 -> sizes.forEach { payload.write(it and 0xFF) }
            16 -> sizes.forEach { payload.write(u16(it)) }
            else -> error("unsupported field size $fieldSize")
        }
        return box("stz2", fullBoxPayload(0, payload.toByteArray()))
    }

    fun stcoBox(offsets: List<Long>): ByteArray {
        val payload = ByteArrayOutputStream()
        payload.write(u32(offsets.size.toLong()))
        offsets.forEach { payload.write(u32(it)) }
        return box("stco", fullBoxPayload(0, payload.toByteArray()))
    }

    fun co64Box(offsets: List<Long>): ByteArray {
        val payload = ByteArrayOutputStream()
        payload.write(u32(offsets.size.toLong()))
        offsets.forEach { payload.write(u64(it)) }
        return box("co64", fullBoxPayload(0, payload.toByteArray()))
    }

    fun stssBox(indicesOneBased: List<Int>): ByteArray {
        val payload = ByteArrayOutputStream()
        payload.write(u32(indicesOneBased.size.toLong()))
        indicesOneBased.forEach { payload.write(u32(it.toLong())) }
        return box("stss", fullBoxPayload(0, payload.toByteArray()))
    }

    fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(u32((8 + payload.size).toLong()))
        out.write(brand(type))
        out.write(payload)
        return out.toByteArray()
    }

    fun largeSizeBox(type: String, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(u32(1))
        out.write(brand(type))
        out.write(u64(16L + payload.size))
        out.write(payload)
        return out.toByteArray()
    }

    fun fullBoxPayload(version: Int, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(version and 0xFF)
        out.write(0)
        out.write(0)
        out.write(0)
        out.write(payload)
        return out.toByteArray()
    }

    fun concat(vararg chunks: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        chunks.forEach(out::write)
        return out.toByteArray()
    }

    private fun matrix(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(u32(0x0001_0000)); out.write(u32(0)); out.write(u32(0))
        out.write(u32(0)); out.write(u32(0x0001_0000)); out.write(u32(0))
        out.write(u32(0)); out.write(u32(0)); out.write(u32(0x4000_0000))
        return out.toByteArray()
    }

    private fun descriptorLength(length: Int): ByteArray {
        val groups = mutableListOf<Int>()
        var value = length
        do {
            groups.add(0, value and 0x7F)
            value = value ushr 7
        } while (value > 0)
        if (groups.size > 4) error("descriptor length too large")
        return ByteArray(groups.size) { index ->
            val continuation = if (index < groups.size - 1) 0x80 else 0
            (groups[index] or continuation).toByte()
        }
    }

    fun brand(text: String): ByteArray {
        require(text.length == 4)
        return text.toByteArray(Charsets.US_ASCII)
    }

    fun u16(value: Int): ByteArray =
        byteArrayOf(((value ushr 8) and 0xFF).toByte(), (value and 0xFF).toByte())

    fun u32(value: Long): ByteArray = byteArrayOf(
        ((value ushr 24) and 0xFF).toByte(),
        ((value ushr 16) and 0xFF).toByte(),
        ((value ushr 8) and 0xFF).toByte(),
        (value and 0xFF).toByte(),
    )

    fun i32(value: Int): ByteArray = u32(value.toLong() and 0xFFFF_FFFFL)

    fun u64(value: Long): ByteArray = ByteArray(8) { index ->
        ((value ushr ((7 - index) * 8)) and 0xFF).toByte()
    }
}