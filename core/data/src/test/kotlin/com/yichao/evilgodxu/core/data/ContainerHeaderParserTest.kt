package com.yichao.evilgodxu.core.data

import com.yichao.evilgodxu.core.audio.analysis.isLosslessFormatName
import com.yichao.evilgodxu.core.data.AiffFixtures
import com.yichao.evilgodxu.core.audio.container.ContainerFormat
import com.yichao.evilgodxu.core.audio.container.ContainerHeaderParser
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 容器头解析：合成字节手工排布，避免同错 */
class ContainerHeaderParserTest {

    @Test
    fun `FLAC 的 streaminfo 可被解析`() {
        val bytes = flac(44_100, 16, 2)
        assertEquals(ContainerFormat(44_100, 16, 2), ContainerHeaderParser.parse(bytes, 0, bytes.size.toLong()))
    }

    @Test
    fun `FLAC 高比特深度不会被误当作 16 位`() {
        // 32bit 位深域值 31，低位进位易误读
        val bytes = flac(192_000, 32, 2)
        assertEquals(ContainerFormat(192_000, 32, 2), ContainerHeaderParser.parse(bytes, 0, bytes.size.toLong()))
    }

    @Test
    fun `ID3v2 前缀被报出，容器可据此重定位`() {
        val tag = id3Tag(payloadBytes = 1024)
        val bytes = tag + flac(48_000, 24, 2)
        assertEquals(tag.size, ContainerHeaderParser.id3v2TagSize(bytes))
        // 按标签偏移重定位后解析
        assertNull(ContainerHeaderParser.parse(bytes, 0, bytes.size.toLong()))
        assertEquals(
            ContainerFormat(48_000, 24, 2),
            ContainerHeaderParser.parse(bytes.copyOfRange(tag.size, bytes.size), tag.size.toLong(), bytes.size.toLong()),
        )
    }

    @Test
    fun `裸音频没有 ID3 标签`() {
        val bytes = flac(44_100, 16, 2)
        assertEquals(0, ContainerHeaderParser.id3v2TagSize(bytes))
    }

    @Test
    fun `WAV 的 fmt 块可被解析`() {
        val bytes = wav(channels = 2, sampleRate = 48_000, bitDepth = 24)
        assertEquals(
            ContainerFormat(48_000, 24, 2, codecName = "PCM"),
            ContainerHeaderParser.parse(bytes, 0, bytes.size.toLong()),
        )
    }

    @Test
    fun `fmt 块不在首位时按块遍历找到`() {
        val bytes = wav(channels = 2, sampleRate = 44_100, bitDepth = 16, leadingChunkId = "JUNK", leadingChunkBytes = 64)
        assertEquals(
            ContainerFormat(44_100, 16, 2, codecName = "PCM"),
            ContainerHeaderParser.parse(bytes, 0, bytes.size.toLong()),
        )
    }

    @Test
    fun `WAV 扩展格式取有效位深而非容器位深`() {
        val bytes = wav(
            channels = 2,
            sampleRate = 96_000,
            bitDepth = 24,
            formatTag = 0xFFFE,
            validBitsPerSample = 20,
        )
        assertEquals(
            ContainerFormat(96_000, 20, 2, codecName = "PCM"),
            ContainerHeaderParser.parse(bytes, 0, bytes.size.toLong()),
        )
    }

    @Test
    fun `WAV 压缩格式按实际编码识别为有损且不报位深`() {
        val alaw = wav(channels = 1, sampleRate = 8_000, bitDepth = 8, formatTag = 0x0006)
        assertEquals(
            ContainerFormat(8_000, null, 1, codecName = "ALAW"),
            ContainerHeaderParser.parse(alaw, 0, alaw.size.toLong()),
        )
        val mp3 = wav(channels = 2, sampleRate = 44_100, bitDepth = 16, formatTag = 0x0055)
        val parsed = ContainerHeaderParser.parse(mp3, 0, mp3.size.toLong())
        assertEquals(ContainerFormat(44_100, null, 2, codecName = "MP3"), parsed)
        assertEquals(false, isLosslessFormatName(parsed!!.codecName!!))
    }

    @Test
    fun `AIFF 与 AIFF-C 的 COMM 块可被解析`() {
        val aiff = AiffFixtures.aiff(
            AiffFixtures.chunk("JUNK", ByteArray(64)),
            AiffFixtures.commChunk(channels = 2, sampleFrames = 10, sampleRate = 48_000, bitsPerSample = 24),
        )
        assertEquals(
            ContainerFormat(48_000, 24, 2, codecName = "PCM", durationUs = 208L),
            ContainerHeaderParser.parse(aiff, 0, aiff.size.toLong()),
        )
        val aifc = AiffFixtures.aifc(
            AiffFixtures.commChunk(
                channels = 6,
                sampleFrames = 10,
                sampleRate = 96_000,
                bitsPerSample = 32,
                compression = "sowt",
            ),
        )
        assertEquals(
            ContainerFormat(96_000, 32, 6, codecName = "PCM", durationUs = 104L),
            ContainerHeaderParser.parse(aifc, 0, aifc.size.toLong()),
        )
    }

    @Test
    fun `AIFC 压缩变体按压缩类型识别为有损`() {
        for ((compression, codecName) in listOf("ulaw" to "ULAW", "alaw" to "ALAW", "ima4" to "IMA4")) {
            val aifc = AiffFixtures.aifc(
                AiffFixtures.commChunk(
                    channels = 2,
                    sampleFrames = 64,
                    sampleRate = 44_100,
                    bitsPerSample = 16,
                    compression = compression,
                ),
            )
            val parsed = ContainerHeaderParser.parse(aifc, 0, aifc.size.toLong())
            assertEquals(
                ContainerFormat(44_100, null, 2, codecName = codecName, durationUs = 1_451L),
                parsed,
            )
            assertEquals(false, isLosslessFormatName(parsed!!.codecName!!))
        }
    }

    @Test
    fun `Ogg 首页映射头可识别 Opus Vorbis 与 FLAC`() {
        val opusPacket = ByteArray(19).also {
            "OpusHead".toByteArray(Charsets.US_ASCII).copyInto(it)
            it[8] = 1
            it[9] = 2
        }
        val opus = oggPage(opusPacket)
        assertEquals(
            ContainerFormat(48_000, null, 2, codecName = "OPUS"),
            ContainerHeaderParser.parse(opus, 0, opus.size.toLong()),
        )
        val vorbisPacket = ByteArray(30).also {
            it[0] = 1
            "vorbis".toByteArray(Charsets.US_ASCII).copyInto(it, 1)
            it[11] = 1
            writeU32le(it, 12, 44_100L)
        }
        val vorbis = oggPage(vorbisPacket)
        assertEquals(
            ContainerFormat(44_100, null, 1, codecName = "VORBIS"),
            ContainerHeaderParser.parse(vorbis, 0, vorbis.size.toLong()),
        )
        val flacHeader = ByteArray(51).also {
            it[0] = 0x7F
            "FLAC".toByteArray(Charsets.US_ASCII).copyInto(it, 1)
            it[5] = 1
            "fLaC".toByteArray(Charsets.US_ASCII).copyInto(it, 9)
            it[13] = 0
            it[14] = 0; it[15] = 0; it[16] = 34
            val packed = (44_100L shl 44) or (1L shl 41) or (23L shl 36) or 441_000L
            for (index in 0 until 8) {
                it[27 + index] = (packed ushr (56 - index * 8)).toByte()
            }
        }
        val flac = oggPage(flacHeader)
        val parsedFlac = ContainerHeaderParser.parse(flac, 0, flac.size.toLong())
        assertEquals(
            ContainerFormat(44_100, 24, 2, codecName = "FLAC", durationUs = 10_000_000L),
            parsedFlac,
        )
        assertEquals(true, isLosslessFormatName(parsedFlac!!.codecName!!))
    }

    private fun oggPage(packet: ByteArray): ByteArray {
        val segments = ArrayList<Int>()
        var offset = 0
        while (true) {
            val chunk = minOf(255, packet.size - offset)
            segments += chunk
            offset += chunk
            if (chunk < 255) break
        }
        val out = Builder()
        out.ascii("OggS").u8(0).u8(2).zeros(8).zeros(4).zeros(4).zeros(4).u8(segments.size)
        segments.forEach { out.u8(it) }
        out.splice(packet)
        return out.toBytes()
    }

    private fun writeU32le(bytes: ByteArray, at: Int, value: Long) {
        for (index in 0 until 4) {
            bytes[at + index] = ((value ushr (index * 8)) and 0xFF).toByte()
        }
    }

    @Test
    fun `FLAC 采样率上限与块长范围按规范校验`() {
        val highRate = flac(1_048_575, 24, 2)
        assertEquals(
            ContainerFormat(1_048_575, 24, 2),
            ContainerHeaderParser.parse(highRate, 0, highRate.size.toLong()),
        )
        val lowBlock = flac(44_100, 16, 2).also {
            it[8] = 0
            it[9] = 15
        }
        assertNull(ContainerHeaderParser.parse(lowBlock, 0, lowBlock.size.toLong()))
        val invertedBlock = flac(44_100, 16, 2).also {
            it[8] = 0
            it[9] = 32
            it[10] = 0
            it[11] = 16
        }
        assertNull(ContainerHeaderParser.parse(invertedBlock, 0, invertedBlock.size.toLong()))
    }

    @Test
    fun `截断的 AIFF 头部与非法采样率被拒绝`() {
        val bytes = AiffFixtures.aiff(
            AiffFixtures.commChunk(channels = 2, sampleFrames = 10, sampleRate = 44_100, bitsPerSample = 16),
        )
        assertNull(ContainerHeaderParser.parse(bytes.copyOfRange(0, 20), 0, bytes.size.toLong()))
        val zeroRate = AiffFixtures.aiff(
            AiffFixtures.chunk("COMM", byteArrayOf(0, 1, 0, 0, 0, 1, 0, 16) + ByteArray(10)),
        )
        assertNull(ContainerHeaderParser.parse(zeroRate, 0, zeroRate.size.toLong()))
    }

    @Test
    fun `ALAC 位深取自 magic cookie`() {
        // samplesize 为名义值，位深在 alac 盒
        // 幻数盒成立可给出码流名
        val bytes = alacFile(bitDepth = 24, channels = 2, sampleRate = 48_000)
        assertEquals(
            ContainerFormat(48_000, 24, 2, "ALAC"),
            ContainerHeaderParser.parse(bytes, 0, bytes.size.toLong()),
        )
    }

    @Test
    fun `MP4 里的非 ALAC 轨道不报编码名`() {
        // 非 alac 不报码流名与位深
        val bytes = mp4aFile(bitDepth = 16, channels = 2, sampleRate = 44_100)
        assertEquals(
            ContainerFormat(44_100, null, 2, null),
            ContainerHeaderParser.parse(bytes, 0, bytes.size.toLong()),
        )
    }

    @Test
    fun `MP4 盒偏移跳过超出窗口的大盒`() {
        // 按 mdat 声明尺寸外推 moov 起点
        val ftyp = box("ftyp", Builder().ascii("M4A ").u32be(0).ascii("M4A ").toBytes())
        val truncatedMdat = Builder().u32be(MDAT_DECLARED_BYTES).ascii("mdat").toBytes()
        val head = ftyp + truncatedMdat
        val expectedMoov = ftyp.size.toLong() + MDAT_DECLARED_BYTES
        assertEquals(
            expectedMoov,
            ContainerHeaderParser.mp4BoxOffset(head, 0, expectedMoov + 4096, "moov"),
        )
    }

    @Test
    fun `未知文件头被拒绝`() {
        assertNull(ContainerHeaderParser.parse(ByteArray(64), 0, 64))
    }

    @Test
    fun `截断的文件头被拒绝`() {
        val bytes = flac(44_100, 16, 2)
        assertNull(ContainerHeaderParser.parse(bytes.copyOfRange(0, 12), 0, bytes.size.toLong()))
    }

    // 合成头部构造

    private class Builder {
        private val out = ByteArrayOutputStream()

        fun ascii(text: String) = apply { out.write(text.toByteArray(Charsets.ISO_8859_1)) }

        fun u8(value: Int) = apply { out.write(value and 0xFF) }

        fun u16be(value: Int) = apply { u8(value ushr 8); u8(value) }

        fun u16le(value: Int) = apply { u8(value); u8(value ushr 8) }

        fun u32be(value: Long) = apply {
            u8((value ushr 24).toInt()); u8((value ushr 16).toInt())
            u8((value ushr 8).toInt()); u8(value.toInt())
        }

        fun u32be(value: Int) = u32be(value.toLong())

        fun u32le(value: Long) = apply {
            u8(value.toInt()); u8((value ushr 8).toInt())
            u8((value ushr 16).toInt()); u8((value ushr 24).toInt())
        }

        fun u32le(value: Int) = u32le(value.toLong())

        fun u64be(value: Long) = apply { u32be(value ushr 32); u32be(value and 0xFFFFFFFFL) }

        fun u64be(value: Int) = u64be(value.toLong())

        fun zeros(count: Int) = apply { repeat(count) { u8(0) } }

        fun splice(bytes: ByteArray) = apply { out.write(bytes) }

        fun toBytes(): ByteArray = out.toByteArray()
    }

    // STREAMINFO：采样率20+声道3+位深5
    private fun flac(sampleRate: Int, bitDepth: Int, channels: Int): ByteArray {
        val packed = (sampleRate.toLong() shl 44) or
            (((channels - 1).toLong()) shl 41) or
            (((bitDepth - 1).toLong()) shl 36)
        return Builder()
            .ascii("fLaC")
            .u8(0x00).u8(0x00).u8(0x00).u8(34)
            .u16be(4096).u16be(4096).zeros(6)
            .u64be(packed)
            .toBytes()
    }

    private fun id3Tag(payloadBytes: Int): ByteArray = Builder()
        .ascii("ID3").u8(4).u8(0).u8(0)
        .u8((payloadBytes ushr 21) and 0x7F)
        .u8((payloadBytes ushr 14) and 0x7F)
        .u8((payloadBytes ushr 7) and 0x7F)
        .u8(payloadBytes and 0x7F)
        .zeros(payloadBytes)
        .toBytes()

    private fun wav(
        channels: Int,
        sampleRate: Int,
        bitDepth: Int,
        formatTag: Int = 1,
        validBitsPerSample: Int = 0,
        leadingChunkId: String = "",
        leadingChunkBytes: Int = 0,
    ): ByteArray {
        val fmtBytes = if (formatTag == 0xFFFE) 40 else 16
        val fmt = Builder()
            .u16le(formatTag).u16le(channels).u32le(sampleRate.toLong())
            .u32le(sampleRate.toLong() * channels * bitDepth / 8).u16le(channels * bitDepth / 8)
            .u16le(bitDepth)
        if (formatTag == 0xFFFE) {
            fmt.u16le(22).u16le(validBitsPerSample).u32be(3).zeros(16)
        }
        val body = Builder()
        if (leadingChunkId.isNotEmpty()) {
            body.ascii(leadingChunkId).u32le(leadingChunkBytes.toLong()).zeros(leadingChunkBytes)
        }
        val fmtChunk = body.ascii("fmt ").u32le(fmtBytes.toLong()).splice(fmt.toBytes()).toBytes()
        val dataChunk = Builder().ascii("data").u32le(0).toBytes()
        return Builder()
            .ascii("RIFF").u32le((4 + fmtChunk.size + dataChunk.size).toLong())
            .ascii("WAVE").splice(fmtChunk).splice(dataChunk)
            .toBytes()
    }

    private fun alacFile(bitDepth: Int, channels: Int, sampleRate: Int): ByteArray {
        val cookie = Builder()
            .u32be(36).ascii("alac").u32be(0)
            .u32be(4096)
            .u8(0).u8(bitDepth).u8(40).u8(10).u8(14).u8(channels)
            .u16be(255).u32be(0).u32be(0).u32be(sampleRate.toLong())
            .toBytes()
        return mp4AudioFile("alac", channels, sampleRate, extraChild = cookie)
    }

    // 无 alac 盒，samplesize 为名义值
    private fun mp4aFile(bitDepth: Int, channels: Int, sampleRate: Int): ByteArray =
        mp4AudioFile("mp4a", channels, sampleRate, sampleSize = bitDepth, extraChild = null)

    private fun mp4AudioFile(
        entryType: String,
        channels: Int,
        sampleRate: Int,
        sampleSize: Int = 16,
        extraChild: ByteArray?,
    ): ByteArray {
        val sampleEntry = box(
            entryType,
            Builder()
                .zeros(6).u16be(1)
                .u16be(0).u16be(0).u32be(0)
                .u16be(channels).u16be(sampleSize).u16be(0).u16be(0)
                .u32be(sampleRate.toLong() shl 16)
                .apply { extraChild?.let { splice(it) } }
                .toBytes(),
        )
        val stsd = box("stsd", Builder().u32be(0).u32be(1).splice(sampleEntry).toBytes())
        val stbl = box("stbl", stsd)
        val minf = box("minf", stbl)
        val mdia = box("mdia", minf)
        val trak = box("trak", mdia)
        val moov = box("moov", trak)
        val ftyp = box("ftyp", Builder().ascii("M4A ").u32be(0).ascii("M4A ").toBytes())
        return ftyp + moov
    }

    private fun box(type: String, body: ByteArray): ByteArray = Builder()
        .u32be((8 + body.size).toLong()).ascii(type).splice(body)
        .toBytes()

    private companion object {
        // 声明尺寸远大于头窗
        const val MDAT_DECLARED_BYTES = 100_000L
    }
}