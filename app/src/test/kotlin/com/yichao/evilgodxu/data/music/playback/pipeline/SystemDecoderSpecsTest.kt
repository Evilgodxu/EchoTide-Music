package com.yichao.evilgodxu.data.music.playback.pipeline

import com.yichao.evilgodxu.data.music.playback.container.AmrStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.Mp3StreamFormat
import com.yichao.evilgodxu.data.music.playback.container.MpegLayer
import com.yichao.evilgodxu.data.music.playback.container.MpegVersion
import com.yichao.evilgodxu.data.music.playback.container.PcmSampleFormat
import com.yichao.evilgodxu.data.music.playback.container.PcmStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.VorbisStreamFormat
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 系统解码器回退规格映射：Vorbis/AMR/MPEG Layer I/II 建 MediaCodec，其余不接管 */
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
    fun `MP3 的 Layer III 不走系统回退而其余层走 audio mpeg`() {
        val layer3 = Mp3StreamFormat(
            sampleRate = 44_100,
            channelCount = 2,
            version = MpegVersion.Mpeg1,
            layer = MpegLayer.Layer3,
            samplesPerFrame = 1_152,
        )
        assertNull(systemDecoderSpecFor(layer3))

        for (layer in listOf(MpegLayer.Layer1, MpegLayer.Layer2)) {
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
    fun `已有自研核或其他格式不让系统解码器接管`() {
        assertNull(systemDecoderSpecFor(PcmStreamFormat(PcmSampleFormat.Signed16, 44_100, 2)))
    }
}