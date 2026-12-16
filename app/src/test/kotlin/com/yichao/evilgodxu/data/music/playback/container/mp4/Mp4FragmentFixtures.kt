package com.yichao.evilgodxu.data.music.playback.container.mp4

import java.io.ByteArrayOutputStream

/** 合成分片 MP4/M4A：moov+mvex 初始化段、moof/traf/trun 分片与可选 sidx */
internal object Mp4FragmentFixtures {

    class SampleSpec(
        val data: ByteArray,
        val duration: Int = 1_024,
        val flags: Int? = null,
        val cto: Int? = null,
    )

    class TrunSpec(
        val samples: List<SampleSpec>,
        val dataOffsetPresent: Boolean = true,
        val firstSampleFlags: Int? = null,
        val sampleDurationPresent: Boolean = true,
        val sampleSizePresent: Boolean = true,
        val sampleFlagsPresent: Boolean = false,
        val ctoVersion: Int = 0,
    )

    class TfhdSpec(
        val trackId: Int? = null,
        val defaultBaseIsMoof: Boolean = true,
        val explicitBaseDataOffset: Boolean = false,
        val defaultSampleDuration: Int? = null,
        val defaultSampleSize: Int? = null,
        val defaultSampleFlags: Int? = null,
        val durationIsEmpty: Boolean = false,
    )

    class TrafSpec(
        val truns: List<TrunSpec>,
        val tfhd: TfhdSpec = TfhdSpec(),
        val tfdt: Long? = null,
        val tfdtVersion: Int = 1,
        val includeTfhd: Boolean = true,
        val extraLeaves: ByteArray = ByteArray(0),
    )

    class FragmentSpec(
        val trafs: List<TrafSpec>,
        val moofAfterMdat: Boolean = false,
    )

    class SidxSpec(
        val earliestPresentationTime: Long = 0L,
        val timescale: Int? = null,
        val firstOffset: Long = 0L,
        /** 为空时按各分片样本时长之和计算 */
        val referenceDurations: List<Long>? = null,
    )

    class BuildOptions(
        var timescale: Int = 48_000,
        var movieTimescale: Int = 1_000,
        var trackId: Int = 1,
        var trexTrackId: Int = 1,
        var includeTrex: Boolean = true,
        var trexDefaultDuration: Int = 1_024,
        var trexDefaultSize: Int = 0,
        var trexDefaultFlags: Int = 0,
        var mehdDuration: Long? = null,
        var tkhdDuration: Long? = null,
        var mdhdDuration: Long? = null,
        var editList: List<Pair<Long, Long>>? = null,
        var sidx: SidxSpec? = null,
        var sampleEntry: ByteArray = Mp4Fixtures.mp4aEntry(
            audioSpecificConfig = byteArrayOf(0x11, 0x90.toByte()),
            channelCount = 2,
            sampleRate = 48_000,
        ),
    )

    private class FragmentLayout(
        val spec: FragmentSpec,
        val moofSize: Int,
        val payload: ByteArray,
    )

    fun build(
        fragments: List<FragmentSpec>,
        options: BuildOptions = BuildOptions(),
    ): ByteArray {
        val fragmentLayouts = fragments.map { spec ->
            val payload = mdatPayload(spec)
            val placeholder = buildMoof(
                spec = spec,
                options = options,
                moofStart = 0L,
                payloadRelStart = 0L,
                payloadAbsStart = 0L,
            )
            FragmentLayout(spec, placeholder.size, payload)
        }
        val moov = buildMoov(options)
        val ftyp = Mp4Fixtures.ftyp("M4A ", listOf("M4A ", "isom", "iso2"))
        val sidxSize = options.sidx?.let { sidxBoxSize(it, fragments.size) } ?: 0
        var cursor = (ftyp.size + moov.size + sidxSize).toLong()
        val placed = fragmentLayouts.map { layout ->
            val spec = layout.spec
            val payloadLen = layout.payload.size
            val moofStart: Long
            val payloadStart: Long
            if (spec.moofAfterMdat) {
                payloadStart = cursor + 8
                moofStart = payloadStart + payloadLen
            } else {
                moofStart = cursor
                payloadStart = moofStart + layout.moofSize + 8
            }
            cursor += layout.moofSize + payloadLen + 8L
            layout to Triple(moofStart, payloadStart, cursor)
        }

        val out = ByteArrayOutputStream()
        out.write(ftyp)
        out.write(moov)
        val prefixEnd = out.size().toLong()
        if (options.sidx != null) {
            val refSizes = placed.map { (layout, _) ->
                layout.moofSize + 8 + layout.payload.size
            }
            val refDurations = options.sidx!!.referenceDurations
                ?: fragments.map { fragmentDurationTicks(it) }
            out.write(buildSidx(options, refSizes, refDurations))
        }
        val fragmentStart = out.size().toLong()
        for ((layout, positions) in placed) {
            val (moofStart, payloadStart, _) = positions
            val moof = buildMoof(
                spec = layout.spec,
                options = options,
                moofStart = moofStart,
                payloadRelStart = payloadStart - moofStart,
                payloadAbsStart = payloadStart,
            )
            check(moof.size == layout.moofSize) { "moof 大小应与占位一致" }
            val mdat = Mp4Fixtures.box("mdat", layout.payload)
            if (layout.spec.moofAfterMdat) {
                out.write(mdat)
                out.write(moof)
            } else {
                out.write(moof)
                out.write(mdat)
            }
        }
        check(out.size().toLong() == cursor) { "总大小计算不一致" }
        check(prefixEnd + sidxSize + placed.sumOf { it.first.moofSize + 8 + it.first.payload.size } == cursor)
        check(fragmentStart + placed.sumOf { it.first.moofSize + 8 + it.first.payload.size } == cursor)
        return out.toByteArray()
    }

    private fun fragmentDurationTicks(spec: FragmentSpec): Long {
        var total = 0L
        for (traf in spec.trafs) {
            for (trun in traf.truns) {
                for (sample in trun.samples) {
                    total += sample.duration.toLong()
                }
            }
        }
        return total
    }

    private fun mdatPayload(spec: FragmentSpec): ByteArray {
        val out = ByteArrayOutputStream()
        for (traf in spec.trafs) {
            for (trun in traf.truns) {
                for (sample in trun.samples) out.write(sample.data)
            }
        }
        return out.toByteArray()
    }

    private fun buildMoof(
        spec: FragmentSpec,
        options: BuildOptions,
        moofStart: Long,
        payloadRelStart: Long,
        payloadAbsStart: Long,
    ): ByteArray {
        val mfhd = Mp4Fixtures.box("mfhd", Mp4Fixtures.fullBoxPayload(0, Mp4Fixtures.u32(1)))
        val trafs = ByteArrayOutputStream()
        var payloadCursor = 0L
        for (traf in spec.trafs) {
            trafs.write(
                buildTraf(
                    traf = traf,
                    options = options,
                    payloadRelStart = payloadRelStart,
                    payloadAbsStart = payloadAbsStart,
                    payloadCursorStart = payloadCursor,
                ),
            )
            for (trun in traf.truns) {
                for (sample in trun.samples) payloadCursor += sample.data.size
            }
        }
        return Mp4Fixtures.box("moof", Mp4Fixtures.concat(mfhd, trafs.toByteArray()))
    }

    private fun buildTraf(
        traf: TrafSpec,
        options: BuildOptions,
        payloadRelStart: Long,
        payloadAbsStart: Long,
        payloadCursorStart: Long,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        if (traf.includeTfhd) {
            val tfhd = traf.tfhd
            var flags = 0
            if (tfhd.defaultBaseIsMoof) flags = flags or 0x020000
            if (tfhd.explicitBaseDataOffset) flags = flags or 0x000001
            if (tfhd.defaultSampleDuration != null) flags = flags or 0x000008
            if (tfhd.defaultSampleSize != null) flags = flags or 0x000010
            if (tfhd.defaultSampleFlags != null) flags = flags or 0x000020
            if (tfhd.durationIsEmpty) flags = flags or 0x010000
            val body = ByteArrayOutputStream()
            body.write(Mp4Fixtures.u32((tfhd.trackId ?: options.trackId).toLong()))
            if (tfhd.explicitBaseDataOffset) {
                body.write(Mp4Fixtures.u64(payloadAbsStart))
            }
            tfhd.defaultSampleDuration?.let { body.write(Mp4Fixtures.u32(it.toLong())) }
            tfhd.defaultSampleSize?.let { body.write(Mp4Fixtures.u32(it.toLong())) }
            tfhd.defaultSampleFlags?.let { body.write(Mp4Fixtures.i32(it)) }
            out.write(Mp4Fixtures.box("tfhd", fullBox(0, flags, body.toByteArray())))
        }
        if (traf.tfdt != null) {
            val body = if (traf.tfdtVersion == 1) {
                Mp4Fixtures.u64(traf.tfdt)
            } else {
                Mp4Fixtures.u32(traf.tfdt)
            }
            out.write(Mp4Fixtures.box("tfdt", Mp4Fixtures.fullBoxPayload(traf.tfdtVersion, body)))
        }
        var payloadCursor = payloadCursorStart
        for (trun in traf.truns) {
            var flags = 0
            if (trun.dataOffsetPresent) flags = flags or 0x000001
            if (trun.firstSampleFlags != null) flags = flags or 0x000004
            if (trun.sampleDurationPresent) flags = flags or 0x000100
            if (trun.sampleSizePresent) flags = flags or 0x000200
            if (trun.sampleFlagsPresent) flags = flags or 0x000400
            val ctoPresent = trun.samples.any { it.cto != null }
            if (ctoPresent) flags = flags or 0x000800
            val dataOffset = if (traf.tfhd.explicitBaseDataOffset) {
                payloadCursor
            } else {
                payloadRelStart + payloadCursor
            }
            val body = ByteArrayOutputStream()
            body.write(Mp4Fixtures.u32(trun.samples.size.toLong()))
            if (trun.dataOffsetPresent) {
                body.write(Mp4Fixtures.i32(dataOffset.toInt()))
            }
            trun.firstSampleFlags?.let { body.write(Mp4Fixtures.i32(it)) }
            for (sample in trun.samples) {
                if (trun.sampleDurationPresent) body.write(Mp4Fixtures.u32(sample.duration.toLong()))
                if (trun.sampleSizePresent) body.write(Mp4Fixtures.u32(sample.data.size.toLong()))
                if (trun.sampleFlagsPresent) {
                    body.write(Mp4Fixtures.i32(sample.flags ?: 0))
                }
                if (ctoPresent) body.write(Mp4Fixtures.i32(sample.cto ?: 0))
                payloadCursor += sample.data.size
            }
            out.write(
                Mp4Fixtures.box(
                    "trun",
                    fullBox(trun.ctoVersion, flags, body.toByteArray()),
                ),
            )
        }
        if (traf.extraLeaves.isNotEmpty()) out.write(traf.extraLeaves)
        return Mp4Fixtures.box("traf", out.toByteArray())
    }

    private fun buildMoov(options: BuildOptions): ByteArray {
        val mvhdDuration = options.mehdDuration ?: 0L
        val mvhd = Mp4Fixtures.box(
            "mvhd",
            Mp4Fixtures.fullBoxPayload(
                0,
                Mp4Fixtures.concat(
                    Mp4Fixtures.u32(0),
                    Mp4Fixtures.u32(0),
                    Mp4Fixtures.u32(options.movieTimescale.toLong()),
                    Mp4Fixtures.u32(mvhdDuration),
                    Mp4Fixtures.u32(0x0001_0000),
                    Mp4Fixtures.u16(0x0100),
                    ByteArray(10),
                    matrix(),
                    ByteArray(24),
                    Mp4Fixtures.u32(2),
                ),
            ),
        )
        val tkhd = Mp4Fixtures.box(
            "tkhd",
            Mp4Fixtures.fullBoxPayload(
                0,
                Mp4Fixtures.concat(
                    Mp4Fixtures.u32(0),
                    Mp4Fixtures.u32(0),
                    Mp4Fixtures.u32(options.trackId.toLong()),
                    Mp4Fixtures.u32(0),
                    Mp4Fixtures.u32(options.tkhdDuration ?: 0L),
                    ByteArray(8),
                    Mp4Fixtures.u16(0),
                    Mp4Fixtures.u16(0),
                    Mp4Fixtures.u16(0),
                    Mp4Fixtures.u16(0),
                    matrix(),
                    Mp4Fixtures.u32(0),
                    Mp4Fixtures.u32(0),
                ),
            ),
        )
        val editList = options.editList
        val edts = if (editList != null) {
            Mp4Fixtures.box("edts", Mp4Fixtures.elst(0, editList))
        } else {
            ByteArray(0)
        }
        val mdhd = Mp4Fixtures.box(
            "mdhd",
            Mp4Fixtures.fullBoxPayload(
                0,
                Mp4Fixtures.concat(
                    Mp4Fixtures.u32(0),
                    Mp4Fixtures.u32(0),
                    Mp4Fixtures.u32(options.timescale.toLong()),
                    Mp4Fixtures.u32(options.mdhdDuration ?: 0L),
                    Mp4Fixtures.u16(0x55C4),
                    Mp4Fixtures.u16(0),
                ),
            ),
        )
        val hdlr = Mp4Fixtures.box(
            "hdlr",
            Mp4Fixtures.fullBoxPayload(
                0,
                Mp4Fixtures.concat(
                    Mp4Fixtures.u32(0),
                    Mp4Fixtures.brand("soun"),
                    ByteArray(12),
                    "SoundHandler\u0000".toByteArray(Charsets.US_ASCII),
                ),
            ),
        )
        val stsd = Mp4Fixtures.box(
            "stsd",
            Mp4Fixtures.fullBoxPayload(0, Mp4Fixtures.concat(Mp4Fixtures.u32(1), options.sampleEntry)),
        )
        val stts = Mp4Fixtures.box("stts", Mp4Fixtures.fullBoxPayload(0, Mp4Fixtures.u32(0)))
        val stsc = Mp4Fixtures.box("stsc", Mp4Fixtures.fullBoxPayload(0, Mp4Fixtures.u32(0)))
        val stsz = Mp4Fixtures.box("stsz", Mp4Fixtures.fullBoxPayload(0, Mp4Fixtures.concat(Mp4Fixtures.u32(0), Mp4Fixtures.u32(0))))
        val stco = Mp4Fixtures.box("stco", Mp4Fixtures.fullBoxPayload(0, Mp4Fixtures.u32(0)))
        val stbl = Mp4Fixtures.box("stbl", Mp4Fixtures.concat(stsd, stts, stsc, stsz, stco))
        val smhd = Mp4Fixtures.box("smhd", Mp4Fixtures.fullBoxPayload(0, Mp4Fixtures.concat(Mp4Fixtures.u16(0), Mp4Fixtures.u16(0))))
        val minf = Mp4Fixtures.box("minf", Mp4Fixtures.concat(smhd, stbl))
        val mdia = Mp4Fixtures.box("mdia", Mp4Fixtures.concat(mdhd, hdlr, minf))
        val trak = Mp4Fixtures.box("trak", Mp4Fixtures.concat(tkhd, edts, mdia))
        val mvexChildren = ByteArrayOutputStream()
        options.mehdDuration?.let {
            mvexChildren.write(
                Mp4Fixtures.box("mehd", Mp4Fixtures.fullBoxPayload(0, Mp4Fixtures.u32(it))),
            )
        }
        if (options.includeTrex) {
            mvexChildren.write(
                Mp4Fixtures.box(
                    "trex",
                    Mp4Fixtures.fullBoxPayload(
                        0,
                        Mp4Fixtures.concat(
                            Mp4Fixtures.u32(options.trexTrackId.toLong()),
                            Mp4Fixtures.u32(1),
                            Mp4Fixtures.u32(options.trexDefaultDuration.toLong()),
                            Mp4Fixtures.u32(options.trexDefaultSize.toLong()),
                            Mp4Fixtures.i32(options.trexDefaultFlags),
                        ),
                    ),
                ),
            )
        }
        val mvex = Mp4Fixtures.box("mvex", mvexChildren.toByteArray())
        val moovBody = ByteArrayOutputStream()
        moovBody.write(mvhd)
        moovBody.write(trak)
        moovBody.write(mvex)
        return Mp4Fixtures.box("moov", moovBody.toByteArray())
    }

    private fun sidxBoxSize(spec: SidxSpec, referenceCount: Int): Int {
        require(spec.earliestPresentationTime <= 0xFFFFFFFFL) { "测试合成器仅写 sidx v0" }
        require(spec.firstOffset <= 0xFFFFFFFFL) { "测试合成器仅写 sidx v0" }
        return 32 + referenceCount * 12
    }

    private fun buildSidx(
        options: BuildOptions,
        refSizes: List<Int>,
        refDurations: List<Long>,
    ): ByteArray {
        val spec = options.sidx!!
        val timescale = spec.timescale ?: options.timescale
        val body = ByteArrayOutputStream()
        body.write(Mp4Fixtures.u32(1)) // reference_ID
        body.write(Mp4Fixtures.u32(timescale.toLong()))
        body.write(Mp4Fixtures.u32(spec.earliestPresentationTime))
        body.write(Mp4Fixtures.u32(spec.firstOffset))
        body.write(Mp4Fixtures.u16(0)) // reserved
        body.write(Mp4Fixtures.u16(refSizes.size))
        for (index in refSizes.indices) {
            body.write(Mp4Fixtures.u32(refSizes[index].toLong()))
            body.write(Mp4Fixtures.u32(refDurations[index]))
            body.write(Mp4Fixtures.u32(0x9000_0000L)) // starts_with_SAP=1, SAP_type=1
        }
        return Mp4Fixtures.box("sidx", Mp4Fixtures.fullBoxPayload(0, body.toByteArray()))
    }

    private fun fullBox(version: Int, flags: Int, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(version and 0xFF)
        out.write((flags ushr 16) and 0xFF)
        out.write((flags ushr 8) and 0xFF)
        out.write(flags and 0xFF)
        out.write(payload)
        return out.toByteArray()
    }

    private fun matrix(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(Mp4Fixtures.u32(0x0001_0000)); out.write(Mp4Fixtures.u32(0)); out.write(Mp4Fixtures.u32(0))
        out.write(Mp4Fixtures.u32(0)); out.write(Mp4Fixtures.u32(0x0001_0000)); out.write(Mp4Fixtures.u32(0))
        out.write(Mp4Fixtures.u32(0)); out.write(Mp4Fixtures.u32(0)); out.write(Mp4Fixtures.u32(0x4000_0000))
        return out.toByteArray()
    }
}