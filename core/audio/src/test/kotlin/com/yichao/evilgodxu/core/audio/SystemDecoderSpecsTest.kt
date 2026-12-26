package com.yichao.evilgodxu.core.audio

import com.yichao.evilgodxu.core.audio.container.AacStreamFormat
import com.yichao.evilgodxu.core.audio.container.AlacStreamFormat
import com.yichao.evilgodxu.core.audio.container.AmrStreamFormat
import com.yichao.evilgodxu.core.audio.container.FlacStreamFormat
import com.yichao.evilgodxu.core.audio.container.Mp3StreamFormat
import com.yichao.evilgodxu.core.audio.container.MpegLayer
import com.yichao.evilgodxu.core.audio.container.MpegVersion
import com.yichao.evilgodxu.core.audio.container.OpusStreamFormat
import com.yichao.evilgodxu.core.audio.container.PcmSampleFormat
import com.yichao.evilgodxu.core.audio.container.PcmStreamFormat
import com.yichao.evilgodxu.core.audio.container.VorbisStreamFormat
import com.yichao.evilgodxu.core.audio.pipeline.MIME_AAC
import com.yichao.evilgodxu.core.audio.pipeline.MIME_ALAC
import com.yichao.evilgodxu.core.audio.pipeline.MIME_AMR_NB
import com.yichao.evilgodxu.core.audio.pipeline.MIME_AMR_WB
import com.yichao.evilgodxu.core.audio.pipeline.MIME_FLAC
import com.yichao.evilgodxu.core.audio.pipeline.MIME_MPEG
import com.yichao.evilgodxu.core.audio.pipeline.MIME_OPUS
import com.yichao.evilgodxu.core.audio.pipeline.MIME_VORBIS
import com.yichao.evilgodxu.core.audio.pipeline.flacStreamHeader
import com.yichao.evilgodxu.core.audio.pipeline.systemDecoderSpecFor
import com.yichao.evilgodxu.core.audio.stream.bitDepth
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 系统解码器规格映射：压缩格式都给平台路径，线性 PCM 不经 MediaCodec */
class SystemDecoderSpecsTest {

    private fun vorbis(rate: Int = 44_100, channels: Int = 2) = VorbisStreamFormat(
        sampleRate = rate,
        channelCount = channels,
        blockSize0 = 256,
        blockSize1 = 2048,
        bitrateMaximum = 0,
        bitrateNominal = 128_000,
        bitrateMinimum = 0,
        identificationHeader = byteArrayOf(1, 118, 111, 114),
        setupHeader = byteArrayOf(5, 118, 111, 114),
    )

    @Test
    fun `Vorbis 映射到 audio vorbis 并把 ident 与 setup 作为两级 csd`() {
        val format = vorbis(48_000, 1)
        val spec = systemDecoderSpecFor(format)!!
        assertEquals(MIME_VORBIS, spec.mime)
        assertEquals(48_000, spec.sampleRate)
        assertEquals(1, spec.channelCount)
        assertEquals(2, spec.codecSpecificData.size)
        assertArrayEquals(format.identificationHeader, spec.codecSpecificData[0])
        assertArrayEquals(format.setupHeader, spec.codecSpecificData[1])
    }

    @Test
    fun `AMR 窄带与宽带分别映射到 audio 3gpp 与 audio amr-wb`() {
        val nb = systemDecoderSpecFor(AmrStreamFormat(sampleRate = 8_000, channelCount = 1, wideBand = false))!!
        assertEquals(MIME_AMR_NB, nb.mime)
        assertEquals(8_000, nb.sampleRate)
        assertEquals(1, nb.channelCount)
        assertTrue(nb.codecSpecificData.isEmpty())

        val wb = systemDecoderSpecFor(AmrStreamFormat(sampleRate = 16_000, channelCount = 1, wideBand = true))!!
        assertEquals(MIME_AMR_WB, wb.mime)
        assertEquals(16_000, wb.sampleRate)
    }

    @Test
    fun `MP3 各层都映射到 audio mpeg`() {
        for (layer in MpegLayer.entries) {
            val spec = systemDecoderSpecFor(
                Mp3StreamFormat(
                    sampleRate = 44_100,
                    channelCount = 2,
                    version = MpegVersion.Mpeg1,
                    layer = layer,
                    samplesPerFrame = 1_152,
                )
            )!!
            assertEquals(MIME_MPEG, spec.mime)
            assertEquals(44_100, spec.sampleRate)
            assertEquals(2, spec.channelCount)
            assertTrue(spec.codecSpecificData.isEmpty())
        }
    }

    @Test
    fun `FLAC 映射到 audio flac 并给出 42 字节流头作为 csd`() {
        val format = FlacStreamFormat(
            sampleRate = 96_000,
            channelCount = 2,
            bitsPerSample = 24,
            minBlockSize = 1_024,
            maxBlockSize = 4_096,
            minFrameSize = 0,
            maxFrameSize = 0,
            totalSamples = 960_000L,
        )
        val spec = systemDecoderSpecFor(format)!!
        assertEquals(MIME_FLAC, spec.mime)
        assertEquals(1, spec.codecSpecificData.size)
        val header = spec.codecSpecificData[0]
        assertEquals(42, header.size)
        assertArrayEquals("fLaC".toByteArray(Charsets.US_ASCII), header.copyOfRange(0, 4))
        assertEquals(0x80, header[4].toInt() and 0xFF)
        assertEquals(34, header[7].toInt() and 0xFF)
        assertEquals(1_024, ((header[8].toInt() and 0xFF) shl 8) or (header[9].toInt() and 0xFF))
        assertEquals(4_096, ((header[10].toInt() and 0xFF) shl 8) or (header[11].toInt() and 0xFF))
    }

    @Test
    fun `flacStreamHeader 逐位打包采样率声道位深与总样本数`() {
        val cases = listOf(
            Triple(48_000, 2, 16) to 144_000L,
            Triple(44_100, 2, 16) to 1_234_567L,
            Triple(96_000, 1, 24) to 9_876_543L,
            Triple(192_000, 8, 32) to 987_654_321L,
        )
        for ((params, totalSamples) in cases) {
            val (sr, ch, bps) = params
            val header = flacStreamHeader(
                FlacStreamFormat(
                    sampleRate = sr,
                    channelCount = ch,
                    bitsPerSample = bps,
                    minBlockSize = 4_096,
                    maxBlockSize = 8_192,
                    minFrameSize = 100,
                    maxFrameSize = 9_999,
                    totalSamples = totalSamples,
                )
            )
            assertEquals(42, header.size)
            assertEquals("fLaC", String(header, 0, 4, Charsets.US_ASCII))
            val packed = (0 until 8).fold(0L) { acc, index ->
                (acc shl 8) or (header[18 + index].toLong() and 0xFF)
            }
            assertEquals(sr.toLong(), packed ushr 44)
            assertEquals(ch - 1, ((packed ushr 41) and 0x7).toInt())
            assertEquals(bps - 1, ((packed ushr 36) and 0x1F).toInt())
            assertEquals(totalSamples, packed and 0xFFFFFFFFFL)
        }
    }

    @Test
    fun `AAC 映射到 audio mp4a latm 并带上 AudioSpecificConfig`() {
        val format = AacStreamFormat(
            sampleRate = 48_000,
            channelCount = 2,
            audioObjectType = 2,
            samplingFrequencyIndex = 3,
            channelConfiguration = 2,
        )
        val spec = systemDecoderSpecFor(format)!!
        assertEquals(MIME_AAC, spec.mime)
        assertEquals(1, spec.codecSpecificData.size)
        assertArrayEquals(format.audioSpecificConfig, spec.codecSpecificData[0])
    }

    @Test
    fun `Opus 给出 OpusHead 与预跳、预滚两块 csd`() {
        val format = OpusStreamFormat(
            sampleRate = 48_000,
            channelCount = 2,
            preSkipSamples = 312,
            inputSampleRate = 48_000,
            outputGainQ8 = 0,
            mappingFamily = 0,
            streamCount = 1,
            coupledCount = 1,
        )
        val spec = systemDecoderSpecFor(format)!!
        assertEquals(MIME_OPUS, spec.mime)
        assertEquals(48_000, spec.sampleRate)
        assertEquals(3, spec.codecSpecificData.size)
        assertEquals(19, spec.codecSpecificData[0].size)
        assertEquals(8, spec.codecSpecificData[1].size)
        assertEquals(6_500_000L, readLittleEndianLong(spec.codecSpecificData[1]))
        assertEquals(80_000_000L, readLittleEndianLong(spec.codecSpecificData[2]))
    }

    @Test
    fun `ALAC 映射到 audio alac 并给出 24 字节 magic cookie`() {
        val format = AlacStreamFormat(
            sampleRate = 44_100,
            channelCount = 2,
            frameLength = 4_096,
            bitDepth = 24,
            pb = 40,
            mb = 10,
            kb = 14,
            maxFrameBytes = 16_000,
        )
        val spec = systemDecoderSpecFor(format)!!
        assertEquals(MIME_ALAC, spec.mime)
        assertEquals(1, spec.codecSpecificData.size)
        val cookie = spec.codecSpecificData[0]
        assertEquals(24, cookie.size)
        assertEquals(4_096, ((cookie[0].toInt() and 0xFF) shl 24) or ((cookie[1].toInt() and 0xFF) shl 16) or
            ((cookie[2].toInt() and 0xFF) shl 8) or (cookie[3].toInt() and 0xFF))
        assertEquals(24, cookie[5].toInt() and 0xFF)
        assertEquals(2, cookie[9].toInt() and 0xFF)
        assertEquals(44_100, ((cookie[20].toInt() and 0xFF) shl 24) or ((cookie[21].toInt() and 0xFF) shl 16) or
            ((cookie[22].toInt() and 0xFF) shl 8) or (cookie[23].toInt() and 0xFF))
    }

    @Test
    fun `线性 PCM 不经系统解码器`() {
        assertNull(systemDecoderSpecFor(PcmStreamFormat(PcmSampleFormat.Signed16, 44_100, 2)))
    }

    private fun readLittleEndianLong(bytes: ByteArray): Long {
        var value = 0L
        for (index in bytes.indices) value = value or ((bytes[index].toLong() and 0xFF) shl (index * 8))
        return value
    }
}