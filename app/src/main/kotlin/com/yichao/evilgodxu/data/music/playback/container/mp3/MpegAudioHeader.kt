package com.yichao.evilgodxu.data.music.playback.container.mp3

import com.yichao.evilgodxu.data.music.playback.container.Mp3StreamFormat
import com.yichao.evilgodxu.data.music.playback.container.MpegLayer
import com.yichao.evilgodxu.data.music.playback.container.MpegVersion

/** 一次 MPEG 音频帧头解析的结果；实例在扫描与解复用中复用 */
internal class MpegAudioFrameHeader {
    var version: MpegVersion = MpegVersion.Mpeg1
    var layer: MpegLayer = MpegLayer.Layer3
    var bitrate: Int = 0
    var sampleRate: Int = 0
    var channelCount: Int = 0
    var frameSize: Int = 0
    var samplesPerFrame: Int = 0

    fun copyFrom(other: MpegAudioFrameHeader) {
        version = other.version
        layer = other.layer
        bitrate = other.bitrate
        sampleRate = other.sampleRate
        channelCount = other.channelCount
        frameSize = other.frameSize
        samplesPerFrame = other.samplesPerFrame
    }
}

/** MPEG-1/2/2.5 音频帧头解析，覆盖 Layer I/II/III */
internal object MpegAudioHeaders {

    fun parse(headerData: Int, out: MpegAudioFrameHeader): Boolean {
        if ((headerData.toLong() and SYNC_MASK) != SYNC_MASK) return false
        val versionBits = (headerData ushr 19) and 0x3
        val version = when (versionBits) {
            3 -> MpegVersion.Mpeg1
            2 -> MpegVersion.Mpeg2
            0 -> MpegVersion.Mpeg25
            else -> return false
        }
        val layerBits = (headerData ushr 17) and 0x3
        val layer = when (layerBits) {
            3 -> MpegLayer.Layer1
            2 -> MpegLayer.Layer2
            1 -> MpegLayer.Layer3
            else -> return false
        }
        val bitrateIndex = (headerData ushr 12) and 0xF
        if (bitrateIndex == 0 || bitrateIndex == 0xF) return false
        val sampleRateIndex = (headerData ushr 10) and 0x3
        if (sampleRateIndex == 0x3) return false
        val padding = (headerData ushr 9) and 0x1

        val baseSampleRate = SAMPLE_RATES[sampleRateIndex]
        val sampleRate = when (version) {
            MpegVersion.Mpeg1 -> baseSampleRate
            MpegVersion.Mpeg2 -> baseSampleRate / 2
            MpegVersion.Mpeg25 -> baseSampleRate / 4
        }
        val bitrate = bitrateOf(version, layer, bitrateIndex)
        val frameSize = when (layer) {
            MpegLayer.Layer1 -> (12 * bitrate / sampleRate + padding) * 4
            MpegLayer.Layer2 -> 144 * bitrate / sampleRate + padding
            MpegLayer.Layer3 -> {
                if (version == MpegVersion.Mpeg1) {
                    144 * bitrate / sampleRate + padding
                } else {
                    72 * bitrate / sampleRate + padding
                }
            }
        }
        if (frameSize <= 0) return false
        val samplesPerFrame = when (layer) {
            MpegLayer.Layer1 -> 384
            MpegLayer.Layer2 -> 1152
            MpegLayer.Layer3 -> if (version == MpegVersion.Mpeg1) 1152 else 576
        }
        out.version = version
        out.layer = layer
        out.bitrate = bitrate
        out.sampleRate = sampleRate
        out.channelCount = if (((headerData ushr 6) and 0x3) == 3) 1 else 2
        out.frameSize = frameSize
        out.samplesPerFrame = samplesPerFrame
        return true
    }

    fun matchesStream(header: MpegAudioFrameHeader, format: Mp3StreamFormat): Boolean =
        header.version == format.version &&
            header.layer == format.layer &&
            header.sampleRate == format.sampleRate &&
            header.channelCount == format.channelCount

    fun matchesHeader(header: MpegAudioFrameHeader, expected: MpegAudioFrameHeader): Boolean =
        header.version == expected.version &&
            header.layer == expected.layer &&
            header.sampleRate == expected.sampleRate &&
            header.channelCount == expected.channelCount

    fun readIntBe(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)

    private fun bitrateOf(version: MpegVersion, layer: MpegLayer, bitrateIndex: Int): Int {
        val index = bitrateIndex - 1
        return when (layer) {
            MpegLayer.Layer1 -> {
                if (version == MpegVersion.Mpeg1) BITRATE_V1_L1[index] else BITRATE_V2_L1[index]
            }

            MpegLayer.Layer2 -> {
                if (version == MpegVersion.Mpeg1) BITRATE_V1_L2[index] else BITRATE_V2[index]
            }

            MpegLayer.Layer3 -> {
                if (version == MpegVersion.Mpeg1) BITRATE_V1_L3[index] else BITRATE_V2[index]
            }
        }
    }

    private const val SYNC_MASK = 0xFFE00000L
    private val SAMPLE_RATES = intArrayOf(44_100, 48_000, 32_000)
    private val BITRATE_V1_L1 = intArrayOf(
        32_000, 64_000, 96_000, 128_000, 160_000, 192_000, 224_000, 256_000,
        288_000, 320_000, 352_000, 384_000, 416_000, 448_000,
    )
    private val BITRATE_V2_L1 = intArrayOf(
        32_000, 48_000, 56_000, 64_000, 80_000, 96_000, 112_000, 128_000,
        144_000, 160_000, 176_000, 192_000, 224_000, 256_000,
    )
    private val BITRATE_V1_L2 = intArrayOf(
        32_000, 48_000, 56_000, 64_000, 80_000, 96_000, 112_000, 128_000,
        160_000, 192_000, 224_000, 256_000, 320_000, 384_000,
    )
    private val BITRATE_V1_L3 = intArrayOf(
        32_000, 40_000, 48_000, 56_000, 64_000, 80_000, 96_000, 112_000,
        128_000, 160_000, 192_000, 224_000, 256_000, 320_000,
    )
    private val BITRATE_V2 = intArrayOf(
        8_000, 16_000, 24_000, 32_000, 40_000, 48_000, 56_000, 64_000,
        80_000, 96_000, 112_000, 128_000, 144_000, 160_000,
    )
}
