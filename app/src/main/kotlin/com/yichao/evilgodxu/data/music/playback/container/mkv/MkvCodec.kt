package com.yichao.evilgodxu.data.music.playback.container.mkv

import com.yichao.evilgodxu.data.music.playback.audio.bitDepth
import com.yichao.evilgodxu.data.music.playback.container.AacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AlacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.FlacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.Mp3StreamFormat
import com.yichao.evilgodxu.data.music.playback.container.MpegLayer
import com.yichao.evilgodxu.data.music.playback.container.OpusStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.PcmSampleFormat
import com.yichao.evilgodxu.data.music.playback.container.PcmStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.VorbisStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.flac.FlacContainer
import com.yichao.evilgodxu.data.music.playback.container.mp3.MpegAudioFrameHeader
import com.yichao.evilgodxu.data.music.playback.container.mp3.MpegAudioHeaders
import com.yichao.evilgodxu.data.music.playback.container.mp4.Mp4Codec
import com.yichao.evilgodxu.data.music.playback.container.ogg.OggOpus
import com.yichao.evilgodxu.data.music.playback.container.ogg.OggVorbis

/**
 * Matroska 编码 ID 到现有 AudioStreamFormat 的映射。
 * 不认识的编码返回 null（由打开入口交还下一个容器），已识别但私有数据损坏抛 MalformedContainer。
 */
internal object MkvCodec {

    private const val CODEC_OPUS = "A_OPUS"
    private const val CODEC_VORBIS = "A_VORBIS"
    private const val CODEC_FLAC = "A_FLAC"
    private const val CODEC_AAC = "A_AAC"
    private const val CODEC_ALAC = "A_ALAC"
    private const val CODEC_PCM_INT_LIT = "A_PCM/INT/LIT"
    private const val CODEC_PCM_FLOAT = "A_PCM/FLOAT/IEEE"
    private const val CODEC_MPEG_L3 = "A_MPEG/L3"
    private const val CODEC_MPEG_L2 = "A_MPEG/L2"

    private const val FLAC_STREAMINFO_BYTES = 34
    private const val ALAC_COOKIE_BYTES = 24
    private const val MPEG_HEADER_BYTES = 4

    fun isSupported(codecId: String): Boolean = when (codecId) {
        CODEC_OPUS, CODEC_VORBIS, CODEC_FLAC, CODEC_AAC, CODEC_ALAC,
        CODEC_PCM_INT_LIT, CODEC_PCM_FLOAT, CODEC_MPEG_L3, CODEC_MPEG_L2,
        -> true
        else -> false
    }

    /** [firstSamplePrefix] 为容器内首帧载荷开头若干字节，仅 MPEG 音频用它解析帧头 */
    fun parseFormat(track: MkvTrackInfo, firstSamplePrefix: ByteArray): AudioStreamFormat? = when (track.codecId) {
        CODEC_OPUS -> parseOpus(track)
        CODEC_VORBIS -> parseVorbis(track)
        CODEC_FLAC -> parseFlac(track)
        CODEC_AAC -> parseAac(track)
        CODEC_ALAC -> parseAlac(track)
        CODEC_PCM_INT_LIT -> parsePcmIntLit(track)
        CODEC_PCM_FLOAT -> parsePcmFloat(track)
        CODEC_MPEG_L3 -> parseMpeg(track, firstSamplePrefix, MpegLayer.Layer3)
        CODEC_MPEG_L2 -> parseMpeg(track, firstSamplePrefix, MpegLayer.Layer2)
        else -> null
    }

    private fun parseOpus(track: MkvTrackInfo): OpusStreamFormat {
        val private = track.codecPrivate ?: ebmlMalformed("A_OPUS 缺少 CodecPrivate")
        if (!OggOpus.isOpusHead(private, private.size)) ebmlMalformed("A_OPUS 的 CodecPrivate 缺少 OpusHead 标识")
        return OggOpus.parseHead(private, private.size)
    }

    private fun parseVorbis(track: MkvTrackInfo): VorbisStreamFormat {
        val private = track.codecPrivate ?: ebmlMalformed("A_VORBIS 缺少 CodecPrivate")
        if (private.isEmpty() || (private[0].toInt() and 0xFF) != 0x02) {
            ebmlMalformed("Vorbis CodecPrivate 缺少 0x02 包头标记")
        }
        var offset = 1
        val infoLength = readBase255Length(private, offset).also { offset = it.nextOffset }.value
        val skipLength = readBase255Length(private, offset).also { offset = it.nextOffset }.value
        if (offset >= private.size || (private[offset].toInt() and 0xFF) != 0x01) {
            ebmlMalformed("Vorbis CodecPrivate 缺少 identification 头标记 0x01")
        }
        if (infoLength > private.size - offset) ebmlMalformed("Vorbis identification 头长度越界：$infoLength")
        val identification = OggVorbis.parseIdentification(
            private.copyOfRange(offset, offset + infoLength),
            infoLength,
        )
        offset += infoLength
        if (offset >= private.size || (private[offset].toInt() and 0xFF) != 0x03) {
            ebmlMalformed("Vorbis CodecPrivate 缺少 comment 头标记 0x03")
        }
        if (skipLength > private.size - offset) ebmlMalformed("Vorbis comment 头长度越界：$skipLength")
        offset += skipLength
        if (offset >= private.size || (private[offset].toInt() and 0xFF) != 0x05) {
            ebmlMalformed("Vorbis CodecPrivate 缺少 setup 头标记 0x05")
        }
        val setupHeader = private.copyOfRange(offset, private.size)
        return VorbisStreamFormat(
            sampleRate = identification.sampleRate,
            channelCount = identification.channelCount,
            blockSize0 = identification.blockSize0,
            blockSize1 = identification.blockSize1,
            bitrateMaximum = identification.bitrateMaximum,
            bitrateNominal = identification.bitrateNominal,
            bitrateMinimum = identification.bitrateMinimum,
            identificationHeader = identification.rawHeader,
            setupHeader = setupHeader,
        )
    }

    private class LengthResult(val value: Int, val nextOffset: Int)

    private fun readBase255Length(bytes: ByteArray, start: Int): LengthResult {
        var offset = start
        var value = 0
        while (true) {
            if (offset >= bytes.size) ebmlMalformed("Vorbis CodecPrivate 长度字段截断")
            val byte = bytes[offset++].toInt() and 0xFF
            if (value > Int.MAX_VALUE - byte) ebmlMalformed("Vorbis CodecPrivate 长度字段溢出")
            value += byte
            if (byte != 0xFF) return LengthResult(value, offset)
        }
    }

    private fun parseFlac(track: MkvTrackInfo): FlacStreamFormat {
        val private = track.codecPrivate ?: ebmlMalformed("A_FLAC 缺少 CodecPrivate")
        val infoStart = locateFlacStreamInfo(private)
        if (infoStart < 0) ebmlMalformed("A_FLAC 的 CodecPrivate 缺少 STREAMINFO")
        return FlacContainer.parseStreamInfo(private.copyOfRange(infoStart, infoStart + FLAC_STREAMINFO_BYTES))
    }

    /** FLAC 私有数据可为完整流头（fLaC + 元数据块）或裸 34 字节 STREAMINFO */
    private fun locateFlacStreamInfo(bytes: ByteArray): Int {
        if (bytes.size == FLAC_STREAMINFO_BYTES) return 0
        var at = 0
        if (bytes.size >= 4 + 4 + FLAC_STREAMINFO_BYTES &&
            bytes[0] == 'f'.code.toByte() && bytes[1] == 'L'.code.toByte() &&
            bytes[2] == 'a'.code.toByte() && bytes[3] == 'C'.code.toByte()
        ) {
            at = 4
        }
        while (at + 4 + FLAC_STREAMINFO_BYTES <= bytes.size) {
            val header = bytes[at].toInt() and 0xFF
            val blockType = header and 0x7F
            val lastBlock = (header and 0x80) != 0
            val length = ((bytes[at + 1].toInt() and 0xFF) shl 16) or
                ((bytes[at + 2].toInt() and 0xFF) shl 8) or
                (bytes[at + 3].toInt() and 0xFF)
            val payloadStart = at + 4
            if (payloadStart + length > bytes.size) return -1
            if (blockType == 0) {
                return if (length == FLAC_STREAMINFO_BYTES) payloadStart else -1
            }
            if (lastBlock) return -1
            at = payloadStart + length
        }
        return -1
    }

    private fun parseAac(track: MkvTrackInfo): AacStreamFormat {
        val private = track.codecPrivate ?: ebmlMalformed("A_AAC 缺少 CodecPrivate")
        return Mp4Codec.parseAudioSpecificConfig(private)
    }

    private fun parseAlac(track: MkvTrackInfo): AlacStreamFormat {
        val private = track.codecPrivate ?: ebmlMalformed("A_ALAC 缺少 CodecPrivate")
        if (private.size < ALAC_COOKIE_BYTES) ebmlMalformed("A_ALAC 的 CodecPrivate 过短：${private.size}")
        return Mp4Codec.parseAlacCookie(private.copyOf(ALAC_COOKIE_BYTES))
    }

    private fun parsePcmIntLit(track: MkvTrackInfo): PcmStreamFormat {
        val sampleFormat = when (track.bitDepth) {
            8 -> PcmSampleFormat.Unsigned8
            16 -> PcmSampleFormat.Signed16
            24 -> PcmSampleFormat.Signed24
            32 -> PcmSampleFormat.Signed32
            else -> ebmlMalformed("A_PCM/INT/LIT 位深不受支持：${track.bitDepth}")
        }
        return PcmStreamFormat(sampleFormat, track.sampleRate, track.channelCount)
    }

    private fun parsePcmFloat(track: MkvTrackInfo): PcmStreamFormat {
        val sampleFormat = when (track.bitDepth) {
            32 -> PcmSampleFormat.Float32
            64 -> PcmSampleFormat.Float64
            else -> ebmlMalformed("A_PCM/FLOAT/IEEE 位深不受支持：${track.bitDepth}")
        }
        return PcmStreamFormat(sampleFormat, track.sampleRate, track.channelCount)
    }

    private fun parseMpeg(track: MkvTrackInfo, prefix: ByteArray, expectedLayer: MpegLayer): Mp3StreamFormat {
        if (prefix.size < MPEG_HEADER_BYTES) ebmlMalformed("MPEG 音频首帧过短：${prefix.size}")
        val header = MpegAudioFrameHeader()
        if (!MpegAudioHeaders.parse(MpegAudioHeaders.readIntBe(prefix, 0), header)) {
            ebmlMalformed("MPEG 音频首帧帧头非法")
        }
        if (header.layer != expectedLayer) {
            ebmlMalformed("MPEG 音频层与 CodecID 不一致：帧头 ${header.layer}，CodecID ${track.codecId}")
        }
        return Mp3StreamFormat(
            sampleRate = header.sampleRate,
            channelCount = header.channelCount,
            version = header.version,
            layer = header.layer,
            samplesPerFrame = header.samplesPerFrame,
        )
    }
}